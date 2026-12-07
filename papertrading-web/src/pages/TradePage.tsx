import { ArrowUpRight, Lightbulb, TrendingUp } from 'lucide-react';
import { Link, useParams } from 'react-router-dom';
import { PageHeading } from '../components/AppShell';
import { MarketSidebar } from '../features/market/MarketSidebar';
import { PriceChart } from '../features/market/PriceChart';
import { OrderBook } from '../features/trading/OrderBook';
import { OrderForm } from '../features/trading/OrderForm';
import { AccountActivity } from '../features/trading/AccountActivity';
import type { TradingDemo } from '../features/trading/useTradingDemo';
import type { Coin } from '../features/market/market';
import { Change, CoinIcon, FavoriteButton } from '../shared/ui';
import { formatMoney, formatVolume } from '../shared/format';
import { isLiveMarket } from '../features/market/useMarketFeed';
import type { TradingSession } from '../features/trading/LiveOrderForm';
import { LiveTradePage } from './LiveTradePage';

function QuoteHeader({ coin, demo }: { coin: Coin; demo: TradingDemo }) {
  return <section className="panel quote-header">
    <div className="quote-coin"><CoinIcon coin={coin} /><div><h2>{coin.name}
      <FavoriteButton symbol={coin.symbol} selected={demo.favorites.includes(coin.symbol)}
        onToggle={demo.toggleFavorite} />
    </h2><span>{coin.symbol}/KRW <i>현물</i></span></div></div>
    <div className="quote-main"><strong>{formatMoney(coin.price)}<small>KRW</small></strong>
      <div><Change value={coin.change} /><span>24시간</span></div></div>
    <div className="quote-stat"><span>24h 고가</span><strong>{formatMoney(coin.high)}</strong></div>
    <div className="quote-stat"><span>24h 저가</span><strong>{formatMoney(coin.low)}</strong></div>
    <div className="quote-stat quote-volume"><span>24h 거래대금</span>
      <strong>{formatVolume(coin.volume)}<small> KRW</small></strong></div>
  </section>;
}

export function TradePage({ demo, onSuccess, session }: {
  demo: TradingDemo; onSuccess: (message: string) => void; session: TradingSession;
}) {
  const { symbol = 'BTC' } = useParams();
  const coin = demo.coins.find((item) => item.symbol === symbol);
  if (isLiveMarket) return <LiveTradePage session={session} demo={demo} />;
  if (!coin) return <div className="not-found"><h1>지원하지 않는 종목입니다.</h1><Link to="/markets">마켓으로 돌아가기</Link></div>;
  return <>
    <PageHeading title={`${coin.name} 거래`} subtitle={`${coin.symbol}/KRW · 현물 모의투자`}
      parent={{ to: '/markets', label: '마켓' }} />
    <div className="trading-layout">
      <MarketSidebar demo={demo} selected={coin.symbol} />
      <div className="trading-center"><QuoteHeader coin={coin} demo={demo} />
        <PriceChart key={coin.symbol} coin={coin} />
        <div className="trading-bottom"><OrderBook coin={coin} /><AccountActivity demo={demo} /></div>
      </div>
      <div className="trading-right"><OrderForm key={coin.symbol} coin={coin} demo={demo} onSuccess={onSuccess} />
        <section className="practice-card"><span className="eyebrow"><Lightbulb size={14} /> 오늘의 투자 습관</span>
          <h3>수익보다 먼저,<br />나만의 기준을 세워보세요.</h3>
          <p>매수 이유와 목표를 정해두면<br />시장의 변화에도 흔들리지 않아요.</p>
          <Link to="/portfolio">나의 투자 돌아보기 <ArrowUpRight size={15} /></Link>
          <TrendingUp className="practice-decoration" size={76} strokeWidth={1} aria-hidden="true" />
        </section>
      </div>
    </div>
  </>;
}
