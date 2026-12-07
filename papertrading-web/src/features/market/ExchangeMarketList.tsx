import { useMemo, useState } from 'react';
import { Link, useNavigate } from 'react-router-dom';
import { ArrowDownUp, Search, Star } from 'lucide-react';
import { useMarketOverview } from './useMarketFeed';
import { marketAsset } from './market';
import { matchesMarket } from '../market-search/searchMarkets';
import type { Currency, Ticker } from './liveProtocol';
import { usePaperQuery } from '../trading/paperApi';
import type { TradingDemo } from '../trading/useTradingDemo';
import { Change, FavoriteButton } from '../../shared/ui';
import { formatMarketVolume, formatPrice } from '../../shared/format';

interface WonPair { symbol: string; name: string; ticker: Ticker | null }
export const useWonMarkets = () => usePaperQuery<WonPair[]>('/api/won-markets', '', 0, 3000);
export const pairPath = (asset: string, market: Currency) =>
  '/markets/' + encodeURIComponent(asset) + '?market=' + market;
export const venue = (market: Currency) => market === 'KRW' ? '업비트' : '바이낸스';

interface Props {
  won: ReturnType<typeof useWonMarkets>;
  demo: Pick<TradingDemo, 'favorites' | 'toggleFavorite'>;
  compact?: boolean;
  selected?: string;
  initialQuery?: string;
}

export function ExchangeMarketList({ won, demo, compact = false, selected, initialQuery = '' }: Props) {
  const navigate = useNavigate();
  const { frame, connection } = useMarketOverview('KRW');
  const [query, setQuery] = useState(initialQuery);
  const [filter, setFilter] = useState<'all' | 'favorites' | 'gainers'>('all');
  const [sort, setSort] = useState<{ field: 'volume' | 'price' | 'change'; ascending: boolean }>({
    field: 'volume', ascending: false,
  });
  const rows = useMemo(() => {
    const pairs = new Map<string, { market: Currency; name?: string; ticker?: Ticker | null }>();
    for (const row of won.value ?? []) {
      pairs.set(row.symbol.slice(4), { market: 'KRW', name: row.name, ticker: row.ticker });
    }
    const prices = new Map(frame?.tickers.map(ticker => [ticker.symbol, ticker]));
    for (const symbol of frame?.symbols ?? []) {
      const asset = symbol.slice(0, -4);
      pairs.set(asset, { market: 'USDT', name: pairs.get(asset)?.name, ticker: prices.get(symbol) });
    }
    return Array.from(pairs, ([asset, { market, name, ticker }]) => {
      const coin = marketAsset(asset);
      return { coin: { ...coin, name: name ?? coin.name }, market, ticker };
    }).filter(({ coin, market, ticker }) => matchesMarket(coin, query, market)
      && (filter !== 'favorites' || demo.favorites.includes(coin.symbol))
      && (filter !== 'gainers' || (ticker?.change ?? 0) > 0))
      .sort((a, b) => {
        if (!a.ticker || !b.ticker) return Number(!!b.ticker) - Number(!!a.ticker);
        return (a.ticker[sort.field] - b.ticker[sort.field]) * (sort.ascending ? 1 : -1);
      });
  }, [frame, won.value, query, filter, sort, demo.favorites]);

  return <section className={'panel pair-list market-KRW' + (compact ? ' pair-sidebar' : '')} aria-label="종목 목록">
    <div className="pair-search"><label className="search-field"><Search size={16} aria-hidden="true" />
      <input aria-label="목록 내 코인 검색" placeholder="코인명 또는 심볼 검색" value={query}
        onChange={event => setQuery(event.target.value)} /></label>
      <button title="관심 종목" aria-label="관심 종목만 보기" aria-pressed={filter === 'favorites'}
        onClick={() => setFilter(filter === 'favorites' ? 'all' : 'favorites')}><Star size={15} /></button>
      {!compact && <button aria-pressed={filter === 'gainers'}
        onClick={() => setFilter(filter === 'gainers' ? 'all' : 'gainers')}>상승 종목</button>}
    </div>
    <div className="pair-scroll"><table><thead><tr><th scope="col">종목명</th>
      {(['price', 'change', 'volume'] as const).map(field => <th key={field} scope="col" className={'col-' + field}
        aria-sort={field === sort.field ? (sort.ascending ? 'ascending' : 'descending') : 'none'}>
        <button onClick={() => setSort({ field, ascending: sort.field === field && !sort.ascending })}>
          {{ price: '현재가(원)', change: '등락률', volume: '거래대금(24h)' }[field]}
          <ArrowDownUp size={10} /></button></th>)}</tr></thead>
      <tbody>{rows.map(({ coin, market, ticker }) => <tr key={coin.symbol} className={selected === coin.symbol ? 'current' : ''}
        onClick={event => {
          if (!(event.target as Element).closest('a, button')) navigate(pairPath(coin.symbol, market));
        }}>
        <td><div className="pair-name"><FavoriteButton symbol={coin.symbol} selected={demo.favorites.includes(coin.symbol)}
          onToggle={demo.toggleFavorite} /><Link to={pairPath(coin.symbol, market)} aria-label={coin.name + ' ' + coin.symbol + ' 거래'}>
          <strong>{coin.name}</strong><small>{coin.symbol}</small></Link></div></td>
        <td className={ticker?.change ? (ticker.change > 0 ? 'positive' : 'negative') : ''}>
          {ticker ? formatPrice(ticker.price, 'KRW') : '—'}</td>
        <td title={market === 'KRW' ? '업비트 전일대비' : '바이낸스 24시간 변동'}>{ticker ? <Change value={ticker.change} /> : '—'}</td>
        <td className="col-volume">{ticker ? formatMarketVolume(ticker.volume) : '—'} <small>원</small></td>
      </tr>)}</tbody></table></div>
    {!rows.length && <p className="pair-empty" role="status">{won.error && !frame ? won.error
      : won.value || frame?.symbols.length ? '조건에 맞는 종목이 없습니다.'
      : connection === 'error' ? '시세 연결을 확인해 주세요.' : '종목을 불러오는 중…'}</p>}
  </section>;
}
