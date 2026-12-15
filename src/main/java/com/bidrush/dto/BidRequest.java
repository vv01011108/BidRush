package com.bidrush.dto;

public record BidRequest(
        String bidder,
        Long amount
) {
}