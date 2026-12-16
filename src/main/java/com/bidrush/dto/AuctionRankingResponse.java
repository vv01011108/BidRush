package com.bidrush.dto;

import com.bidrush.domain.Auction;

import java.time.LocalDateTime;

public record AuctionRankingResponse(
        int rank,
        Long auctionId,
        String title,
        Long startPrice,
        Long currentPrice,
        String highestBidder,
        long score,
        LocalDateTime endTime,
        String status
) {
    public static AuctionRankingResponse from(int rank, Auction auction, long score) {
        String currentStatus = LocalDateTime.now().isAfter(auction.getEndTime())
                ? "CLOSED"
                : String.valueOf(auction.getStatus());

        return new AuctionRankingResponse(
                rank,
                auction.getId(),
                auction.getTitle(),
                auction.getStartPrice(),
                auction.getCurrentPrice(),
                auction.getHighestBidder(),
                score,
                auction.getEndTime(),
                currentStatus
        );
    }
}
