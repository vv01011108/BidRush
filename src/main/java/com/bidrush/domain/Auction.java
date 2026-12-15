package com.bidrush.domain;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Duration;
import java.time.LocalDateTime;

@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Auction {

    private static final long EXTENSION_THRESHOLD_MILLIS = 5_000L; // 마감 5초 이내 기준
    private static final long EXTENSION_SECONDS = 10L;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private String title;

    @Column(nullable = false)
    private Long startPrice;

    @Column(nullable = false)
    private Long currentPrice;

    private String highestBidder;

    @Column(nullable = false)
    private LocalDateTime endTime;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private AuctionStatus status;

    public Auction(String title, Long startPrice, LocalDateTime endTime) {
        this.title = title;
        this.startPrice = startPrice;
        this.currentPrice = startPrice;
        this.endTime = endTime;
        this.status = AuctionStatus.OPEN;
    }

    // 입찰 처리 및 마감 임박(5초 이내) 시 10초 연장 로직
    public void placeBid(String bidder, Long bidAmount, LocalDateTime now) {
        if (this.status == AuctionStatus.CLOSED || !now.isBefore(this.endTime)) {
            this.status = AuctionStatus.CLOSED;
            throw new IllegalStateException("이미 종료된 경매입니다.");
        }

        if (bidAmount == null || bidAmount <= this.currentPrice) {
            throw new IllegalArgumentException(
                    String.format("입찰 금액은 현재 최고가(%d원)보다 높아야 합니다.", this.currentPrice)
            );
        }

        this.currentPrice = bidAmount;
        this.highestBidder = bidder;

        // 남은 시간이 5초(5000ms) 이내라면 현재 시각 기준 10초로 마감 시간 연장
        long remainingMillis = Duration.between(now, this.endTime).toMillis();
        if (remainingMillis <= EXTENSION_THRESHOLD_MILLIS) {
            this.endTime = now.plusSeconds(EXTENSION_SECONDS);
        }
    }

    // 진행 중(OPEN)이면서 마감 시각(endTime)이 지난 경매인지 확인
    public boolean isExpired(LocalDateTime now) {
        return this.status == AuctionStatus.OPEN && !now.isBefore(this.endTime);
    }

    // 만료된 경매만 CLOSED로 변경 (마감 직전 입찰로 endTime이 연장됐다면 변경하지 않음)
    public boolean closeIfExpired(LocalDateTime now) {
        if (!isExpired(now)) {
            return false;
        }
        this.status = AuctionStatus.CLOSED;
        return true;
    }
}
