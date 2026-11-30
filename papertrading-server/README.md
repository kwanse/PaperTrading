# papertrading-server

Kotlin 2.1 / Spring Boot 3.5 / JDK 21 기반 시세 서버입니다.
공개 시장 데이터만 사용하며 바이낸스·업비트 API 키는 필요하지 않습니다.

## 실행

저장소 루트에서 PostgreSQL을 시작한 뒤 이 디렉터리에서 서버를 실행합니다.

```sh
docker compose up -d postgres
cd papertrading-server
./gradlew bootRun
```

이미 이 디렉터리라면 `docker compose -f ../compose.yml up -d postgres`를 사용합니다.
기본 HTTP 주소는 `http://127.0.0.1:8080`, 연결 상태 확인은 `/actuator/health`입니다.
기본 설정은 당일 시세를 수집하고 과거 차트에는 모의 저장소를 사용합니다.

| 환경 변수 | 기본값 | 용도 |
| --- | --- | --- |
| `DATABASE_URL` | `jdbc:postgresql://localhost:5432/papertrading` | PostgreSQL 연결 |
| `DATABASE_USER` / `DATABASE_PASSWORD` | `papertrading` | 로컬 개발 계정 |
| `MARKET_SYMBOLS` | `BTCUSDT,ETHUSDT,SOLUSDT` | 수집 종목, 쉼표 구분, 최대 20개 |
| `MARKET_ENABLED` | `true` | 외부 수집·다운로드 활성화 |
| `MARKET_JOURNAL_PATH` | `./var/journal` | RocksDB 영구 저장 경로 |
| `MARKET_DAILY_ARCHIVE` | `true` | UTC 일별 이관과 모의 Object Storage 조회. `false`는 기존 PostgreSQL 과거 복구 방식 |
| `MARKET_ARCHIVE_PATH` | `./var/archives` | ZIP 다운로드 임시 경로 |
| `MARKET_ALLOWED_ORIGINS` | `http://127.0.0.1:5173,http://localhost:5173` | 브라우저 WebSocket 출처 |
| `PORT` | `8080` | 서버 포트 |

기존 클라이언트의 종목 메타데이터는 BTC·ETH·SOL·XRP·DOGE·ADA·AVAX·LINK·DOT·SUI입니다.
초기에는 기본 3개를 수집하고 `MARKET_SYMBOLS`로 확대할 수 있습니다.
## 일별 캔들 이관

기본 모드에서 UTC 당일 캔들은 로컬 PostgreSQL 볼륨에 저장합니다. 매일 00:00 UTC(09:00 KST)에
전날 수집한 USDT 원본 초봉을 종목별로 한 객체씩 이관합니다. 재시작 시 미완료 날짜부터 이어갑니다.

- 파일에는 UTC 날짜와 버전을 기록합니다. 시각은 직전 봉과의 초 차이, 시가는 직전 종가와의 차이,
  고가·저가·종가는 현재 시가와의 차이로 표현합니다. 소수는 스케일과 부호 있는 정수로 기록하고
  거래량·거래대금·표본 수·완료 여부를 함께 Zstd 레벨 9로 압축합니다.
- 모의 저장소는 전달받은 압축 바이트의 SHA-256을 반환합니다. 업로드 중에는 해당 날짜 전체를 로컬에서
  조회합니다. 파일별 검증 결과를 DB에 기록하고, 모든 성공이 확인된 날짜만 한 트랜잭션으로 전환합니다.
  실패 시 1분마다 미확인 파일을 재시도하며, 이관 도중 정정된 종목은 새 버전으로 다시 보냅니다.
- 모의 저장소는 받은 원본을 보존하지 않습니다. 전환 후 과거 API와 WebSocket 차트에는 OHLC가 1,
  거래량이 0인 고정 봉을 요청한 간격으로 생성합니다. 오늘의 누락 구간은 빈 구간으로 두고,
  도입 전 날짜에 이미 저장된 로컬 실측값은 우선해서 읽습니다.
- 날짜 전환 뒤 남은 집계가 끝나면 해당 날짜의 장중 파티션을 삭제합니다. 기존 월별 파티션은 해당 날짜의
  행을 지워 공간을 재사용합니다. 현재 주의 일봉·주봉은 주봉 계산이 끝날 때까지 유지합니다.
- 일별 모드의 REST 복구는 당일 캔들과 환율을 대상으로 합니다. 5년치 ZIP 백필은 기존 모드에서 실행됩니다.
  `MARKET_DAILY_ARCHIVE=false`는 별도로 전체 과거 데이터를 PostgreSQL에 보관하는 모드입니다.

## 저장과 멱등성

```text
Binance kline_1s / Upbit candle.1s → RocksDB live WAL → PostgreSQL
REST / 검증한 ZIP                 → RocksDB history WAL → PostgreSQL
                                                       ↓
                                        원본 UPSERT + 체크포인트 + 재집계 작업
                                                       ↓
                                       KRW 1s / 15m → 1H → 4H → 1D → 1W
```

- 수신 원본은 WAL을 켜고 `sync=true`로 RocksDB에 기록한 후 화면용 메모리에 반영합니다.
- 큐의 키는 불변 시퀀스입니다. 캔들 키는 `(symbol, currency, interval, open_time)`입니다.
  늦게 도착한 정정도 새 시퀀스로 들어가므로 이전 배치 정리가 새 정정을 삭제하지 않습니다.
- 큐별 producer UUID는 RocksDB에 보존합니다. 새 디스크에서는 새 UUID를 사용합니다.
- PostgreSQL 트랜잭션에서 COPY staging, 원본 UPSERT, 재집계 작업 등록, 처리 시퀀스 갱신을 함께 커밋합니다.
  DB 커밋 후에만 RocksDB 항목을 정리합니다. 응답 유실이나 재시작으로 다시 전달되어도 DB 체크포인트로 건너뜁니다.
- 원본 충돌 우선순위는 REST 확정값, WebSocket 확정봉, 아카이브 순이며 같은 출처에서는 revision을 비교합니다.
  가격·수량을 절대값으로 대체하고 집계 봉도 원본에서 다시 계산합니다. 재처리 시 거래량을 누적 가산하지 않습니다.
- 집계 작업은 행 잠금으로 가져오고 계산·상위 작업 등록·작업 삭제를 하나의 트랜잭션에서 수행합니다.
- 프로세스당 RocksDB 단일 소유자를 사용하고 PostgreSQL advisory lock으로 DB당 서버 하나를 강제합니다.
  현재 구현은 수집·조회 단일 인스턴스입니다. 여러 서버로 확장하려면 수집 소유권과 공유 캐시를 먼저 분리해야 합니다.
- 기본 큐 상한은 각각 10만 건, 디스크 여유 공간 하한은 2 GiB입니다.
  과거 수집은 큐 절반부터 대기합니다. 기록 실패 시 실시간 스트림을 끊고 REST 복구 커서를 유지합니다.

호가와 최근 체결은 화면용 메모리입니다. 20단계 호가는 매번 전체 교체하고 재연결 시 초기화합니다.
체결은 REST 최근 100건과 WebSocket을 거래 ID로 합쳐 중복을 제거합니다. 전체 과거 체결·호가를 영구 저장하지 않습니다.

## 처음 시작하거나 중단 후 복구할 때

1. RocksDB에 남은 큐를 DB 체크포인트와 대조하며 재처리합니다.
2. 실시간 구독을 시작하고, 최근 1초 봉을 REST로 계속 대조합니다. 저장된 복구 커서 이후를 순서대로 채웁니다.
3. 당일 00:00 UTC부터 최근 구간까지 별도로 채워 최초 실행 시 당일 중간 구간도 빠뜨리지 않습니다.
4. 기존 전체 이력 모드에서는 현재 월의 완료된 일별 ZIP, 이전 월부터 5년 범위의 월별 ZIP을 처리합니다.
   SHA-256 `.CHECKSUM`을 확인한 파일만 읽고, 마이크로초 타임스탬프를 밀리초로 정규화합니다.
5. 전체 파일을 큐에 기록한 뒤 완료 마커를 기록합니다. 파일 중간에 멈추면 다시 읽어도 UPSERT로 안전하게 대체됩니다.
   월별 파일이 없으면 일별 파일을 시도합니다. 404를 복구 완료로 처리하지 않습니다.
6. 업비트 초봉을 과거 방향으로 조회해 당일 환율을 채웁니다. 전체 이력 모드의 복구 범위는 30일과 그 직전 가격입니다.
   최근 구간은 별도 커서로 계속 확인합니다. 429/418은 `Retry-After` 대기 후 재시도합니다.

큐 처리 시퀀스와 원천 시세 복구 커서는 서로 다릅니다.
RocksDB 볼륨과 PostgreSQL 볼륨을 모두 보존해야 합니다. 볼륨 자체 소실은 프로세스 중단과 다른 장애입니다.
이 구현은 로컬 커밋·코드 작성 단계이며, 실제 5년 데이터 다운로드는 실행하지 않았습니다.

## 통화·시간 규칙

- 원본은 Binance Spot USDT입니다. 실제 USD 환율로 간주하지 않습니다.
- `KRW = USDT 가격 × 업비트 KRW-USDT 가격`입니다.
- 원화 초봉은 그 초 시작 전의 마지막 테더 초봉 종가로 OHLC 각각을 환산합니다.
  그 사이가 REST로 확인된 범위에 포함되어야 합니다. 환율 공백을 현재 가격이나 1로 채우지 않습니다.
- 테더 거래가 없던 초에는 확인된 범위 안에서만 이전 값을 사용합니다.
  환율 정정이 오면 다음 환율까지 영향을 받는 원화 초봉과 상위 봉을 재계산합니다.
- 실시간 원화 미확정 환산은 `complete=false`이며, 확인된 DB 값이 도착하면 대체합니다.
- 현재가·24h 고저가/거래대금·현재 호가/최근 체결 표시는 현재 테더 가격으로 환산합니다.
  24h 등락률은 USDT 기준입니다. 역사적 원화 캔들 OHLC와 의미가 달라 화면에 명시합니다.
- 봉 경계는 UTC입니다. 일봉은 00:00, 주봉은 월요일 00:00입니다. 브라우저 시간 표시는 KST입니다.
- USDT 조회는 최근 5개 달력 연도, KRW는 최근 30일로 제한합니다.
  봉 시작 시각이 제한 이전인 경계 봉은 제외합니다. 로컬에서 조회하는 날짜의 미복구 구간은 비워 둡니다.

## 조회 API

```http
GET /api/markets?currency=USDT
GET /api/markets/BTCUSDT/candles?currency=KRW&interval=15m&before=1795392000000&limit=300
```

`interval`은 `1s`, `15m`, `1H`, `4H`, `1D`, `1W`이며 `before`는 배타적 밀리초 시각입니다.
응답은 시간 오름차순 `candles`, 다음 요청용 `before`, 조회 하한 `cutoff`를 포함합니다. 최대 300개입니다.
봉의 `samples`는 포함된 초 개수, `complete`는 전체 초가 확인되었는지 나타냅니다.

WebSocket 주소는 `/ws/market`입니다. 연결 후 아래 구독 메시지를 보냅니다.

```json
{"symbol":"BTCUSDT","currency":"KRW","interval":"1H"}
```

종목을 생략하면 전체 수집 종목의 티커 목록을 받습니다.

```json
{"currency":"USDT"}
```

- `snapshot`: 최근 300개 캔들, 현재가, 호가, 최근 체결, 테더 가격, 연결·저장 상태.
- `update`: 변경된 캔들과 최신 호가·체결·현재가. 캔들은 시각을 키로 **대체**합니다.
- `overview`: 마켓 개요/Trading Data용 티커 목록.
- `sequence`는 연결별 증가값입니다. 재연결 시 새 snapshot으로 교체합니다.
- 새 구독을 보내면 같은 연결의 이전 구독을 대체합니다. 메시지 최대 2 KiB, 연결 상한 500개입니다.
- `status.pendingLive`, `pendingHistory`, `storageHealthy`로 저장 지연을 확인할 수 있습니다.
  원천 연결 상태와 현재가 수신 시각도 함께 표시합니다. 상세 복구 오류는 서버 로그를 확인합니다.

## 조회 성능과 검증 범위

날짜별 또는 기존 월별 파티션과 `(symbol, currency, interval, open_time)` 인덱스, 키셋 페이지 조회를 사용합니다.
과거 상위 봉은 저장된 집계값을 읽고, 현재 봉만 하위 봉으로 계산합니다.
주봉 요청마다 수십만 초봉을 읽지 않도록 15m → 1H → 4H → 1D → 1W 계층을 사용합니다.
최근 300개 결과는 구독 키별 750ms 캐시로 공유하며 소켓에는 바뀐 봉만 보냅니다.
느린 클라이언트는 별도 전송 작업으로 처리하고 클라이언트별 동시 전송을 하나로 제한합니다.

```sh
# 컴파일과 패키징만 수행
./gradlew compileKotlin compileTestKotlin bootJar -x test

# 사용자가 테스트 실행을 선택할 때. DB 통합 테스트에는 Docker가 필요합니다.
./gradlew test
```

단위·통합 테스트 코드는 집계, 시각 단위, 보존 경계, 큐 재열기, DB 커밋 후 재전달,
트랜잭션 롤백, 늦은 정정, 출처 우선순위, 환율 공백·정정을 다룹니다.
일별 이관 테스트는 압축 왕복, 불완전한 업로드 재시도, 정정, 날짜 경계의 REST·스냅샷 조회와 로컬 정리를 검증합니다.

원천 규격: [Binance WebSocket](https://developers.binance.com/docs/binance-spot-api-docs/web-socket-streams),
[Binance public data](https://github.com/binance/binance-public-data),
[Upbit 초봉 REST](https://docs.upbit.com/kr/reference/list-candles-seconds),
[Upbit 캔들 WebSocket](https://docs.upbit.com/kr/reference/websocket-candle).
