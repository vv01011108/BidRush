package com.bidrush.repository;

import com.bidrush.domain.Bid;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.List;

public interface BidRepository extends JpaRepository<Bid, Long> {
    List<Bid> findTop20ByAuctionIdOrderByIdDesc(Long auctionId);

    @Query("""
            SELECT b.auction.id AS auctionId, COUNT(b.id) AS bidCount
            FROM Bid b
            GROUP BY b.auction.id
            ORDER BY COUNT(b.id) DESC, b.auction.id DESC
            """)
    List<AuctionBidCountProjection> findTopAuctionsByBidCount(Pageable pageable);

    interface AuctionBidCountProjection {
        Long getAuctionId();

        Long getBidCount();
    }
}
