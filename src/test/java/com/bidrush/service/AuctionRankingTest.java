package com.bidrush.service;

import com.bidrush.domain.Auction;
import com.bidrush.domain.RankingType;
import com.bidrush.dto.AuctionRankingResponse;
import com.bidrush.facade.BidFacade;
import com.bidrush.repository.AuctionRepository;
import com.bidrush.repository.BidRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
class AuctionRankingTest {

    @Autowired
    private BidFacade bidFacade;

    @Autowired
    private AuctionRankingService auctionRankingService;

    @Autowired
    private AuctionRepository auctionRepository;

    @Autowired
    private BidRepository bidRepository;

    @BeforeEach
    void setUp() {
        bidRepository.deleteAllInBatch();
        auctionRepository.deleteAllInBatch();
        auctionRankingService.clearRankings();
    }

    @AfterEach
    void tearDown() {
        bidRepository.deleteAllInBatch();
        auctionRepository.deleteAllInBatch();
        auctionRankingService.clearRankings();
    }

    @Test
    @DisplayName("입찰 횟수 기준(BID_COUNT)과 현재 최고가 기준(PRICE) Redis ZSET 랭킹이 MySQL 집계 결과와 일치한다")
    void rankingMatchesBetweenRedisAndMySql() {
        // given: 경매 3건 생성
        LocalDateTime endTime = LocalDateTime.now().plusMinutes(10);
        Auction popularAuction = auctionRepository.save(new Auction("인기 경매 (입찰 4회)", 10_000L, endTime));
        Auction expensiveAuction = auctionRepository.save(new Auction("최고가 경매 (입찰 1회)", 100_000L, endTime));
        Auction midAuction = auctionRepository.save(new Auction("중간 경매 (입찰 2회)", 30_000L, endTime));
        auctionRepository.save(new Auction("무입찰 경매", 999_000L, endTime)); // 입찰 없음 -> 랭킹 제외

        // when: 입찰 실행
        bidFacade.placeBid(popularAuction.getId(), "user1", 11_000L);
        bidFacade.placeBid(popularAuction.getId(), "user2", 12_000L);
        bidFacade.placeBid(popularAuction.getId(), "user3", 13_000L);
        bidFacade.placeBid(popularAuction.getId(), "user4", 14_000L);

        bidFacade.placeBid(expensiveAuction.getId(), "vip1", 250_000L);

        bidFacade.placeBid(midAuction.getId(), "user5", 35_000L);
        bidFacade.placeBid(midAuction.getId(), "user6", 50_000L);

        // then: 1) 입찰 횟수 기준 랭킹 (인기 4회 > 중간 2회 > 최고가 1회)
        List<AuctionRankingResponse> redisBidCount =
                auctionRankingService.getTopRankingsFromRedis(RankingType.BID_COUNT, 10);
        List<AuctionRankingResponse> dbBidCount =
                auctionRankingService.getTopRankingsFromDb(RankingType.BID_COUNT, 10);

        assertThat(redisBidCount).hasSize(3);
        assertThat(redisBidCount)
                .extracting(AuctionRankingResponse::auctionId, AuctionRankingResponse::score)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(popularAuction.getId(), 4L),
                        org.assertj.core.groups.Tuple.tuple(midAuction.getId(), 2L),
                        org.assertj.core.groups.Tuple.tuple(expensiveAuction.getId(), 1L)
                );
        assertThat(redisBidCount)
                .extracting(AuctionRankingResponse::rank, AuctionRankingResponse::auctionId, AuctionRankingResponse::score)
                .isEqualTo(
                        dbBidCount.stream()
                                .map(r -> org.assertj.core.groups.Tuple.tuple(r.rank(), r.auctionId(), r.score()))
                                .toList()
                );

        // then: 2) 현재 최고가 기준 랭킹 (최고가 250,000 > 중간 50,000 > 인기 14,000)
        List<AuctionRankingResponse> redisPrice =
                auctionRankingService.getTopRankingsFromRedis(RankingType.PRICE, 10);
        List<AuctionRankingResponse> dbPrice =
                auctionRankingService.getTopRankingsFromDb(RankingType.PRICE, 10);

        assertThat(redisPrice).hasSize(3);
        assertThat(redisPrice)
                .extracting(AuctionRankingResponse::auctionId, AuctionRankingResponse::score)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(expensiveAuction.getId(), 250_000L),
                        org.assertj.core.groups.Tuple.tuple(midAuction.getId(), 50_000L),
                        org.assertj.core.groups.Tuple.tuple(popularAuction.getId(), 14_000L)
                );
        assertThat(redisPrice)
                .extracting(AuctionRankingResponse::rank, AuctionRankingResponse::auctionId, AuctionRankingResponse::score)
                .isEqualTo(
                        dbPrice.stream()
                                .map(r -> org.assertj.core.groups.Tuple.tuple(r.rank(), r.auctionId(), r.score()))
                                .toList()
                );
    }

    @Test
    @DisplayName("동시 입찰 상황에서도 락 내부 갱신으로 Redis ZSET 최고가와 입찰 횟수가 DB와 일치한다")
    void concurrentBidsKeepRedisRankingConsistentWithDb() throws InterruptedException {
        // given
        Auction auction = auctionRepository.save(
                new Auction("동시 입찰 랭킹 테스트", 10_000L, LocalDateTime.now().plusMinutes(10))
        );
        Long auctionId = auction.getId();

        int threadCount = 20;
        ExecutorService executorService = Executors.newFixedThreadPool(threadCount);
        CountDownLatch readyLatch = new CountDownLatch(threadCount);
        CountDownLatch startLatch = new CountDownLatch(1);
        CountDownLatch doneLatch = new CountDownLatch(threadCount);

        // when: 20명이 서로 다른 금액(11,000 ~ 30,000원)으로 동시 입찰
        for (int i = 1; i <= threadCount; i++) {
            long bidAmount = 10_000L + (i * 1_000L);
            String bidder = "bidder_" + i;
            executorService.submit(() -> {
                try {
                    readyLatch.countDown();
                    startLatch.await();
                    bidFacade.placeBid(auctionId, bidder, bidAmount);
                } catch (Exception ignored) {
                    // 더 높은 금액이 먼저 처리되면 낮은 금액 요청은 정상 실패
                } finally {
                    doneLatch.countDown();
                }
            });
        }

        readyLatch.await();
        startLatch.countDown();
        doneLatch.await();
        executorService.shutdown();

        // then: DB 최종 상태와 Redis ZSET 점수가 정확히 일치해야 함
        Auction updated = auctionRepository.findById(auctionId).orElseThrow();
        long dbBidCount = bidRepository.count();

        List<AuctionRankingResponse> priceRank =
                auctionRankingService.getTopRankingsFromRedis(RankingType.PRICE, 1);
        List<AuctionRankingResponse> countRank =
                auctionRankingService.getTopRankingsFromRedis(RankingType.BID_COUNT, 1);

        assertThat(updated.getCurrentPrice()).isEqualTo(30_000L);
        assertThat(priceRank).hasSize(1);
        assertThat(priceRank.getFirst().score()).isEqualTo(updated.getCurrentPrice());

        assertThat(countRank).hasSize(1);
        assertThat(countRank.getFirst().score()).isEqualTo(dbBidCount);
    }

    @Test
    @DisplayName("limit 범위가 1~100을 벗어나면 예외가 발생한다")
    void invalidLimitThrowsException() {
        assertThatThrownBy(() -> auctionRankingService.getTopRankingsFromRedis(RankingType.BID_COUNT, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> auctionRankingService.getTopRankingsFromDb(RankingType.PRICE, 101))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
