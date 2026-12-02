import { ArrowDownRight, ArrowUpRight, Clock3, Flame, Info, TrendingDown, TrendingUp } from 'lucide-react';
import type { LucideIcon } from 'lucide-react';
import { Link } from 'react-router-dom';
import type { Coin } from './market';
import { rankCoins, RANKING_LIMIT } from './rankings';
import type { RankingCategory } from './rankings';
import { Change, CoinIcon } from '../../shared/ui';
import { formatPrice } from '../../shared/format';
import type { Currency } from './liveProtocol';

interface RankingSection {
  category: RankingCategory;
  title: string;
  description: string;
  emptyMessage: string;
  icon: LucideIcon;
}

const rankingSections: RankingSection[] = [
  {
    category: 'hot',
    title: 'Hot Coins',
    description: '24시간 거래대금이 높은 코인',
    emptyMessage: '표시할 종목이 없습니다.',
    icon: Flame,
  },
  {
    category: 'gainers',
    title: 'Top Gainers',
    description: '24시간 상승률이 높은 코인',
    emptyMessage: '상승한 종목이 없습니다.',
    icon: TrendingUp,
  },
  {
    category: 'losers',
    title: 'Top Losers',
    description: '24시간 하락률이 큰 코인',
    emptyMessage: '하락한 종목이 없습니다.',
    icon: TrendingDown,
  },
];

function RankingRow({ coin, rank, currency }: { coin: Coin; rank: number; currency: Currency }) {
  return <li>
    <Link className="ranking-row" to={`/markets/${coin.symbol}`} aria-label={`${coin.name} 상세 거래`}>
      <span className={`ranking-number ${rank <= 3 ? 'leading' : ''}`}>{rank}</span>
      <span className="ranking-identity">
        <CoinIcon coin={coin} small />
        <span><strong>{coin.symbol}</strong><small>{coin.name}</small></span>
      </span>
      <span className="ranking-price">{formatPrice(coin.price, currency)}</span>
      <Change value={coin.change} />
    </Link>
  </li>;
}

function RankingCard({ coins, section, currency }: {
  coins: readonly Coin[]; section: RankingSection; currency: Currency;
}) {
  const ranked = rankCoins(coins, section.category);
  const Icon = section.icon;
  const titleId = `ranking-${section.category}-title`;

  return <section className={`panel ranking-card ${section.category}`} aria-labelledby={titleId}>
    <div className="ranking-card-heading">
      <span className="ranking-icon"><Icon size={20} aria-hidden="true" /></span>
      <div><h3 id={titleId}>{section.title}</h3><p>{section.description}</p></div>
    </div>
    <div className="ranking-columns" aria-hidden="true">
      <span>#</span><span>종목</span><span>현재가 ({currency})</span><span>24h 등락률</span>
    </div>
    {ranked.length > 0 ? <ol className="ranking-list" aria-label={section.title}>
      {ranked.map((coin, index) => <RankingRow key={coin.symbol} coin={coin} rank={index + 1} currency={currency} />)}
    </ol> : <div className="empty-state">{section.emptyMessage}</div>}
    <div className="ranking-card-footer">
      <span>{ranked.length}개 종목 · 최대 {RANKING_LIMIT}개</span>
      <span>종목 선택 후 거래 <ArrowUpRight size={12} aria-hidden="true" /></span>
    </div>
  </section>;
}

export function TradingData({ coins, marketCount = coins.length, currency = 'KRW', live = false }: {
  coins: readonly Coin[]; marketCount?: number; currency?: Currency; live?: boolean;
}) {
  const gainers = coins.filter((coin) => coin.change > 0).length;
  const losers = coins.filter((coin) => coin.change < 0).length;
  const unchanged = coins.length - gainers - losers;

  return <section className="trading-data" aria-labelledby="trading-data-title">
    <div className="trading-data-heading">
      <div><span className="eyebrow">MARKET RANKINGS</span><h2 id="trading-data-title">Trading Data</h2>
        <p>거래가 활발한 코인부터 상승·하락 종목까지, 시장의 움직임을 살펴보세요.</p></div>
      <span className="ranking-period"><Clock3 size={13} aria-hidden="true" /> 24시간 <i /> {currency} 표시</span>
    </div>
    <div className="market-breadth" aria-label="시장 현황">
      <span>마켓 현황 <strong>{marketCount}<small>개 종목</small></strong></span>
      <span className="positive"><ArrowUpRight size={15} aria-hidden="true" /> 상승 <strong>{gainers}</strong></span>
      <span className="negative"><ArrowDownRight size={15} aria-hidden="true" /> 하락 <strong>{losers}</strong></span>
      <span>보합 <strong>{unchanged}</strong></span>
      {marketCount > coins.length && <span>시세 대기 <strong>{marketCount - coins.length}</strong></span>}
      <span className="ranking-data-label">{live ? '바이낸스 현물' : '예시 데이터'}</span>
    </div>
    <div className="ranking-grid">
      {rankingSections.map((section) => <RankingCard key={section.category} coins={coins}
        section={section} currency={currency} />)}
    </div>
    <p className="ranking-note"><Info size={14} aria-hidden="true" />
      {live ? '수집 중인 종목 기준입니다. 등락률은 USDT 기준이며 원화 가격은 현재 테더 가격으로 환산합니다.'
        : '연습용 예시 시세입니다.'} Hot Coins는 24시간 거래대금 순입니다.
    </p>
  </section>;
}
