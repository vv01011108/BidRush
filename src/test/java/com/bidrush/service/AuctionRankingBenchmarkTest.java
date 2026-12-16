package com.bidrush.service;

import com.bidrush.domain.RankingType;
import com.bidrush.dto.AuctionRankingResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.DefaultTypedTuple;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

@Tag("benchmark")
@SpringBootTest(properties = {
        "spring.jpa.show-sql=false",
        "spring.jpa.properties.hibernate.format_sql=false"
})
class AuctionRankingBenchmarkTest {

    private static final int AUCTION_COUNT = 30_000;
    private static final int TOP_LIMIT = 10;
    private static final int WARMUP_ITERATIONS = 10;
    private static final int SEQUENTIAL_ITERATIONS = 50;
    private static final int CONCURRENT_THREADS = 32;
    private static final int REQUESTS_PER_THREAD = 10;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private StringRedisTemplate stringRedisTemplate;

    @Autowired
    private AuctionRankingService auctionRankingService;

    @AfterEach
    void tearDown() {
        jdbcTemplate.execute("DELETE FROM bid");
        jdbcTemplate.execute("DELETE FROM auction");
        auctionRankingService.clearRankings();
    }

    @Test
    @DisplayName("MySQL 집계/정렬 조회 vs Redis ZSET 랭킹 조회 성능 비교 (경매 30,000건 / 입찰 300,000+건)")
    void benchmarkMySqlVsRedisZSetRanking() throws InterruptedException {
        jdbcTemplate.execute("DELETE FROM bid");
        jdbcTemplate.execute("DELETE FROM auction");
        auctionRankingService.clearRankings();

        // 1. 더미 데이터 준비 (경매 30,000건, 입찰 약 300,000건)
        long seedStart = System.currentTimeMillis();
        LocalDateTime now = LocalDateTime.now();
        Timestamp endTs = Timestamp.valueOf(now.plusHours(1));
        Timestamp createdTs = Timestamp.valueOf(now);

        int[] bidCounts = new int[AUCTION_COUNT];
        long[] currentPrices = new long[AUCTION_COUNT];
        int totalBids = 0;

        for (int i = 0; i < AUCTION_COUNT; i++) {
            int bidsForAuction;
            if (i < 20) {
                // 인기 상위 20개 경매: 500 ~ 310회 입찰
                bidsForAuction = 500 - (i * 10);
            } else {
                // 나머지 경매: 5 ~ 14회 입찰 (평균 9.5회)
                bidsForAuction = 5 + (i % 10);
            }
            bidCounts[i] = bidsForAuction;
            totalBids += bidsForAuction;

            if (i >= AUCTION_COUNT - 20) {
                // 최고가 상위 20개 경매: 5,000,000 ~ 5,190,000원
                currentPrices[i] = 5_000_000L + ((i - (AUCTION_COUNT - 20)) * 10_000L);
            } else {
                currentPrices[i] = 10_000L + (bidsForAuction * 1_000L) + ((i % 100) * 100L);
            }
        }

        // MySQL Auction 다중 행 배치 삽입
        List<Object[]> auctionBatch = new ArrayList<>(1_000);
        for (int i = 0; i < AUCTION_COUNT; i++) {
            auctionBatch.add(new Object[]{
                    "벤치마크 경매 #" + (i + 1),
                    10_000L,
                    currentPrices[i],
                    "bidder_" + (i + 1),
                    endTs,
                    "OPEN"
            });
            if (auctionBatch.size() == 1_000) {
                insertAuctionMultiRow(auctionBatch);
                auctionBatch.clear();
            }
        }
        if (!auctionBatch.isEmpty()) {
            insertAuctionMultiRow(auctionBatch);
            auctionBatch.clear();
        }

        List<Long> auctionIds = jdbcTemplate.queryForList("SELECT id FROM auction ORDER BY id ASC", Long.class);
        assertThat(auctionIds).hasSize(AUCTION_COUNT);

        // MySQL Bid 다중 행 배치 삽입
        List<Object[]> bidBatch = new ArrayList<>(2_000);
        for (int i = 0; i < AUCTION_COUNT; i++) {
            Long auctionId = auctionIds.get(i);
            int count = bidCounts[i];
            long startAmount = currentPrices[i] - (count - 1) * 100L;
            for (int b = 0; b < count; b++) {
                bidBatch.add(new Object[]{
                        auctionId,
                        "user_" + (b % 500),
                        startAmount + (b * 100L),
                        createdTs
                });
                if (bidBatch.size() == 2_000) {
                    insertBidMultiRow(bidBatch);
                    bidBatch.clear();
                }
            }
        }
        if (!bidBatch.isEmpty()) {
            insertBidMultiRow(bidBatch);
            bidBatch.clear();
        }

        // Redis ZSET 일괄 적재 (청크 분할 ZADD)
        int chunkSize = 5_000;
        for (int start = 0; start < AUCTION_COUNT; start += chunkSize) {
            int end = Math.min(start + chunkSize, AUCTION_COUNT);
            Set<ZSetOperations.TypedTuple<String>> bidCountTuples = new HashSet<>(end - start);
            Set<ZSetOperations.TypedTuple<String>> priceTuples = new HashSet<>(end - start);
            for (int i = start; i < end; i++) {
                String member = String.valueOf(auctionIds.get(i));
                bidCountTuples.add(new DefaultTypedTuple<>(member, (double) bidCounts[i]));
                priceTuples.add(new DefaultTypedTuple<>(member, (double) currentPrices[i]));
            }
            stringRedisTemplate.opsForZSet().add(AuctionRankingService.BID_COUNT_RANKING_KEY, bidCountTuples);
            stringRedisTemplate.opsForZSet().add(AuctionRankingService.PRICE_RANKING_KEY, priceTuples);
        }

        long seedElapsedMs = System.currentTimeMillis() - seedStart;

        // 2. MySQL EXPLAIN 실행 계획 확인
        List<Map<String, Object>> explainBidCount = jdbcTemplate.queryForList(
                "EXPLAIN SELECT auction_id, COUNT(id) AS bid_count FROM bid GROUP BY auction_id ORDER BY bid_count DESC, auction_id DESC LIMIT 10"
        );
        List<Map<String, Object>> explainPrice = jdbcTemplate.queryForList(
                "EXPLAIN SELECT id, title, current_price FROM auction WHERE highest_bidder IS NOT NULL ORDER BY current_price DESC, id DESC LIMIT 10"
        );

        // 3. 결과 정합성 검증 (MySQL TOP 10 == Redis ZSET TOP 10)
        List<AuctionRankingResponse> dbBidCountTop = auctionRankingService.getTopRankingsFromDb(RankingType.BID_COUNT, TOP_LIMIT);
        List<AuctionRankingResponse> redisBidCountTop = auctionRankingService.getTopRankingsFromRedis(RankingType.BID_COUNT, TOP_LIMIT);
        assertThat(redisBidCountTop).hasSize(TOP_LIMIT);
        assertThat(redisBidCountTop.stream().map(AuctionRankingResponse::auctionId).toList())
                .isEqualTo(dbBidCountTop.stream().map(AuctionRankingResponse::auctionId).toList());
        assertThat(redisBidCountTop.stream().map(AuctionRankingResponse::score).toList())
                .isEqualTo(dbBidCountTop.stream().map(AuctionRankingResponse::score).toList());

        List<AuctionRankingResponse> dbPriceTop = auctionRankingService.getTopRankingsFromDb(RankingType.PRICE, TOP_LIMIT);
        List<AuctionRankingResponse> redisPriceTop = auctionRankingService.getTopRankingsFromRedis(RankingType.PRICE, TOP_LIMIT);
        assertThat(redisPriceTop).hasSize(TOP_LIMIT);
        assertThat(redisPriceTop.stream().map(AuctionRankingResponse::auctionId).toList())
                .isEqualTo(dbPriceTop.stream().map(AuctionRankingResponse::auctionId).toList());
        assertThat(redisPriceTop.stream().map(AuctionRankingResponse::score).toList())
                .isEqualTo(dbPriceTop.stream().map(AuctionRankingResponse::score).toList());

        // 4. 워밍업
        for (int i = 0; i < WARMUP_ITERATIONS; i++) {
            auctionRankingService.getTopRankingsFromDb(RankingType.BID_COUNT, TOP_LIMIT);
            auctionRankingService.getTopRankingsFromRedis(RankingType.BID_COUNT, TOP_LIMIT);
            auctionRankingService.getTopRankingsFromDb(RankingType.PRICE, TOP_LIMIT);
            auctionRankingService.getTopRankingsFromRedis(RankingType.PRICE, TOP_LIMIT);
        }

        // 5. 순차 조회 측정 (각 50회)
        Stats seqDbBidCount = measureSequential(() -> auctionRankingService.getTopRankingsFromDb(RankingType.BID_COUNT, TOP_LIMIT));
        Stats seqRedisBidCount = measureSequential(() -> auctionRankingService.getTopRankingsFromRedis(RankingType.BID_COUNT, TOP_LIMIT));

        Stats seqDbPrice = measureSequential(() -> auctionRankingService.getTopRankingsFromDb(RankingType.PRICE, TOP_LIMIT));
        Stats seqRedisPrice = measureSequential(() -> auctionRankingService.getTopRankingsFromRedis(RankingType.PRICE, TOP_LIMIT));

        // 6. 동시 조회 측정 (32스레드 x 10회 = 총 320회)
        Stats concDbBidCount = measureConcurrent(() -> auctionRankingService.getTopRankingsFromDb(RankingType.BID_COUNT, TOP_LIMIT));
        Stats concRedisBidCount = measureConcurrent(() -> auctionRankingService.getTopRankingsFromRedis(RankingType.BID_COUNT, TOP_LIMIT));

        Stats concDbPrice = measureConcurrent(() -> auctionRankingService.getTopRankingsFromDb(RankingType.PRICE, TOP_LIMIT));
        Stats concRedisPrice = measureConcurrent(() -> auctionRankingService.getTopRankingsFromRedis(RankingType.PRICE, TOP_LIMIT));

        System.out.println("=========================================================================");
        System.out.printf("데이터셋: 경매 %,d건 / 입찰 %,d건 / 조회 TOP %d (시딩 %.1f초)%n",
                AUCTION_COUNT, totalBids, TOP_LIMIT, seedElapsedMs / 1000.0);
        System.out.println("EXPLAIN BID_COUNT: " + explainBidCount);
        System.out.println("EXPLAIN PRICE    : " + explainPrice);
        System.out.println("-------------------------------------------------------------------------");
        System.out.printf("[단일 스레드 순차 조회 %d회]%n", SEQUENTIAL_ITERATIONS);
        printComparison("BID_COUNT (입찰 횟수 랭킹)", seqDbBidCount, seqRedisBidCount);
        printComparison("PRICE (현재 최고가 랭킹)", seqDbPrice, seqRedisPrice);
        System.out.println("-------------------------------------------------------------------------");
        System.out.printf("[동시 조회 %d스레드 x %d회 = 총 %d회]%n",
                CONCURRENT_THREADS, REQUESTS_PER_THREAD, CONCURRENT_THREADS * REQUESTS_PER_THREAD);
        printComparison("BID_COUNT (입찰 횟수 랭킹)", concDbBidCount, concRedisBidCount);
        printComparison("PRICE (현재 최고가 랭킹)", concDbPrice, concRedisPrice);
        System.out.println("=========================================================================");

        assertThat(seqRedisBidCount.avgMs()).isLessThan(seqDbBidCount.avgMs());
        assertThat(seqRedisPrice.avgMs()).isLessThan(seqDbPrice.avgMs());
        assertThat(concRedisBidCount.avgMs()).isLessThan(concDbBidCount.avgMs());
        assertThat(concRedisPrice.avgMs()).isLessThan(concDbPrice.avgMs());
    }

    private void insertAuctionMultiRow(List<Object[]> rows) {
        StringBuilder sql = new StringBuilder(
                "INSERT INTO auction (title, start_price, current_price, highest_bidder, end_time, status) VALUES ");
        Object[] params = new Object[rows.size() * 6];
        for (int i = 0; i < rows.size(); i++) {
            if (i > 0) sql.append(',');
            sql.append("(?,?,?,?,?,?)");
            System.arraycopy(rows.get(i), 0, params, i * 6, 6);
        }
        jdbcTemplate.update(sql.toString(), params);
    }

    private void insertBidMultiRow(List<Object[]> rows) {
        StringBuilder sql = new StringBuilder(
                "INSERT INTO bid (auction_id, bidder, amount, created_at) VALUES ");
        Object[] params = new Object[rows.size() * 4];
        for (int i = 0; i < rows.size(); i++) {
            if (i > 0) sql.append(',');
            sql.append("(?,?,?,?)");
            System.arraycopy(rows.get(i), 0, params, i * 4, 4);
        }
        jdbcTemplate.update(sql.toString(), params);
    }

    private Stats measureSequential(Runnable action) {
        long[] nanos = new long[SEQUENTIAL_ITERATIONS];
        long totalStart = System.nanoTime();
        for (int i = 0; i < SEQUENTIAL_ITERATIONS; i++) {
            long start = System.nanoTime();
            action.run();
            nanos[i] = System.nanoTime() - start;
        }
        long totalElapsedNanos = System.nanoTime() - totalStart;
        return computeStats(nanos, totalElapsedNanos);
    }

    private Stats measureConcurrent(Runnable action) throws InterruptedException {
        int totalRequests = CONCURRENT_THREADS * REQUESTS_PER_THREAD;
        long[] nanos = new long[totalRequests];
        AtomicInteger idx = new AtomicInteger();

        ExecutorService pool = Executors.newFixedThreadPool(CONCURRENT_THREADS);
        CountDownLatch ready = new CountDownLatch(CONCURRENT_THREADS);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(CONCURRENT_THREADS);

        for (int t = 0; t < CONCURRENT_THREADS; t++) {
            pool.submit(() -> {
                try {
                    ready.countDown();
                    start.await();
                    for (int r = 0; r < REQUESTS_PER_THREAD; r++) {
                        long s = System.nanoTime();
                        action.run();
                        nanos[idx.getAndIncrement()] = System.nanoTime() - s;
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    done.countDown();
                }
            });
        }

        ready.await();
        long wallStart = System.nanoTime();
        start.countDown();
        done.await();
        long wallElapsedNanos = System.nanoTime() - wallStart;
        pool.shutdown();

        return computeStats(nanos, wallElapsedNanos);
    }

    private Stats computeStats(long[] nanos, long wallElapsedNanos) {
        Arrays.sort(nanos);
        double sumMs = 0.0;
        for (long n : nanos) {
            sumMs += n / 1_000_000.0;
        }
        int len = nanos.length;
        double avgMs = sumMs / len;
        double p50Ms = nanos[(int) (len * 0.50)] / 1_000_000.0;
        double p95Ms = nanos[Math.min(len - 1, (int) (len * 0.95))] / 1_000_000.0;
        double p99Ms = nanos[Math.min(len - 1, (int) (len * 0.99))] / 1_000_000.0;
        double tps = len / (wallElapsedNanos / 1_000_000_000.0);
        return new Stats(avgMs, p50Ms, p95Ms, p99Ms, tps);
    }

    private void printComparison(String label, Stats db, Stats redis) {
        double avgReduction = (1.0 - (redis.avgMs() / db.avgMs())) * 100.0;
        double p95Reduction = (1.0 - (redis.p95Ms() / db.p95Ms())) * 100.0;
        double tpsGain = redis.tps() / db.tps();
        System.out.println("  [" + label + "]");
        System.out.printf("    MySQL      : avg=%.2fms | p50=%.2fms | p95=%.2fms | p99=%.2fms | TPS=%.1f%n",
                db.avgMs(), db.p50Ms(), db.p95Ms(), db.p99Ms(), db.tps());
        System.out.printf("    Redis ZSET : avg=%.2fms | p50=%.2fms | p95=%.2fms | p99=%.2fms | TPS=%.1f%n",
                redis.avgMs(), redis.p50Ms(), redis.p95Ms(), redis.p99Ms(), redis.tps());
        System.out.printf("    개선 효과   : avg %.1f%% 단축 | p95 %.1f%% 단축 | TPS %.1f배 향상%n",
                avgReduction, p95Reduction, tpsGain);
    }

    private record Stats(double avgMs, double p50Ms, double p95Ms, double p99Ms, double tps) {
    }
}
