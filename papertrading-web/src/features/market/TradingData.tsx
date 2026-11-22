import { ArrowDownRight, ArrowUpRight, Clock3, Flame, Info, TrendingDown, TrendingUp } from 'lucide-react';
import type { LucideIcon } from 'lucide-react';
import { Link } from 'react-router-dom';
import type { Coin } from './market';
import { rankCoins, RANKING_LIMIT } from './rankings';
import type { RankingCategory } from './rankings';
import { Change, CoinIcon } from '../../shared/ui';
import { formatMoney } from '../../shared/format';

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

function RankingRow({ coin, rank }: { coin: Coin; rank: number }) {
  return <li>
    <Link className="ranking-row" to={`/markets/${coin.symbol}`} aria-label={`${coin.name} 상세 거래`}>
      <span className={`ranking-number ${rank <= 3 ? 'leading' : ''}`}>{rank}</span>
      <span className="ranking-identity">
        <CoinIcon coin={coin} small />
        <span><strong>{coin.symbol}</strong><small>{coin.name}</small></span>
      </span>
      <span className="ranking-price">{formatMoney(coin.price)}</span>
      <Change value={coin.change} />
    </Link>
  </li>;
}

function RankingCard({ coins, section }: { coins: readonly Coin[]; section: RankingSection }) {
  const ranked = rankCoins(coins, section.category);
  const Icon = section.icon;
  const titleId = `ranking-${section.category}-title`;

  return <section className={`panel ranking-card ${section.category}`} aria-labelledby={titleId}>
    <div className="ranking-card-heading">
      <span className="ranking-icon"><Icon size={20} aria-hidden="true" /></span>
      <div><h3 id={titleId}>{section.title}</h3><p>{section.description}</p></div>
    </div>
    <div className="ranking-columns" aria-hidden="true">
      <span>#</span><span>종목</span><span>현재가 (KRW)</span><span>24h 등락률</span>
    </div>
    {ranked.length > 0 ? <ol className="ranking-list" aria-label={section.title}>
      {ranked.map((coin, index) => <RankingRow key={coin.symbol} coin={coin} rank={index + 1} />)}
    </ol> : <div className="empty-state">{section.emptyMessage}</div>}
    <div className="ranking-card-footer">
      <span>{ranked.length}개 종목 · 최대 {RANKING_LIMIT}개</span>
      <span>종목 선택 후 거래 <ArrowUpRight size={12} aria-hidden="true" /></span>
    </div>
  </section>;
}

export function TradingData({ coins }: { coins: readonly Coin[] }) {
  const gainers = coins.filter((coin) => coin.change > 0).length;
  const losers = coins.filter((coin) => coin.change < 0).length;
  const unchanged = coins.length - gainers - losers;

  return <section className="trading-data" aria-labelledby="trading-data-title">
    <div className="trading-data-heading">
      <div><span className="eyebrow">MARKET RANKINGS</span><h2 id="trading-data-title">Trading Data</h2>
        <p>거래가 활발한 코인부터 상승·하락 종목까지, 시장의 움직임을 살펴보세요.</p></div>
      <span className="ranking-period"><Clock3 size={13} aria-hidden="true" /> 24시간 <i /> KRW 마켓</span>
    </div>
    <div className="market-breadth" aria-label="예시 시장 현황">
      <span>마켓 현황 <strong>{coins.length}<small>개 종목</small></strong></span>
      <span className="positive"><ArrowUpRight size={15} aria-hidden="true" /> 상승 <strong>{gainers}</strong></span>
      <span className="negative"><ArrowDownRight size={15} aria-hidden="true" /> 하락 <strong>{losers}</strong></span>
      <span>보합 <strong>{unchanged}</strong></span>
      <span className="ranking-data-label">예시 데이터</span>
    </div>
    <div className="ranking-grid">
      {rankingSections.map((section) => <RankingCard key={section.category} coins={coins} section={section} />)}
    </div>
    <p className="ranking-note"><Info size={14} aria-hidden="true" />
      연습용 예시 시세입니다. Hot Coins는 24시간 거래대금을 기준으로 정렬합니다.
    </p>
  </section>;
}
