import { useState } from 'react';
import { Link, useParams } from 'react-router-dom';
import { ChevronRight, Trophy } from 'lucide-react';
import { PriceChart } from '../features/market/PriceChart';
import { LiveOrderBook, RecentTrades } from '../features/market/LiveOrderBook';
import { ExchangeMarketList } from '../features/market/ExchangeMarketList';
import { useMarketFeed } from '../features/market/useMarketFeed';
import { currentMarketPrice, matchesSelection } from '../features/market/liveProtocol';
import { marketAsset } from '../features/market/market';
import type { ChartInterval, MarketAsset } from '../features/market/market';
import type { MarketSelection } from '../features/market/liveProtocol';
import type { TradingDemo } from '../features/trading/useTradingDemo';
import { formatMarketVolume, formatPrice } from '../shared/format';
import { Change, CoinIcon } from '../shared/ui';
import { LiveOrderForm, type TradingSession } from '../features/trading/LiveOrderForm';

export function LiveTradePage({ session, demo }: { session: TradingSession; demo: TradingDemo }) {
  const { symbol = 'BTC' } = useParams();
  return <Terminal key={symbol} coin={marketAsset(symbol)} session={session} demo={demo} />;
}

function Terminal({ coin, session, demo }: {
  coin: MarketAsset; session: TradingSession; demo: TradingDemo;
}) {
  const [interval, setInterval] = useState<ChartInterval>('1H');
  const selection: MarketSelection = { symbol: coin.symbol + 'USDT', currency: 'USDT', interval };
  const feed = useMarketFeed(selection);
  const frame = feed.frame && matchesSelection(feed.frame, selection) ? feed.frame : null;
  const bars = feed.history?.candles ?? frame?.candles ?? [];
  const ticker = frame?.ticker;
  const price = currentMarketPrice(frame);
  const before = feed.history ? feed.history.before : bars[0]?.time;
  const online = feed.connection === 'connected' && frame?.status.binance;
  const rankingQuery = new URLSearchParams({ scope: coin.symbol });
  return <div className="terminal market-KRW">
    <div className="terminal-path"><nav><Link to="/markets">거래소</Link><ChevronRight size={13} />
      <span>바이낸스 현물</span></nav>
      <div className="terminal-path-actions">
        <span className={'exchange-status ' + (online ? 'online' : '')}>{online ? '실시간 시세' : '시세 연결 대기'}</span>
        <Link className="exchange-action" to={'/rankings?' + rankingQuery}>
          <Trophy size={15} aria-hidden="true" />{coin.symbol} 랭킹
        </Link>
      </div>
    </div>
    <nav className="mobile-exchange-nav" aria-label="거래 화면 이동">
      <a href="#chart">차트</a><a href="#order">주문</a><a href="#book">호가</a><a href="#pairs">종목</a>
    </nav>
    <div className="terminal-grid"><div className="terminal-main">
      <section className="panel pair-summary">
        <div className="pair-title"><CoinIcon coin={coin} /><div><h1>{coin.name}</h1>
          <span>{coin.symbol}</span></div></div>
        <div className="pair-quote"><strong className={ticker?.change ? (ticker.change > 0 ? 'positive' : 'negative') : ''}>
          {price ? formatPrice(price.price, 'USDT') : '—'} <small>USDT</small></strong>
          <div>24h 변동 {ticker && <Change value={ticker.change} />}</div></div>
        <dl className="day-stats"><dt>24h 고가</dt><dd>{ticker ? formatPrice(ticker.high, 'USDT') : '—'}</dd>
          <dt>24h 저가</dt><dd>{ticker ? formatPrice(ticker.low, 'USDT') : '—'}</dd>
          <dt>거래대금(24h)</dt><dd>{ticker ? formatMarketVolume(ticker.volume) : '—'} USDT</dd></dl>
      </section>
      {feed.connection === 'error' && <p role="alert">이 거래쌍의 시세를 구독할 수 없습니다. 종목 목록에서 마켓을 선택하세요.</p>}
      <div className="terminal-chart" id="chart"><PriceChart key={interval + '-' + (feed.history?.candles.at(-1)?.time ?? 'live')}
        coin={coin} candles={bars} source="바이낸스" interval={interval} onIntervalChange={setInterval} currency="USDT"
        onLoadEarlier={before && before !== feed.exhaustedBefore && !feed.loading ? () => feed.loadOlder(before) : undefined}
        currentPrice={feed.history ? undefined : price?.price ?? null} />
        {(feed.loading || feed.history) && <div className="history-toolbar">
          <span>{feed.loading ? '이전 캔들 조회 중…' : '이전 캔들'}</span><button onClick={feed.returnToLive}>최신으로</button></div>}
        {feed.historyError && <p className="market-footnote" role="alert">{feed.historyError}</p>}</div>
      <div className="terminal-trading"><LiveOrderBook book={frame?.book ?? null} currentPrice={price}
        symbol={coin.symbol} currency="USDT" /><LiveOrderForm asset={coin.symbol} market="USDT" session={session} /></div>
      <RecentTrades trades={frame?.trades ?? []} symbol={coin.symbol} currency="USDT" />
    </div><aside className="terminal-aside" id="pairs">
      <ExchangeMarketList demo={demo} compact selected={coin.symbol} />
    </aside></div>
  </div>;
}
