package com.bidrush.dto;

import com.bidrush.domain.Auction;

import java.time.LocalDateTime;

// 경매 종료 시 /topic/auctions/{id}/closed 로 브로드캐스트되는 메시지
public record AuctionClosedMessage(
        Long auctionId,
        String title,
        String winner,          // 낙찰자 (입찰이 한 건도 없으면 null = 유찰)
        Long finalPrice,        // 낙찰가 (유찰이면 시작가)
        LocalDateTime endTime,  // 공식 마감 시각
        LocalDateTime closedAt  // 서버가 실제로 마감 처리한 시각
) {
    public static AuctionClosedMessage of(Auction auction, LocalDateTime closedAt) {
        return new AuctionClosedMessage(
                auction.getId(),
                auction.getTitle(),
                auction.getHighestBidder(),
                auction.getCurrentPrice(),
                auction.getEndTime(),
                closedAt
        );
    }
}
