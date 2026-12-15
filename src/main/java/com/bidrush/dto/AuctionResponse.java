package com.bidrush.dto;

import com.bidrush.domain.Auction;
import java.time.LocalDateTime;

public record AuctionResponse(
        Long id,
        String title,
        Long startPrice,
        Long currentPrice,
        String highestBidder,
        LocalDateTime endTime,
        String status
) {
    public static AuctionResponse from(Auction auction) {
        // 현재 시각이 마감 시각(endTime)을 지났으면 CLOSED로 응답
        String currentStatus = LocalDateTime.now().isAfter(auction.getEndTime())
                ? "CLOSED"
                : String.valueOf(auction.getStatus());

        return new AuctionResponse(
                auction.getId(),
                auction.getTitle(),
                auction.getStartPrice(),
                auction.getCurrentPrice(),
                auction.getHighestBidder(),
                auction.getEndTime(),
                currentStatus
        );
    }
}