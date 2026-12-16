package com.bidrush.service;

import com.bidrush.domain.Auction;
import com.bidrush.domain.Bid;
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
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
class BidConcurrencyTest {

    // 1. 기존 BidService 대신 BidFacade 주입
    @Autowired
    private BidFacade bidFacade;

    @Autowired
    private AuctionRepository auctionRepository;

    @Autowired
    private BidRepository bidRepository;

    @Autowired
    private AuctionRankingService auctionRankingService;

    @BeforeEach
    void setUp() {
        bidRepository.deleteAllInBatch();
        auctionRepository.deleteAllInBatch();
        auctionRankingService.clearRankings();
    }

    @AfterEach
    void tearDown() {
        // 자식(Bid) 먼저 삭제 후 부모(Auction) 삭제 (외래키 제약조건 때문)
        bidRepository.deleteAllInBatch();
        auctionRepository.deleteAllInBatch();
        auctionRankingService.clearRankings();
    }

    @Test
    @DisplayName("락이 없으면 32명이 동시에 같은 금액(11,000원)으로 입찰할 때 중복 성공이 발생한다")
    void concurrentBidWithoutLock() throws InterruptedException {
        // given: 시작가 10,000원 경매 생성
        Auction auction = auctionRepository.save(
                new Auction("한정판 맥북 프로", 10_000L, LocalDateTime.now().plusMinutes(10))
        );
        Long auctionId = auction.getId();

        // 스레드 풀 크기와 readyLatch 개수를 동일하게 맞춤 (데드락 방지 + 동시 출발)
        int threadCount = 32;
        ExecutorService executorService = Executors.newFixedThreadPool(threadCount);
        CountDownLatch readyLatch = new CountDownLatch(threadCount);
        CountDownLatch startLatch = new CountDownLatch(1);
        CountDownLatch doneLatch = new CountDownLatch(threadCount);

        AtomicInteger successCount = new AtomicInteger();
        AtomicInteger failCount = new AtomicInteger();

        // when: 32명이 정확히 같은 순간에 11,000원 입찰 시도
        for (int i = 1; i <= threadCount; i++) {
            String bidder = "입찰자_" + i;
            executorService.submit(() -> {
                try {
                    readyLatch.countDown();
                    startLatch.await();

                    // 2. 스레드 내부 호출도 bidFacade.placeBid(...)로 변경
                    bidFacade.placeBid(auctionId, bidder, 11_000L);
                    successCount.incrementAndGet();
                } catch (Exception e) {
                    // 첫 번째 실패 에러의 실제 원인 출력
                    if (failCount.incrementAndGet() == 1) {
                        System.out.println("실패 원인 예시: " + e.getClass().getSimpleName() + " - " + e.getMessage());
                    }
                } finally {
                    doneLatch.countDown();
                }
            });
        }

        readyLatch.await();    // 32개 스레드가 모두 출발선에 설 때까지 대기
        startLatch.countDown(); // 32명 동시 출발!
        doneLatch.await();      // 32개 작업이 모두 끝날 때까지 대기
        executorService.shutdown();

        // then: 결과 출력 및 검증
        List<Bid> bids = bidRepository.findAll();
        Auction updatedAuction = auctionRepository.findById(auctionId).orElseThrow();

        System.out.println("=========================================");
        System.out.println("성공한 입찰 수 (기대값 1): " + successCount.get());
        System.out.println("실패한 입찰 수 (기대값 31): " + failCount.get());
        System.out.println("DB에 저장된 Bid 총 개수: " + bids.size());
        System.out.println("최종 낙찰자: " + updatedAuction.getHighestBidder());
        System.out.println("=========================================");

        assertThat(bids).hasSize(1);
    }
}