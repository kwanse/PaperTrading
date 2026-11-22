import { BarChart3, LayoutGrid } from 'lucide-react';
import { NavLink, useMatch } from 'react-router-dom';
import { PageHeading } from '../components/AppShell';
import { MarketOverview } from '../features/market/MarketOverview';
import { TradingData } from '../features/market/TradingData';
import type { TradingDemo } from '../features/trading/useTradingDemo';

export function MarketsPage({ demo }: { demo: TradingDemo }) {
  const isTradingData = useMatch('/markets/trading-data');

  return <>
    <PageHeading title="마켓" subtitle="새로운 기회를 발견하는 곳. 시장의 흐름을 한눈에 확인하세요." />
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
    {isTradingData ? <TradingData coins={demo.coins} /> : <MarketOverview demo={demo} />}
  </>;
}
