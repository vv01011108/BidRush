package com.bidrush.service;

import com.bidrush.domain.Auction;
import com.bidrush.domain.Bid;
import com.bidrush.dto.AuctionResponse;
import com.bidrush.repository.AuctionRepository;
import com.bidrush.repository.BidRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

@Service
@RequiredArgsConstructor
public class BidService {

    private final BidRepository bidRepository;
    private final AuctionRepository auctionRepository;

    @Transactional
    public AuctionResponse placeBid(Long auctionId, String bidder, Long amount) {
        // 1. 경매 조회
        Auction auction = auctionRepository.findById(auctionId)
                .orElseThrow(() -> new IllegalArgumentException("존재하지 않는 경매입니다. id=" + auctionId));

        // 2. 입찰 규칙 검증 및 경매 상태 변경 (최고가, 1등, 마감 5초 이내 10초 연장)
        LocalDateTime now = LocalDateTime.now();
        auction.placeBid(bidder, amount, now);

        // 3. 입찰 이력 저장
        Bid bid = new Bid(auction, bidder, amount, now);
        bidRepository.save(bid);

        return AuctionResponse.from(auction);
    }
}
