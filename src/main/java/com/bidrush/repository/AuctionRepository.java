package com.bidrush.repository;

import com.bidrush.domain.Auction;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface AuctionRepository extends JpaRepository<Auction, Long> {
    List<Auction> findByHighestBidderIsNotNullOrderByCurrentPriceDescIdDesc(Pageable pageable);
}
