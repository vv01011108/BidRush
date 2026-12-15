package com.bidrush.repository;

import com.bidrush.domain.Bid;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface BidRepository extends JpaRepository<Bid, Long> {
    List<Bid> findTop20ByAuctionIdOrderByIdDesc(Long auctionId);
}
