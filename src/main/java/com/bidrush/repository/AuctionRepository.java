package com.bidrush.repository;

import com.bidrush.domain.Auction;
import com.bidrush.domain.AuctionStatus;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;

public interface AuctionRepository extends JpaRepository<Auction, Long> {
    List<Auction> findByHighestBidderIsNotNullOrderByCurrentPriceDescIdDesc(Pageable pageable);

    // 마감 시각이 지났는데 아직 OPEN 상태인 경매의 ID만 조회 (엔티티는 락 안에서 다시 조회)
    @Query("select a.id from Auction a where a.status = :status and a.endTime <= :now")
    List<Long> findExpiredAuctionIds(@Param("status") AuctionStatus status,
                                     @Param("now") LocalDateTime now);
}
