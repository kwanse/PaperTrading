import { useState } from 'react';
import { Link, useParams } from 'react-router-dom';
import { PageHeading } from '../components/AppShell';
import { PriceChart } from '../features/market/PriceChart';
import { LiveOrderBook, RecentTrades } from '../features/market/LiveOrderBook';
import { CurrencySwitch, MarketConnection } from '../features/market/MarketConnection';
import { useCurrency, useMarketFeed } from '../features/market/useMarketFeed';
import { currentMarketPrice, matchesSelection } from '../features/market/liveProtocol';
import { intervalMilliseconds, mockCoins } from '../features/market/market';
import type { ChartInterval, Coin } from '../features/market/market';
import type { Currency } from '../features/market/liveProtocol';
import { formatMarketVolume, formatPrice } from '../shared/format';
import { Change, CoinIcon } from '../shared/ui';

export function LiveTradePage() {
  const { symbol = 'BTC' } = useParams();
  const [currency, setCurrency] = useCurrency();
  const coin = mockCoins.find((item) => item.symbol === symbol);
  if (!coin) return <div className="not-found"><h1>지원하지 않는 종목입니다.</h1>
    <Link to="/markets">마켓으로 돌아가기</Link></div>;
  return <>
    <PageHeading title={`${coin.name} 마켓`} subtitle="실시간 호가와 시장 체결, 캔들 차트를 확인하세요."
      parent={{ to: '/markets', label: '마켓' }} statusLabel={`바이낸스 · ${currency}`} />
    <div className="live-market-toolbar"><Link to="/markets">← 전체 마켓</Link>
      <CurrencySwitch value={currency} onChange={setCurrency} /></div>
    <MarketDetail key={`${symbol}-${currency}`} coin={coin} currency={currency} />
  </>;
}

function MarketDetail({ coin, currency }: { coin: Coin; currency: Currency }) {
  const [interval, setInterval] = useState<ChartInterval>('1H');
  const selection = { symbol: `${coin.symbol}USDT`, currency, interval };
  const feed = useMarketFeed(selection);
  const frame = feed.frame && matchesSelection(feed.frame, selection) ? feed.frame : null;
  const bars = frame ? (feed.history?.candles ?? frame.candles) : [];
  const ticker = frame?.ticker;
  const currentPrice = currentMarketPrice(frame);
  const before = feed.history ? feed.history.before : bars[0]?.time;
  const incomplete = bars.some((bar) => !bar.complete);
  const hasGaps = bars.some((bar, index) =>
    index > 0 && bar.time - bars[index - 1].time > intervalMilliseconds[interval]);
  const chartPage = feed.history ? `history-${feed.history.candles.at(-1)?.time}` : 'live';

  return <>
    <MarketConnection connection={feed.connection} status={frame?.status} rate={frame?.rate} currency={currency} />
    <section className="panel quote-header">
      <div className="quote-coin"><CoinIcon coin={coin} /><div><h2>{coin.name}</h2>
        <span>{coin.symbol}/{currency} <i>현물</i></span></div></div>
      <div className="quote-main"><strong>
        {currentPrice ? formatPrice(currentPrice.price, currency) : '—'}<small>{currency}</small></strong>
        <div>{ticker && <Change value={ticker.change} />}<span>24h · USDT 기준 등락률</span></div></div>
      <div className="quote-stat"><span>24h 고가</span><strong>{ticker ? formatPrice(ticker.high, currency) : '—'}</strong></div>
      <div className="quote-stat"><span>24h 저가</span><strong>{ticker ? formatPrice(ticker.low, currency) : '—'}</strong></div>
      <div className="quote-stat"><span>24h 거래대금</span><strong>{ticker ? formatMarketVolume(ticker.volume) : '—'}</strong></div>
    </section>
    {currentPrice && <p className="market-footnote">현재가 기준 시각 ·
      {new Date(currentPrice.time).toLocaleString('ko-KR', { timeZone: 'Asia/Seoul', hour12: false })} KST</p>}
    {currency === 'KRW' && <p className="market-footnote">현재가·24h 지표·호가·체결은 현재 테더 가격으로 환산합니다.
      캔들은 각 초 시작 시점에 유효했던 테더 가격으로 계산합니다.</p>}
    <div className="live-trading-layout"><div>
      <div className="history-toolbar">
        <span>{feed.history ? '과거 캔들' : '실시간 차트'} · {currency === 'KRW' ? '최근 30일' : '최대 5년'}</span>
        <div><button disabled={feed.loading || !before} onClick={() => before && feed.loadOlder(before)}>
          {feed.loading ? '불러오는 중…' : '이전 300개'}</button>
          <button disabled={!feed.history && !feed.loading} onClick={feed.returnToLive}>최신으로</button></div>
      </div>
      <PriceChart key={`${interval}-${chartPage}`} coin={coin} candles={bars}
        interval={interval} onIntervalChange={setInterval} currency={currency}
        currentPrice={feed.history ? undefined : currentPrice?.price ?? null} />
      {feed.historyError && <p className="market-footnote negative" role="alert">{feed.historyError}</p>}
      {incomplete && <p className="market-footnote">진행 중이거나 일부 구간을 복구 중인 봉이 포함되어 있습니다.</p>}
      {hasGaps && <p className="market-footnote">아직 복구되지 않은 시간 구간이 있습니다. 수집된 캔들만 표시합니다.</p>}
      <section className="panel live-account-note"><h2>모의투자 주문</h2>
        <p>실시간 시세에 맞춘 주문·잔고 기능을 준비 중입니다.</p>
        <Link to="/portfolio">기존 연습용 자산 보기 →</Link></section>
    </div><div className="live-market-depth">
      <LiveOrderBook book={frame?.book ?? null} currentPrice={currentPrice} symbol={coin.symbol} currency={currency} />
      <RecentTrades trades={frame?.trades ?? []} symbol={coin.symbol} currency={currency} /></div></div>
  </>;
}
