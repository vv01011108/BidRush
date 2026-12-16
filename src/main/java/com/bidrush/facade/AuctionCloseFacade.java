package com.bidrush.facade;

import com.bidrush.service.AuctionCloseService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.TimeUnit;

@Slf4j
@Component
@RequiredArgsConstructor
public class AuctionCloseFacade {

    private static final long LOCK_WAIT_SECONDS = 1L;  // 입찰 처리 중이면 짧게만 기다리고 다음 주기에 재시도
    private static final long LOCK_LEASE_SECONDS = 3L;

    private final RedissonClient redissonClient;
    private final AuctionCloseService auctionCloseService;
    private final SimpMessagingTemplate messagingTemplate;

    // 마감 시각이 지난 OPEN 경매들을 찾아 한 건씩 마감 처리
    public void closeExpiredAuctions() {
        List<Long> expiredIds = auctionCloseService.findExpiredAuctionIds(LocalDateTime.now());

        for (Long auctionId : expiredIds) {
            try {
                closeOne(auctionId);
            } catch (Exception e) {
                // 한 건 실패가 나머지 경매 마감을 막지 않도록 개별 처리 (다음 주기에 재시도됨)
                log.warn("경매 자동 마감 실패. auctionId={}", auctionId, e);
            }
        }
    }

    private void closeOne(Long auctionId) throws InterruptedException {
        // 1. 입찰(BidFacade)과 동일한 락 사용 -> 마감 직전 입찰과의 경쟁 상태 방지
        RLock lock = redissonClient.getLock("auction:lock:" + auctionId);

        boolean available = lock.tryLock(LOCK_WAIT_SECONDS, LOCK_LEASE_SECONDS, TimeUnit.SECONDS);
        if (!available) {
            log.debug("락 획득 실패, 다음 주기에 재시도. auctionId={}", auctionId);
            return;
        }

        try {
            // 2. 락 대기 시간만큼 시각이 흘렀으므로 락 안에서 now 재계산
            // 3. 트랜잭션 커밋 완료 후에만 메시지가 반환됨
            auctionCloseService.closeIfExpired(auctionId, LocalDateTime.now())
                    .ifPresent(message -> {
                        // 4. 실제로 닫힌 경매만 종료 알림 브로드캐스트
                        messagingTemplate.convertAndSend("/topic/auctions/" + auctionId + "/closed", message);
                        log.info("경매 자동 마감 완료. auctionId={}, winner={}, finalPrice={}",
                                auctionId, message.winner(), message.finalPrice());
                    });
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }
}
