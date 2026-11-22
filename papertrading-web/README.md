# papertrading-web

Paper Trading의 React 클라이언트 프로토타입입니다. 바이낸스·업비트의 종목 목록,
차트, 호가, 주문창 배치를 참고하고 고유한 다크 테마를 적용했습니다.

## 실행

Node.js 22.21 이상을 기준으로 합니다.

```sh
npm ci
npm run dev
```

기본 주소: http://127.0.0.1:5173

```sh
npm run build
npm test
```

## 화면

| 경로 | 기능 |
| --- | --- |
| `/markets` | 마켓 개요: 기존 요약 카드, 전체·관심·상승 종목, 검색·정렬 |
| `/markets/trading-data` | Trading Data: Hot Coins, Top Gainers, Top Losers |
| `/markets/BTC` | 종목 상세: 차트·십자선 가격/시간, 시간 간격 변경, 예시 호가, 시장가 모의 주문 |
| `/portfolio` | 보유 자산, 평가금액, 손익, 자산 비중 |
| `/portfolio?tab=history` | 이번 세션의 모의 체결 내역 |

첫 화면과 로고는 마켓 목록으로 연결됩니다. 마켓에서 코인을 선택하면 상세 거래 화면으로 이동합니다.
마켓에 들어가면 `개요`가 기본으로 표시됩니다. `Trading Data`는 별도 주소를 사용해
새로고침·뒤로가기·직접 접속 시에도 해당 화면을 유지합니다.
세 랭킹은 최대 10개까지 표시하며 종목을 누르면 상세 거래 화면으로 이동합니다.
Hot Coins는 현재 예시의 24시간 거래대금 내림차순, Top Gainers는 양수 등락률 내림차순,
Top Losers는 음수 등락률 오름차순입니다. 해당 조건에 맞는 종목만 표시합니다.
기존 `/trade`는 `/markets`로, `/trade/BTC` 같은 종목 주소는 `/markets/BTC`로 이동합니다.
차트 위에 마우스를 올리면 오른쪽 축에 해당 위치의 가격, 아래 축에 봉 시작 시각(KST)이 표시됩니다.

## 현재의 연습 규칙

- 시세·차트·호가·미니 차트는 고정된 예시이며 실제 시장 데이터가 아닙니다.
- 최초 가상 원금은 10,000,000 KRW입니다. 예시 보유 자산 BTC·ETH·SOL과 남은 현금으로 시작합니다.
- 주문은 표시된 예시 가격으로 즉시 체결됩니다. 수수료는 0.05%, 최소 주문 금액은 5,000원입니다.
- 주문 수량은 소수점 8자리까지 입력할 수 있습니다.
- 평균 매수가는 매수 수수료를 포함한 취득원가 기준입니다.
- 총 투자손익은 현재 자산 평가금액과 현금의 합에서 최초 원금을 뺀 값입니다.
- 주문·관심 종목은 현재 브라우저 세션의 메모리에만 있으며, 새로고침하면 초기화됩니다.
- 로그인, 실제 주문, 외부 시세 연동, 영구 저장은 구현 범위에 포함되지 않습니다.

## 코드 구성

```text
src/
  components/           공통 헤더·안내·푸터
  features/
    market/             예시 시세 데이터, 종목 목록, 차트
    trading/            모의 계정 상태, 주문 계산, 호가·주문 UI
  pages/                마켓 목록·종목 상세·내 자산 화면
  shared/               숫자 표시와 공통 UI
  styles.css            다크 테마와 반응형 배치
```

`features/market/market.ts`에 예시 시세를, `features/trading/useTradingDemo.ts`에
계정 상태와 주문 실행을 모았습니다.
실제 연동 시 데이터 공급 부분을 바꾸고 주문 검증·체결·잔고 계산은 서버로 이전합니다.
현재의 부동소수점 계산은 화면 연습용이며 운영용 정산 로직이 아닙니다.

## 실시간 통신 결정

- 시세 서버와 React 클라이언트 사이의 실시간 데이터 전달은 **WebSocket**을 사용합니다.
- 현재 화면은 Mock 데이터를 사용하며 실제 WebSocket 연결은 아직 구현하지 않았습니다.
- 서버 주소, 인증, 종목 구독·해제 메시지와 시세 이벤트 형식은 서버 연동 단계에서 정합니다.
- 연결 상태 표시, 재연결, 끊긴 동안의 시세 복구도 실제 연동 시 구현합니다.
- 주문 요청과 과거 데이터 조회 방식은 이번 결정에 포함하지 않습니다.

브라우저 전체를 새로고침하거나 주소를 직접 열 때에도 React 경로가 동작하려면,
배포 서버에 `index.html`로 되돌리는 SPA fallback 설정이 필요합니다.

참고: [Binance 현물 거래](https://www.binance.com/en/trade/BTC_USDT),
[Binance Trading Data](https://www.binance.com/en/markets/trading_data/rankings),
[Upbit 거래소](https://upbit.com/exchange?code=CRIX.UPBIT.KRW-BTC).
