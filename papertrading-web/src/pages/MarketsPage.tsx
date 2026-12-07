import { tickerCoin } from '../features/market/liveProtocol';
import { BarChart3, LayoutGrid } from 'lucide-react';
import { Link, NavLink, useMatch, useSearchParams } from 'react-router-dom';
import { PageHeading } from '../components/AppShell';
import { MarketOverview } from '../features/market/MarketOverview';
import { ExchangeMarketList, useWonMarkets } from '../features/market/ExchangeMarketList';
import { TradingData } from '../features/market/TradingData';
import type { TradingDemo } from '../features/trading/useTradingDemo';
import { MarketConnection } from '../features/market/MarketConnection';
import { isLiveMarket, useMarketOverview } from '../features/market/useMarketFeed';

export function MarketsPage({ demo }: { demo: TradingDemo }) {
  const isTradingData = useMatch('/markets/trading-data');

  if (isLiveMarket && !isTradingData) return <ExchangeOverview demo={demo} />;
  return <>
    <PageHeading title="마켓" subtitle="새로운 기회를 발견하는 곳. 시장의 흐름을 한눈에 확인하세요."
      statusLabel={isLiveMarket ? '바이낸스 · 원화 환산' : undefined} />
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
    {isLiveMarket ? <BinanceStatistics /> : isTradingData ? <TradingData coins={demo.coins} /> : <MarketOverview demo={demo} />}
  </>;
}

function BinanceStatistics() {
  const currency = 'KRW';
  const { frame, connection } = useMarketOverview(currency);
  const coins = (frame?.tickers ?? []).map(tickerCoin);
  const marketCount = frame?.symbols?.length ?? coins.length;
  return <>
    <MarketConnection connection={connection} status={frame?.status} rate={frame?.rate} currency={currency} />
    {marketCount === 0 ? <section className="panel chart-empty" role="status">
      실시간 시세를 기다리고 있습니다. 서버가 실행 중인지 확인해 주세요.
    </section> : <TradingData coins={coins} marketCount={marketCount} currency={currency} live />}
  </>;
}

function ExchangeOverview({ demo }: { demo: TradingDemo }) {
  const won = useWonMarkets();
  const [params] = useSearchParams();
  const query = params.get('q') ?? '';
  return <div className="exchange-home">
    <div className="exchange-heading"><h1>거래소</h1><Link to="/markets/trading-data">시장 통계 ↗</Link></div>
    <ExchangeMarketList key={query} demo={demo} won={won} initialQuery={query} />
  </div>;
}
