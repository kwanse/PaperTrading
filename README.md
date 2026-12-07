# Paper Trading

모의 코인 투자 서비스입니다. React 클라이언트와 Kotlin Spring Boot 서버를
하나의 Git 저장소에서 관리합니다.

저장소: https://github.com/kwanse/PaperTrading

## 저장소 구조

```text
PaperTrading/
  papertrading-web/       React + TypeScript + Vite 클라이언트
  papertrading-server/    Kotlin + Spring Boot 시세 수집·조회 서버
  compose.yml            로컬 PostgreSQL
  AGENTS.md              개발, 브랜치, 커밋 규칙
  README.md              프로젝트 공통 안내
```

Git은 저장소 루트에서 관리합니다. 클라이언트와 서버 폴더 안에는 별도 저장소를 만들지 않습니다.
각 프로젝트는 자체 의존성과 빌드 설정을 갖습니다.
로컬 폴더 이름은 `paper-trading-workspace`여도 같은 구조로 사용할 수 있습니다.

## 현재 개발 상태

- 클라이언트: 마켓 개요, Trading Data, 종목 상세와 차트, 모의 주문, 내 자산 화면을 구현했습니다.
- 서버: 바이낸스·업비트 WebSocket 수신, 인스턴스 디스크의 RocksDB 저널·캔들 저장소와 과거 복구를 구현했습니다.
- 실시간 화면: 현재가, 호가, 최근 시장 체결, 캔들, 마켓 개요와 Trading Data를 서버에 연결합니다.
- 캔들: 1s 원본에서 15m·1H·4H·1D·1W를 계산합니다. USDT는 최대 5년, KRW는 최근 30일입니다.
- 원화 환산: 업비트 KRW-USDT 가격을 사용합니다. 당일은 디스크에 수집된 캔들, 이전 날짜는 PackStorage에서 읽은 캔들을 표시합니다. 누락된 시간은 비워 둡니다.
- 회원은 모의 원화 1,000만 원으로 시작합니다. 내 자산에서 업비트 호가로 테더를 사고팔고,
  종목 화면에서 바이낸스 USDT 현물 호가로 모의 주문을 체결합니다.
- 내 자산은 원화 손익과 누적 수수료를 표시합니다. 투자자 랭킹은 전체·종목별, 누적·이번 달,
  실현손익·보유분 포함 손익을 조합해 조회합니다.

## 서버 실행

서버에는 JDK 21과 회원 데이터용 PostgreSQL이 필요합니다. 기본값은 바이낸스에서 거래 중인 USDT 현물 전체이며 신규 상장을 자동 반영합니다.

```sh
docker compose up -d --wait postgres
cd papertrading-server
./gradlew bootRun
```

서버는 http://127.0.0.1:8080 에서 실행됩니다. 기본 모드에서는 당일 실측값을 서버 인스턴스 디스크의 RocksDB에서 조회합니다.
UTC 자정에 전날 초봉을 종목별로 압축해 PackStorage로 이관합니다. 접속 주소는 `MARKET_PACK_STORAGE_URL`로 설정합니다.
재시작·재배포 시 `papertrading-server/var/candles/`와 `papertrading-server/var/journal/`을 보존하세요.
설정, 복구 방식, 메시지 규격은 [서버 README](papertrading-server/README.md)에 정리했습니다.

## 클라이언트 실행

Node.js 22.21 이상을 기준으로 합니다. 저장소 루트에서 실행합니다.

```sh
cd papertrading-web
npm ci
npm run dev
```

기본 주소는 http://127.0.0.1:5173 입니다.
개발 서버가 `/api`와 `/ws` 요청을 Kotlin 서버로 전달합니다.
서버 없이 기존 예시 화면을 보려면 `papertrading-web/.env.local`에 `VITE_MARKET_MODE=mock`을 설정합니다.

저장소 루트에서 빌드와 테스트를 실행할 수도 있습니다.

```sh
npm --prefix papertrading-web run build
npm --prefix papertrading-web test
```

화면 경로, 모의 거래 규칙과 클라이언트 구성은
[클라이언트 README](papertrading-web/README.md)를 참고하세요.

## 개발 흐름

- `main`을 기준으로 `feature/`, `refactor/`, `fix/` 작업 브랜치를 만듭니다.
- 클라이언트와 서버 변경이 한 기능에 속하면 같은 작업 브랜치에서 진행합니다.
- 커밋은 의미 있는 작업 단위로 나누고 `[feat]`, `[refactor]`, `[fix]`, `[chore]` 접두사를 사용합니다.
- 작업 브랜치에서 변경을 검증하고 PR을 통해 `main`에 병합합니다.
- `main` 병합 시 CI/CD로 즉시 배포하는 것을 운영 원칙으로 합니다.
  실제 배포 대상과 워크플로는 아직 설정하지 않았습니다.
- CI/CD 구성 시 클라이언트와 서버의 검사·배포 작업은 분리하고,
  변경 경로와 공통 설정의 영향을 기준으로 실행 범위를 정합니다.

세부 개발 규칙은 [AGENTS.md](AGENTS.md)를 따릅니다.
