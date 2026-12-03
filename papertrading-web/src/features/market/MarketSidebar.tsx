import { useState } from 'react';
import { Link } from 'react-router-dom';
import { ArrowUpRight } from 'lucide-react';
import type { TradingDemo } from '../trading/useTradingDemo';
import { searchMarkets } from '../market-search/searchMarkets';
import { Change, CoinIcon, FavoriteButton, SearchField } from '../../shared/ui';
import { formatMoney } from '../../shared/format';

export function MarketSidebar({ demo, selected }: { demo: TradingDemo; selected: string }) {
  const [query, setQuery] = useState('');
  const [favoritesOnly, setFavoritesOnly] = useState(false);
  const coins = searchMarkets(demo.coins, query, 'KRW')
    .filter(coin => !favoritesOnly || demo.favorites.includes(coin.symbol));

  return <aside className="panel market-sidebar" aria-label="종목 목록">
    <div className="sidebar-title"><h2>마켓</h2><Link to="/markets">전체 보기 <ArrowUpRight size={13} /></Link></div>
    <SearchField value={query} onChange={setQuery} />
    <div className="line-tabs" aria-label="종목 필터">
      <button className={!favoritesOnly ? 'active' : ''} aria-pressed={!favoritesOnly}
        onClick={() => setFavoritesOnly(false)}>원화 <span>KRW</span></button>
      <button className={favoritesOnly ? 'active' : ''} aria-pressed={favoritesOnly}
        onClick={() => setFavoritesOnly(true)}>관심 <span>{demo.favorites.length}</span></button>
    </div>
    <div className="market-list-head"><span>종목명</span><span>현재가 / 전일 대비</span></div>
    <div className="market-list">
      {coins.map((coin) => <div key={coin.symbol} className={`market-row ${selected === coin.symbol ? 'active' : ''}`}>
        <FavoriteButton symbol={coin.symbol} selected={demo.favorites.includes(coin.symbol)}
          onToggle={demo.toggleFavorite} />
        <Link to={`/markets/${coin.symbol}`} aria-label={`${coin.name} 거래`}>
          <div className="market-row-identity"><CoinIcon coin={coin} small />
            <div><strong>{coin.name}</strong><small>{coin.symbol}/KRW</small></div></div>
          <div className="market-row-price">
            <strong>{formatMoney(coin.price)}</strong><Change value={coin.change} />
          </div>
        </Link>
      </div>)}
      {coins.length === 0 && <div className="empty-state">
        {favoritesOnly ? '관심 종목을 추가해보세요.' : '검색 결과가 없습니다.'}
      </div>}
    </div>
    <div className="sidebar-bottom"><span>시장의 흐름을 읽는 첫걸음</span><strong>작은 연습이, 큰 경험으로.</strong>
      <div className="mini-bars" aria-hidden="true">
        {[20, 32, 25, 45, 38, 60, 52, 76, 64, 88, 80, 100].map((height, index) =>
        <i key={index} style={{ height: `${height}%` }} />)}</div>
      <span className="sidebar-bottom-label">PRACTICE MAKES PROGRESS <ArrowUpRight size={13} /></span>
    </div>
  </aside>;
}
