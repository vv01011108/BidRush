package com.bidrush.controller;

import com.bidrush.domain.RankingType;
import com.bidrush.dto.AuctionCreateRequest;
import com.bidrush.dto.AuctionRankingResponse;
import com.bidrush.dto.AuctionResponse;
import com.bidrush.dto.BidRequest;
import com.bidrush.facade.BidFacade;
import com.bidrush.service.AuctionRankingService;
import com.bidrush.service.AuctionService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/auctions")
@RequiredArgsConstructor
public class AuctionController {

    private final AuctionService auctionService;
    private final AuctionRankingService auctionRankingService;
    private final BidFacade bidFacade;

    // 1. 경매 생성 API
    @PostMapping
    public ResponseEntity<AuctionResponse> createAuction(@RequestBody AuctionCreateRequest request) {
        AuctionResponse response = auctionService.createAuction(request);
        return ResponseEntity.ok(response);
    }

    // 2. 실시간 랭킹 조회 API (Redis ZSET 기반: BID_COUNT / PRICE)
    @GetMapping("/ranking")
    public ResponseEntity<List<AuctionRankingResponse>> getRanking(
            @RequestParam(defaultValue = "BID_COUNT") RankingType type,
            @RequestParam(defaultValue = "10") int limit
    ) {
        return ResponseEntity.ok(auctionRankingService.getTopRankingsFromRedis(type, limit));
    }

    // 3. 성능 비교용 랭킹 조회 API (MySQL 직접 조회 기반)
    @GetMapping("/ranking/db")
    public ResponseEntity<List<AuctionRankingResponse>> getRankingFromDb(
            @RequestParam(defaultValue = "BID_COUNT") RankingType type,
            @RequestParam(defaultValue = "10") int limit
    ) {
        return ResponseEntity.ok(auctionRankingService.getTopRankingsFromDb(type, limit));
    }

    // 4. 경매 단건 조회 API
    @GetMapping("/{auctionId}")
    public ResponseEntity<AuctionResponse> getAuction(@PathVariable Long auctionId) {
        AuctionResponse response = auctionService.getAuction(auctionId);
        return ResponseEntity.ok(response);
    }

    // 5. 입찰 요청 API (반드시 분산 락이 적용된 BidFacade 호출!)
    @PostMapping("/{auctionId}/bids")
    public ResponseEntity<String> placeBid(
            @PathVariable Long auctionId,
            @RequestBody BidRequest request
    ) {
        bidFacade.placeBid(auctionId, request.bidder(), request.amount());
        return ResponseEntity.ok("입찰에 성공했습니다.");
    }
}