# BidRush

동시 입찰 정합성, 스나이핑 방지 연장, 자동 마감 알림, 실시간 랭킹 조회를 구현한 실시간 경매 백엔드 서비스입니다.

> **실행 환경:** 로컬 실행 전용 (별도 외부 배포 미진행)

## 기술 스택

* **Language / Framework:** Java 25, Spring Boot 4.1.3
* **Build:** Gradle 9.3.0 (Spring Dependency Management 1.1.7)
* **Database / ORM:** MySQL 8.0 (Docker, `utf8mb4`, `Asia/Seoul`), Spring Data JPA
* **Cache / Distributed Lock:** Redis 7.2 (Docker), Spring Data Redis, Redisson 4.8.0
* **Realtime:** STOMP WebSocket (`SimpleBroker`)
* **Test:** JUnit 5, `@SpringBootTest`, Mockito (`@MockitoSpyBean`)
* **ETC:** Lombok

## 핵심 기능

* **경매 및 입찰 관리:** 경매 생성·단건 조회 및 입찰 처리 (`Auction`, `Bid` 엔티티)
* **동시 입찰 제어:** Redisson 분산 락(`auction:lock:{auctionId}`)을 이용한 경매 단위 입찰 직렬화
* **스나이핑 방지:** 마감 5초 이내 입찰 발생 시 마감 시각을 현재 시각 기준 `+10초` 연장 (`Auction.placeBid()`)
* **자동 마감 및 종료 알림:** 1초 주기 폴링 스케줄러로 만료 경매를 마감하고 전용 WebSocket 채널로 결과 브로드캐스트
* **실시간 랭킹:** 입찰 횟수(`BID_COUNT`) 및 현재 최고가(`PRICE`) 기준 Redis `ZSET` 랭킹 (마감된 경매도 제거하지 않는 전체 경매 랭킹 정책)

## 핵심 설계 및 처리 흐름

### 1) 입찰 흐름 (`BidFacade` → `BidService`)

```text
입찰 요청
  → Redisson 락 획득 ("auction:lock:{auctionId}", 10초 대기 / 3초 lease)
  → BidService (@Transactional) 입찰 검증·연장·저장 및 DB 커밋
  → Redis ZSET 랭킹 갱신
  → /topic/auctions/{id} 로 AuctionResponse 브로드캐스트
  → 락 해제
```

### 2) 자동 마감 흐름 (`AuctionCloseScheduler` → `AuctionCloseFacade` → `AuctionCloseService`)

```text
[1초 주기, fixedDelay = 1000]
  → 만료 후보 경매 ID만 스칼라 조회 (status = OPEN, endTime <= now / 락 밖, readOnly 트랜잭션)
  → 경매 ID별 try-catch 격리 (단건 실패가 전체 마감 루프를 막지 않으며 다음 주기에 재시도)
  → 입찰과 동일한 Redisson 락 획득 ("auction:lock:{auctionId}", 1초 대기 / 3초 lease)
  → 락 획득 후 현재 시각 재계산 → 트랜잭션 내 엔티티 재조회 및 closeIfExpired(now)
  → DB 커밋 완료 후, 락 해제 전에 /topic/auctions/{id}/closed 로 AuctionClosedMessage 전송
  → 락 해제
```

### 3) 주요 설계 결정

* **락 밖에서는 ID만 조회 (`AuctionRepository.findExpiredAuctionIds`):** 락 획득 직전 입찰로 `endTime`이나 가격이 바뀔 수 있으므로, 엔티티 대신 식별자만 조회하고 락 내부에서 최신 상태를 재조회합니다.
* **입찰과 마감의 동일 락 키 공유:** 마감 직전 스나이핑 방지 연장 입찰과 스케줄러 마감이 동시에 실행되지 않도록 `auction:lock:{auctionId}`로 직렬화하고 중복 마감을 방지했습니다.
* **트랜잭션과 브로드캐스트 계층 분리:** `@Transactional` 서비스는 DB 커밋과 `Optional<AuctionClosedMessage>` 반환까지만 담당하고, 상위 `Facade`가 리턴 이후(커밋 완료 후) 락 해제 전에 알림을 발행해 커밋 전 알림 노출과 롤백 시 오발송 위험을 줄였습니다.
* **종료 알림 DTO·채널 분리 (`AuctionClosedMessage`):** 호출 시점 기준으로 상태를 계산하는 `AuctionResponse` 대신 확정 결과(`auctionId`, `title`, `winner`, `finalPrice`, `endTime`, `closedAt`)를 별도 `record`와 채널로 전달해 기존 클라이언트와 영향을 분리했습니다. (`winner`가 `null`이면 유찰, `finalPrice`는 시작가)
* **스케줄러 설정 (`@ConditionalOnProperty`):** `fixedDelay = 1000`으로 실행 중첩을 피하고, `bidrush.auction-close.scheduler.enabled` 옵션(`matchIfMissing = true`)으로 테스트 환경에서만 스케줄러를 비활성화했습니다.
* **도메인 책임 정리 (`Auction.placeBid()`):** `IllegalStateException` 발생 시 트랜잭션 롤백으로 반영되지 않던 상태 변경 코드(`this.status = CLOSED`)를 제거하고 마감 상태 전환 책임을 자동 마감 흐름으로 단일화했습니다.

## API 명세

| 기능 | Method | URL | 파라미터 / 요청 바디 | 응답 (`200 OK`) |
| --- | --- | --- | --- | --- |
| 경매 생성 | `POST` | `/api/auctions` | Body: `AuctionCreateRequest` | `AuctionResponse` |
| 경매 단건 조회 | `GET` | `/api/auctions/{auctionId}` | Path: `auctionId` (`Long`) | `AuctionResponse` |
| 입찰 요청 | `POST` | `/api/auctions/{auctionId}/bids` | Path: `auctionId` (`Long`) / Body: `BidRequest` (`bidder`, `amount`) | `"입찰에 성공했습니다."` (문자열) |
| 실시간 랭킹 조회 (Redis ZSET) | `GET` | `/api/auctions/ranking` | Query: `type` (기본값 `BID_COUNT`, 선택지: `BID_COUNT`, `PRICE`), `limit` (기본값 `10`) | `List<AuctionRankingResponse>` |
| 랭킹 조회 (MySQL 비교용) | `GET` | `/api/auctions/ranking/db` | Query: `type` (기본값 `BID_COUNT`, 선택지: `BID_COUNT`, `PRICE`), `limit` (기본값 `10`) | `List<AuctionRankingResponse>` |

* 입찰 요청(`POST /api/auctions/{auctionId}/bids`)은 분산 락이 적용된 `BidFacade.placeBid()`를 통해 처리됩니다.
* `/api/auctions/ranking/db`는 Redis ZSET(`GET /api/auctions/ranking`)과의 성능 비교를 위해 분리해 둔 MySQL 직접 조회 엔드포인트입니다.

## WebSocket 채널

| 채널 | 용도 | 메시지 | 비고 |
| --- | --- | --- | --- |
| `/topic/auctions/{id}` | 실시간 입찰 현황 갱신 | `AuctionResponse` | 기존 구독 유지 |
| `/topic/auctions/{id}/closed` | 경매 종료 알림 | `AuctionClosedMessage` | 마감 시 1회 전송 |

* 테스트 페이지(`static/ws-test.js`, `ws-test.css`)에서 종료 채널 수신 시 `CLOSED` 상태 전환, 카운트다운 정지, 입찰 버튼 비활성화, 유찰(`(유찰)`) 표기를 처리하며, 재접속 시에도 `renderAuction()`에서 `status === 'CLOSED'`일 때 버튼을 비활성화합니다.

## 로컬 실행 방법

### 1) MySQL · Redis 실행 (Docker Compose)

```bash
docker compose up -d
```

* MySQL (`bidrush-mysql`): `localhost:3306`, DB `bidrush`, `utf8mb4` / `utf8mb4_unicode_ci`, `TZ=Asia/Seoul`
* Redis (`bidrush-redis`): `localhost:6379`

*(로컬 MySQL이 3306 포트를 이미 사용 중이면 포트 충돌이 발생할 수 있습니다.)*

### 2) 애플리케이션 실행

```bash
./gradlew bootRun
```

## 테스트 실행

```bash
# 일반 테스트 (benchmark 태그 자동 제외)
./gradlew test

# 랭킹 성능 벤치마크 단독 실행
./gradlew test -PincludeBenchmark --tests "com.bidrush.service.AuctionRankingBenchmarkTest" --info
```

* 표준 출력 결과는 `build/reports/tests/test/index.html`의 `standard output` 탭에서도 확인할 수 있습니다.

## 테스트 및 성능 벤치마크

### 자동 마감 통합 테스트 (`AuctionCloseTest`)

* `@SpringBootTest` 환경에서 스케줄러를 비활성화하고 `@MockitoSpyBean SimpMessagingTemplate`과 `ReflectionTestUtils`로 검증
* 검증 시나리오: 입찰 있는 만료 경매 마감 및 메시지 1회 전송 / 입찰 없는 만료 경매(유찰) / 마감 전 경매 보호 / 2회 연속 호출 멱등성 / 마감 후 입찰 차단(`IllegalStateException`) 및 가격 불변

### 랭킹 조회 성능 비교 (`AuctionRankingBenchmarkTest`, `@Tag("benchmark")`)

MySQL 집계·정렬 조회와 Redis `ZSET` 랭킹 조회(`BID_COUNT`, `PRICE`)를 비교했습니다. (측정일: `2026-12-17`, macOS `arm64` 로컬 환경, Docker MySQL `8.0` / Redis `7.2`)

* **데이터셋:** 경매 `30,000`건 / 입찰 `292,910`건(상위 20개 인기 경매 310~500회, 나머지 경매 5~14회) / 상위 `10`건 조회 (시딩 `2.3`초)
* **측정 조건:** 워밍업 `10`회, 단일 스레드 순차 `50`회, 동시 조회 `32`스레드 × `10`회(총 `320`회)
* **정합성 검증:** MySQL TOP 10과 Redis `ZSET` TOP 10의 경매 ID 및 점수(`score`) 일치 검증 (전체 테스트 `7.417s` 통과)

| 조건 | 랭킹 유형 | 저장소 | avg | p50 | p95 | p99 | TPS | 개선 효과 |
| --- | --- | --- | ---: | ---: | ---: | ---: | ---: | --- |
| 순차 50회 | `BID_COUNT` | MySQL | 25.02ms | 24.98ms | 26.85ms | 27.65ms | 40.0 | - |
| 순차 50회 | `BID_COUNT` | Redis ZSET | 2.08ms | 1.85ms | 4.02ms | 5.83ms | 481.5 | avg **91.7%** / p95 **85.0%** 단축, TPS **12.0배** |
| 순차 50회 | `PRICE` | MySQL | 6.08ms | 6.07ms | 6.26ms | 6.29ms | 164.4 | - |
| 순차 50회 | `PRICE` | Redis ZSET | 1.57ms | 1.53ms | 1.77ms | 2.40ms | 636.1 | avg **74.2%** / p95 **71.7%** 단축, TPS **3.9배** |
| 동시 32×10 (320회) | `BID_COUNT` | MySQL | 125.02ms | 119.95ms | 334.48ms | 445.21ms | 223.0 | - |
| 동시 32×10 (320회) | `BID_COUNT` | Redis ZSET | 10.60ms | 9.07ms | 28.56ms | 38.54ms | 2,627.3 | avg **91.5%** / p95 **91.5%** 단축, TPS **11.8배** |
| 동시 32×10 (320회) | `PRICE` | MySQL | 33.41ms | 16.71ms | 113.65ms | 168.00ms | 765.3 | - |
| 동시 32×10 (320회) | `PRICE` | Redis ZSET | 8.40ms | 6.17ms | 25.51ms | 34.07ms | 3,035.2 | avg **74.9%** / p95 **77.6%** 단축, TPS **4.0배** |

* **`EXPLAIN` 분석 결과:**
    * **`BID_COUNT` (`bid` 테이블):** `type=index`, `key=FKhexc6i4j8i0tmpt8bdulp6g3g`, `rows=292910`, `filtered=100.0`, `Extra=Using index; Using temporary; Using filesort`
        * 외래키 인덱스를 사용해 테이블 본문 대신 인덱스만 읽었지만(`Using index`), `GROUP BY` 집계를 위해 292,910건의 인덱스 전체를 훑은 뒤 임시 테이블 생성(`Using temporary`)과 정렬(`Using filesort`)을 수행했습니다.
    * **`PRICE` (`auction` 테이블):** `type=ALL`, `possible_keys=null`, `key=null`, `rows=30000`, `filtered=90.0`, `Extra=Using where; Using filesort`
        * 정렬에 사용할 인덱스가 없어 30,000건 전체를 스캔(`type=ALL`)한 뒤 조건 필터링(`Using where`)과 정렬(`Using filesort`)을 수행했습니다.
    * *(동시 조회 격차는 위 집계·정렬 비용과 RDBMS 커넥션 풀 대기 경합이 겹친 결과로 해석 가능하며, 입찰 시점의 Redis 쓰기 오버헤드는 측정 범위 외입니다.)*

## 현재 구조의 한계 및 향후 개선 방향

* **단일 서버 `SimpleBroker`:** 서버를 여러 대로 확장하면 다른 인스턴스에 연결된 클라이언트에 브로드캐스트되지 않으므로, 다중 서버 확장 시 Redis Pub/Sub 또는 외부 메시지 브로커 연동이 필요합니다.
* **1초 폴링 스케줄러:** 경매 수가 늘어나면 1초마다 DB 조회 부하가 발생하고 최대 약 1초의 마감 지연이 생길 수 있어, 트래픽 증가 시 `(status, end_time)` 인덱스 확인 및 지연 큐(`RDelayedQueue` 또는 마감 시각 score 기반 Redis `ZSET`) 전환을 검토할 수 있습니다.
* **랭킹 갱신 정합성:** DB 커밋 후 Redis `ZSET` 갱신 단계에서 Redis 장애가 발생하면 DB와 랭킹이 어긋날 수 있으므로, 재동기화 배치나 이벤트 기반 보상 처리를 보완할 수 있습니다.