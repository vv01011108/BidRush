package com.bidrush.facade;

import com.bidrush.dto.AuctionResponse;
import com.bidrush.service.AuctionRankingService;
import com.bidrush.service.BidService;
import lombok.RequiredArgsConstructor;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Component;

import java.util.concurrent.TimeUnit;

@Component
@RequiredArgsConstructor
public class BidFacade {

    private final RedissonClient redissonClient;
    private final BidService bidService;
    private final AuctionRankingService auctionRankingService;
    private final SimpMessagingTemplate messagingTemplate;

    public void placeBid(Long auctionId, String bidder, Long amount) {
        // 1. 경매 번호(auctionId)마다 별도의 열쇠(락) 이름 생성
        RLock lock = redissonClient.getLock("auction:lock:" + auctionId);

        try {
            // 2. 열쇠 획득 시도 (최대 10초 대기, 획득 후 3초가 지나면 자동 반납)
            boolean available = lock.tryLock(10, 3, TimeUnit.SECONDS);
            if (!available) {
                throw new IllegalStateException("현재 입찰 요청이 많아 처리할 수 없습니다. 잠시 후 다시 시도해 주세요.");
            }

            // 3. 열쇠를 쥔 단 1명의 스레드만 DB 트랜잭션 안으로 진입
            AuctionResponse response = bidService.placeBid(auctionId, bidder, amount);

            // 4. DB 커밋 완료 후, 락 해제 전에 Redis ZSET 랭킹 갱신 (롤백 오염 및 최고가 순서 역전 방지)
            auctionRankingService.recordBid(auctionId, response.currentPrice());

            // 5. 실시간 WebSocket(STOMP) 브로드캐스트
            messagingTemplate.convertAndSend("/topic/auctions/" + auctionId, response);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("입찰 처리 중 인터럽트가 발생했습니다.", e);
        } finally {
            // 4. 현재 스레드가 열쇠를 쥐고 있을 때만 안전하게 반납
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }
}