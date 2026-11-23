import { BarChart3, LayoutGrid } from 'lucide-react';
import { NavLink, useMatch } from 'react-router-dom';
import { PageHeading } from '../components/AppShell';
import { MarketOverview } from '../features/market/MarketOverview';
import { TradingData } from '../features/market/TradingData';
import type { TradingDemo } from '../features/trading/useTradingDemo';
import { CurrencySwitch, MarketConnection } from '../features/market/MarketConnection';
import { isLiveMarket, useCurrency, useMarketOverview } from '../features/market/useMarketFeed';
import type { Currency } from '../features/market/liveProtocol';

export function MarketsPage({ demo }: { demo: TradingDemo }) {
  const isTradingData = useMatch('/markets/trading-data');
  const [currency, setCurrency] = useCurrency();

  return <>
    <PageHeading title="마켓" subtitle="새로운 기회를 발견하는 곳. 시장의 흐름을 한눈에 확인하세요."
      statusLabel={isLiveMarket ? `바이낸스 · ${currency}` : undefined} />
    <nav className="market-section-nav" aria-label="마켓 메뉴">
      <NavLink to="/markets" end>
        <LayoutGrid size={16} aria-hidden="true" />
        개요
      </NavLink>
      <NavLink to="/markets/trading-data">
        <BarChart3 size={16} aria-hidden="true" />
        Trading Data
      </NavLink>
    </nav>
    {isLiveMarket ? <>
      <div className="live-market-toolbar"><span>바이낸스 현물 마켓</span>
        <CurrencySwitch value={currency} onChange={setCurrency} /></div>
      <LiveOverview key={currency} demo={demo} currency={currency} rankings={Boolean(isTradingData)} />
    </> : isTradingData ? <TradingData coins={demo.coins} /> : <MarketOverview demo={demo} />}
  </>;
}

function LiveOverview({ demo, currency, rankings }: {
  demo: TradingDemo; currency: Currency; rankings: boolean;
}) {
  const { frame, connection } = useMarketOverview(currency);
  const coins = (frame?.tickers ?? []).flatMap((ticker) => {
    const coin = demo.coins.find((item) => `${item.symbol}USDT` === ticker.symbol);
    return coin ? [{ ...coin, price: ticker.price, high: ticker.high, low: ticker.low,
      volume: ticker.volume, change: ticker.change }] : [];
  });
  return <>
    <MarketConnection connection={connection} status={frame?.status} rate={frame?.rate} currency={currency} />
    {coins.length === 0 ? <section className="panel chart-empty" role="status">
      실시간 시세를 기다리고 있습니다. 서버가 실행 중인지 확인해 주세요.
    </section> : rankings ? <TradingData coins={coins} currency={currency} live />
      : <MarketOverview demo={{ ...demo, coins }} currency={currency} live />}
  </>;
}
