package com.bidrush.service;

import com.bidrush.domain.Auction;
import com.bidrush.domain.AuctionStatus;
import com.bidrush.dto.AuctionClosedMessage;
import com.bidrush.repository.AuctionRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Service
@RequiredArgsConstructor
public class AuctionCloseService {

    private final AuctionRepository auctionRepository;

    // 마감 처리 후보 조회 (락 밖에서 호출되므로 ID만 반환)
    @Transactional(readOnly = true)
    public List<Long> findExpiredAuctionIds(LocalDateTime now) {
        return auctionRepository.findExpiredAuctionIds(AuctionStatus.OPEN, now);
    }

    // 락을 쥔 상태에서 호출: 최신 상태를 다시 읽고, 여전히 만료 상태일 때만 CLOSED로 변경
    @Transactional
    public Optional<AuctionClosedMessage> closeIfExpired(Long auctionId, LocalDateTime now) {
        Auction auction = auctionRepository.findById(auctionId).orElse(null);

        // 그 사이 삭제됐거나, 마감 직전 입찰로 endTime이 연장됐거나, 이미 닫힌 경우
        if (auction == null || !auction.closeIfExpired(now)) {
            return Optional.empty();
        }

        // 변경 감지(dirty checking)로 커밋 시점에 UPDATE 반영
        return Optional.of(AuctionClosedMessage.of(auction, now));
    }
}
