import { ArrowDownUp, ArrowUpRight, Flame, Star, TrendingUp } from 'lucide-react';
import { useState } from 'react';
import { Link, useSearchParams } from 'react-router-dom';
import type { MarketAsset } from './market';
import { searchMarkets } from '../market-search/searchMarkets';
import type { TradingDemo } from '../trading/useTradingDemo';
import { Change, CoinIdentity, CoinIcon, FavoriteButton, Sparkline } from '../../shared/ui';
import { formatPrice, formatMarketVolume } from '../../shared/format';
import type { Currency } from './liveProtocol';

type Filter = 'all' | 'favorites' | 'gainers';
type SortKey = 'volume' | 'price' | 'change';

export function MarketOverview({ demo, assets = demo.coins, currency = 'KRW', live = false }: {
  demo: TradingDemo; assets?: MarketAsset[]; currency?: Currency; live?: boolean;
}) {
  const [params] = useSearchParams();
  const query = params.get('q') ?? '';
  const [filter, setFilter] = useState<Filter>('all');
  const [sort, setSort] = useState<{ key: SortKey; ascending: boolean }>({ key: 'volume', ascending: false });
  const topGainer = [...demo.coins].sort((first, second) => second.change - first.change)[0];
  const byVolume = live ? [...demo.coins].sort((a, b) => b.volume - a.volume) : demo.coins;
  const featured = [byVolume[0], byVolume[1], topGainer].filter((coin) => coin !== undefined);
  const quotes = new Map(demo.coins.map((coin) => [coin.symbol, coin]));
  const matches = searchMarkets(assets, query, live ? 'USDT' : 'KRW');
  const filtered = matches.filter((coin) => {
    if (filter === 'favorites') return demo.favorites.includes(coin.symbol);
    if (filter === 'gainers') return (quotes.get(coin.symbol)?.change ?? 0) > 0;
    return true;
  }).sort((first, second) => {
    const firstValue = quotes.get(first.symbol)?.[sort.key];
    const secondValue = quotes.get(second.symbol)?.[sort.key];
    if (firstValue === undefined) return secondValue === undefined ? 0 : 1;
    if (secondValue === undefined) return -1;
    return (firstValue - secondValue) * (sort.ascending ? 1 : -1);
  });

  function changeSort(key: SortKey) {
    setSort((current) => ({ key, ascending: current.key === key ? !current.ascending : false }));
  }

  return <>
    <div className="market-highlights">{featured.map((coin, index) => <Link className="panel highlight-card"
      key={`${coin.symbol}-${index}`} to={`/markets/${coin.symbol}`}>
      <div className="highlight-label">{index === 2 ? <Flame size={15} /> : <TrendingUp size={15} />}
        {['가장 많이 거래되는', '주목받는 메이저', '오늘의 상승 종목'][index]}<ArrowUpRight size={16} /></div>
      <div className="highlight-content"><div><div className="highlight-coin"><CoinIcon coin={coin} small />
        <strong>{coin.name}</strong><span>{coin.symbol}</span></div>
        <div className="highlight-price">{formatPrice(coin.price, currency)}<small>{currency}</small></div>
        <Change value={coin.change} /></div>{live ? <span className="quote-source">BINANCE<br />SPOT</span>
          : <Sparkline positive={coin.change >= 0} seed={index * 4} />}</div>
    </Link>)}</div>
    <section className="panel market-table-panel">
      <div className="market-table-toolbar"><div className="line-tabs">
        <button className={filter === 'all' ? 'active' : ''} aria-pressed={filter === 'all'}
          onClick={() => setFilter('all')}>전체 마켓 <span>{assets.length}</span></button>
        <button className={filter === 'favorites' ? 'active' : ''} aria-pressed={filter === 'favorites'}
          onClick={() => setFilter('favorites')}><Star size={14} /> 관심 종목</button>
        <button className={filter === 'gainers' ? 'active' : ''} aria-pressed={filter === 'gainers'}
          onClick={() => setFilter('gainers')}>상승 종목</button>
      </div>
        {query && <Link className="market-query-reset" to="/markets" aria-label={`${query} 검색 해제`}>
          <span>{query}</span> 검색 해제
        </Link>}
      </div>
      <div className="table-scroll"><table className="data-table market-table"><thead><tr>
        <th><span className="sr-only">관심 종목</span></th><th>종목명</th>
        {(['price', 'change', 'volume'] as const).map((key) => <th key={key}
          aria-sort={sort.key === key ? (sort.ascending ? 'ascending' : 'descending') : 'none'}>
          <button onClick={() => changeSort(key)}>{({ price: '현재가', change: '전일 대비', volume: '24h 거래대금' })[key]}
            <ArrowDownUp size={12} /></button></th>)}
        <th>{live ? '거래쌍' : '예시 추이'}</th><th><span className="sr-only">거래 이동</span></th>
      </tr></thead><tbody>{filtered.map((coin, index) => {
        const quote = quotes.get(coin.symbol);
        return <tr key={coin.symbol}>
          <td><FavoriteButton symbol={coin.symbol} selected={demo.favorites.includes(coin.symbol)}
            onToggle={demo.toggleFavorite} /></td>
          <td><Link to={`/markets/${coin.symbol}`}><CoinIdentity coin={coin} quote={live ? 'USDT' : 'KRW'} /></Link></td>
          <td><strong>{quote ? formatPrice(quote.price, currency) : '—'}</strong><small className="unit">{currency}</small></td>
          <td>{quote ? <Change value={quote.change} /> : '—'}</td>
          <td>{quote ? formatMarketVolume(quote.volume) : '—'}<small className="unit">{currency}</small></td>
          <td>{live ? `${coin.symbol}/USDT` : <Sparkline positive={(quote?.change ?? 0) >= 0} seed={index} />}</td>
          <td><Link className="trade-link" to={`/markets/${coin.symbol}`}>거래 <ArrowUpRight size={13} /></Link></td>
        </tr>;
      })}</tbody></table></div>
      {filtered.length === 0 && <div className="empty-state">조건에 맞는 종목이 없습니다. 검색어나 필터를 바꿔보세요.</div>}
      <div className="table-footer"><span>총 {filtered.length}개 종목</span>
        <span>{live ? '바이낸스 현물 · 등락률은 USDT 기준' : '모든 가격과 추이는 연습용 예시입니다.'}</span></div>
    </section>
  </>;
}
