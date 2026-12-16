package com.bidrush.service;

import com.bidrush.domain.Auction;
import com.bidrush.domain.AuctionStatus;
import com.bidrush.dto.AuctionClosedMessage;
import com.bidrush.facade.AuctionCloseFacade;
import com.bidrush.facade.BidFacade;
import com.bidrush.repository.AuctionRepository;
import com.bidrush.repository.BidRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

// 백그라운드 스케줄러를 끄고 Facade를 직접 호출해 결정적으로 검증
@SpringBootTest(properties = "bidrush.auction-close.scheduler.enabled=false")
class AuctionCloseTest {

    @Autowired
    private AuctionCloseFacade auctionCloseFacade;

    @Autowired
    private BidFacade bidFacade;

    @Autowired
    private AuctionRepository auctionRepository;

    @Autowired
    private BidRepository bidRepository;

    @Autowired
    private AuctionRankingService auctionRankingService;

    @MockitoSpyBean
    private SimpMessagingTemplate messagingTemplate;

    @BeforeEach
    void setUp() {
        bidRepository.deleteAllInBatch();
        auctionRepository.deleteAllInBatch();
        auctionRankingService.clearRankings();
    }

    @AfterEach
    void tearDown() {
        bidRepository.deleteAllInBatch();
        auctionRepository.deleteAllInBatch();
        auctionRankingService.clearRankings();
    }

    @Test
    @DisplayName("입찰이 있고 마감이 지난 경매는 CLOSED로 바뀌고, 낙찰 정보가 /closed 토픽으로 1번 전송된다")
    void closeExpiredAuctionWithWinner() {
        // given: 진행 중 경매에 입찰 후, 마감 시각을 과거로 이동
        Auction auction = auctionRepository.save(
                new Auction("낙찰 테스트 경매", 10_000L, LocalDateTime.now().plusMinutes(10))
        );
        bidFacade.placeBid(auction.getId(), "winner", 15_000L);
        expire(auction.getId());

        // when
        auctionCloseFacade.closeExpiredAuctions();

        // then: DB 상태
        Auction closed = auctionRepository.findById(auction.getId()).orElseThrow();
        assertThat(closed.getStatus()).isEqualTo(AuctionStatus.CLOSED);

        // then: 종료 알림 메시지
        ArgumentCaptor<AuctionClosedMessage> captor = ArgumentCaptor.forClass(AuctionClosedMessage.class);
        verify(messagingTemplate, times(1))
                .convertAndSend(eq(closedTopic(auction.getId())), captor.capture());

        AuctionClosedMessage message = captor.getValue();
        assertThat(message.auctionId()).isEqualTo(auction.getId());
        assertThat(message.winner()).isEqualTo("winner");
        assertThat(message.finalPrice()).isEqualTo(15_000L);
    }

    @Test
    @DisplayName("입찰이 없는 경매가 마감되면 winner가 null(유찰)이고 시작가가 최종가다")
    void closeExpiredAuctionWithoutBid() {
        // given
        Auction auction = auctionRepository.save(
                new Auction("유찰 테스트 경매", 10_000L, LocalDateTime.now().minusSeconds(1))
        );

        // when
        auctionCloseFacade.closeExpiredAuctions();

        // then
        ArgumentCaptor<AuctionClosedMessage> captor = ArgumentCaptor.forClass(AuctionClosedMessage.class);
        verify(messagingTemplate, times(1))
                .convertAndSend(eq(closedTopic(auction.getId())), captor.capture());

        assertThat(captor.getValue().winner()).isNull();
        assertThat(captor.getValue().finalPrice()).isEqualTo(10_000L);
        assertThat(auctionRepository.findById(auction.getId()).orElseThrow().getStatus())
                .isEqualTo(AuctionStatus.CLOSED);
    }

    @Test
    @DisplayName("아직 마감 전인 경매는 OPEN을 유지하고 종료 알림을 보내지 않는다")
    void doNotCloseOpenAuction() {
        // given
        Auction auction = auctionRepository.save(
                new Auction("진행 중 경매", 10_000L, LocalDateTime.now().plusMinutes(10))
        );

        // when
        auctionCloseFacade.closeExpiredAuctions();

        // then
        assertThat(auctionRepository.findById(auction.getId()).orElseThrow().getStatus())
                .isEqualTo(AuctionStatus.OPEN);
        verify(messagingTemplate, never()).convertAndSend(eq(closedTopic(auction.getId())), any(Object.class));
    }

    @Test
    @DisplayName("마감 처리를 여러 번 호출해도 종료 알림은 1번만 전송된다")
    void closeIsIdempotent() {
        // given
        Auction auction = auctionRepository.save(
                new Auction("중복 마감 테스트 경매", 10_000L, LocalDateTime.now().minusSeconds(1))
        );

        // when
        auctionCloseFacade.closeExpiredAuctions();
        auctionCloseFacade.closeExpiredAuctions();

        // then
        verify(messagingTemplate, times(1)).convertAndSend(eq(closedTopic(auction.getId())), any(Object.class));
    }

    @Test
    @DisplayName("마감 처리된 경매에 입찰하면 예외가 발생하고 가격은 바뀌지 않는다")
    void bidAfterCloseFails() {
        // given
        Auction auction = auctionRepository.save(
                new Auction("마감 후 입찰 테스트 경매", 10_000L, LocalDateTime.now().minusSeconds(1))
        );
        auctionCloseFacade.closeExpiredAuctions();

        // when & then
        assertThatThrownBy(() -> bidFacade.placeBid(auction.getId(), "late-bidder", 20_000L))
                .isInstanceOf(IllegalStateException.class);

        Auction closed = auctionRepository.findById(auction.getId()).orElseThrow();
        assertThat(closed.getCurrentPrice()).isEqualTo(10_000L);
        assertThat(closed.getHighestBidder()).isNull();
    }

    // 입찰이 끝난 경매의 마감 시각을 과거로 옮겨 "만료된 상태"를 만든다
    private void expire(Long auctionId) {
        Auction auction = auctionRepository.findById(auctionId).orElseThrow();
        ReflectionTestUtils.setField(auction, "endTime", LocalDateTime.now().minusSeconds(1));
        auctionRepository.save(auction);
    }

    private String closedTopic(Long auctionId) {
        return "/topic/auctions/" + auctionId + "/closed";
    }
}
