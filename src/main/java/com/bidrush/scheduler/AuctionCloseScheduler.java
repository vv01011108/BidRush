package com.bidrush.scheduler;

import com.bidrush.facade.AuctionCloseFacade;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
// 테스트에서는 false로 끄고 Facade를 직접 호출 (백그라운드 실행과의 간섭 방지)
@ConditionalOnProperty(name = "bidrush.auction-close.scheduler.enabled", havingValue = "true", matchIfMissing = true)
public class AuctionCloseScheduler {

    private final AuctionCloseFacade auctionCloseFacade;

    // 이전 실행이 끝난 시점부터 1초 뒤 다시 실행 (실행이 길어져도 겹치지 않음)
    @Scheduled(fixedDelay = 1000)
    public void closeExpiredAuctions() {
        auctionCloseFacade.closeExpiredAuctions();
    }
}
