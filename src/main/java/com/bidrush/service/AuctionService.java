package com.bidrush.service;

import com.bidrush.domain.Auction;
import com.bidrush.dto.AuctionCreateRequest;
import com.bidrush.dto.AuctionResponse;
import com.bidrush.repository.AuctionRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

@Service
@RequiredArgsConstructor
public class AuctionService {

    private final AuctionRepository auctionRepository;

    // 경매 새로 등록
    @Transactional
    public AuctionResponse createAuction(AuctionCreateRequest request) {
        LocalDateTime endTime = LocalDateTime.now().plusSeconds(request.durationSeconds());
        Auction auction = new Auction(request.title(), request.startPrice(), endTime);
        Auction savedAuction = auctionRepository.save(auction);
        return AuctionResponse.from(savedAuction);
    }

    // 현재 경매 정보 조회
    @Transactional(readOnly = true)
    public AuctionResponse getAuction(Long auctionId) {
        Auction auction = auctionRepository.findById(auctionId)
                .orElseThrow(() -> new IllegalArgumentException("존재하지 않는 경매입니다. id=" + auctionId));
        return AuctionResponse.from(auction);
    }
}