package com.bidrush.service;

import com.bidrush.domain.Auction;
import com.bidrush.domain.RankingType;
import com.bidrush.dto.AuctionRankingResponse;
import com.bidrush.repository.AuctionRepository;
import com.bidrush.repository.BidRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class AuctionRankingService {

    public static final String BID_COUNT_RANKING_KEY = "auction:ranking:bid-count";
    public static final String PRICE_RANKING_KEY = "auction:ranking:price";
    private static final int MAX_RANKING_LIMIT = 100;

    private final StringRedisTemplate stringRedisTemplate;
    private final AuctionRepository auctionRepository;
    private final BidRepository bidRepository;

    // 입찰 성공 시 입찰 횟수(ZINCRBY)와 현재 최고가(ZADD) 랭킹을 동시에 갱신
    public void recordBid(Long auctionId, Long currentPrice) {
        String member = String.valueOf(auctionId);
        ZSetOperations<String, String> zSetOps = stringRedisTemplate.opsForZSet();
        zSetOps.incrementScore(BID_COUNT_RANKING_KEY, member, 1.0);
        zSetOps.add(PRICE_RANKING_KEY, member, currentPrice.doubleValue());
    }

    // Redis ZSET 기반 실시간 TOP N 랭킹 조회
    @Transactional(readOnly = true)
    public List<AuctionRankingResponse> getTopRankingsFromRedis(RankingType type, int limit) {
        validateLimit(limit);

        String key = resolveKey(type);
        Set<ZSetOperations.TypedTuple<String>> tuples =
                stringRedisTemplate.opsForZSet().reverseRangeWithScores(key, 0, limit - 1);

        if (tuples == null || tuples.isEmpty()) {
            return List.of();
        }

        List<Long> orderedIds = tuples.stream()
                .map(ZSetOperations.TypedTuple::getValue)
                .filter(value -> value != null && !value.isBlank())
                .map(Long::valueOf)
                .toList();

        // IN 절 벌크(뭉탱이) 조회 1회로 N+1 방지 (순서는 아래에서 Redis ZSET 기준으로 복원)
        Map<Long, Auction> auctionMap = auctionRepository.findAllById(orderedIds).stream()
                .collect(Collectors.toMap(Auction::getId, Function.identity()));

        List<AuctionRankingResponse> rankings = new ArrayList<>(tuples.size());
        int rank = 1;
        for (ZSetOperations.TypedTuple<String> tuple : tuples) {
            if (tuple.getValue() == null || tuple.getScore() == null) {
                continue;
            }
            Long auctionId = Long.valueOf(tuple.getValue());
            Auction auction = auctionMap.get(auctionId);
            if (auction == null) {
                continue;
            }
            long score = Math.round(tuple.getScore());
            rankings.add(AuctionRankingResponse.from(rank++, auction, score));
        }

        return rankings;
    }

    // 성능 비교 및 검증용 MySQL 직접 조회 기반 TOP N 랭킹
    @Transactional(readOnly = true)
    public List<AuctionRankingResponse> getTopRankingsFromDb(RankingType type, int limit) {
        validateLimit(limit);

        if (type == RankingType.BID_COUNT) {
            List<BidRepository.AuctionBidCountProjection> rows =
                    bidRepository.findTopAuctionsByBidCount(PageRequest.of(0, limit));
            if (rows.isEmpty()) {
                return List.of();
            }

            List<Long> orderedIds = rows.stream()
                    .map(BidRepository.AuctionBidCountProjection::getAuctionId)
                    .toList();

            Map<Long, Auction> auctionMap = auctionRepository.findAllById(orderedIds).stream()
                    .collect(Collectors.toMap(Auction::getId, Function.identity()));

            List<AuctionRankingResponse> rankings = new ArrayList<>(rows.size());
            int rank = 1;
            for (BidRepository.AuctionBidCountProjection row : rows) {
                Auction auction = auctionMap.get(row.getAuctionId());
                if (auction == null) {
                    continue;
                }
                rankings.add(AuctionRankingResponse.from(rank++, auction, row.getBidCount()));
            }
            return rankings;
        }

        List<Auction> auctions = auctionRepository.findByHighestBidderIsNotNullOrderByCurrentPriceDescIdDesc(
                PageRequest.of(0, limit)
        );
        List<AuctionRankingResponse> rankings = new ArrayList<>(auctions.size());
        int rank = 1;
        for (Auction auction : auctions) {
            rankings.add(AuctionRankingResponse.from(rank++, auction, auction.getCurrentPrice()));
        }
        return rankings;
    }

    public void clearRankings() {
        stringRedisTemplate.delete(List.of(BID_COUNT_RANKING_KEY, PRICE_RANKING_KEY));
    }

    private String resolveKey(RankingType type) {
        return switch (type) {
            case BID_COUNT -> BID_COUNT_RANKING_KEY;
            case PRICE -> PRICE_RANKING_KEY;
        };
    }

    private void validateLimit(int limit) {
        if (limit < 1 || limit > MAX_RANKING_LIMIT) {
            throw new IllegalArgumentException(
                    String.format("조회 개수(limit)는 1 이상 %d 이하여야 합니다.", MAX_RANKING_LIMIT)
            );
        }
    }
}
