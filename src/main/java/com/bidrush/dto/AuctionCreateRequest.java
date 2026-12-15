package com.bidrush.dto;

public record AuctionCreateRequest(
        String title,
        Long startPrice,
        Long durationSeconds // 몇 초 동안 경매를 진행할지 (예: 60초, 600초)
) {
}