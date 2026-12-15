package com.bidrush.controller;

import com.bidrush.dto.AuctionCreateRequest;
import com.bidrush.dto.AuctionResponse;
import com.bidrush.dto.BidRequest;
import com.bidrush.facade.BidFacade;
import com.bidrush.service.AuctionService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/auctions")
@RequiredArgsConstructor
public class AuctionController {

    private final AuctionService auctionService;
    private final BidFacade bidFacade;

    // 1. 경매 생성 API
    @PostMapping
    public ResponseEntity<AuctionResponse> createAuction(@RequestBody AuctionCreateRequest request) {
        AuctionResponse response = auctionService.createAuction(request);
        return ResponseEntity.ok(response);
    }

    // 2. 경매 단건 조회 API
    @GetMapping("/{auctionId}")
    public ResponseEntity<AuctionResponse> getAuction(@PathVariable Long auctionId) {
        AuctionResponse response = auctionService.getAuction(auctionId);
        return ResponseEntity.ok(response);
    }

    // 3. 입찰 요청 API (반드시 분산 락이 적용된 BidFacade 호출!)
    @PostMapping("/{auctionId}/bids")
    public ResponseEntity<String> placeBid(
            @PathVariable Long auctionId,
            @RequestBody BidRequest request
    ) {
        bidFacade.placeBid(auctionId, request.bidder(), request.amount());
        return ResponseEntity.ok("입찰에 성공했습니다.");
    }
}