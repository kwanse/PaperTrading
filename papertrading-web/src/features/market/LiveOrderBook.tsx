import type { Book, Currency, CurrentPrice, Level, Trade } from './liveProtocol';
import { formatPrice, formatQuantity } from '../../shared/format';

function BookRows({ levels, side, currency }: { levels: Level[]; side: string; currency: Currency }) {
  const total = levels.reduce((sum, row) => sum + row.quantity, 0);
  let cumulative = 0;
  const rows = levels.map((row) => ({ ...row, depth: (cumulative += row.quantity) / (total || 1) * 100 }));
  if (side === 'ask') rows.reverse();
  return <div className={`book-rows ${side}`}>{rows.map((row) => <div className="book-row" key={row.price}>
    <span className="depth-fill" style={{ width: `${row.depth}%` }} />
    <span className="book-price">{formatPrice(row.price, currency)}</span>
    <span>{formatQuantity(row.quantity)}</span><span>{formatPrice(row.price * row.quantity, currency)}</span>
  </div>)}</div>;
}

export function LiveOrderBook({ book, currentPrice, currency, symbol }: {
  book: Book | null; currentPrice: CurrentPrice | null; currency: Currency; symbol: string;
}) {
  return <section id="book" className="panel order-book live-order-book" aria-label="실시간 호가">
    <div className="panel-title"><h2>호가</h2><span className="muted">{book ? `매도 ${book.asks.length} · 매수 ${book.bids.length}` : '매도 · 매수'}</span></div>
    <div className="book-head"><span>가격 ({currency})</span><span>수량 ({symbol})</span><span>금액 ({currency})</span></div>
    {!book ? <div className="empty-state">호가 수신을 기다리고 있습니다.</div> : <>
      <div className="live-book-half offer-half"><BookRows levels={book.asks} side="ask" currency={currency} /></div>
      <div className="book-current" aria-label="호가 현재가">
        <strong>{currentPrice ? formatPrice(currentPrice.price, currency) : '—'}</strong>
        <small>현재가</small></div>
      <div className="live-book-half"><BookRows levels={book.bids} side="bid" currency={currency} /></div>
    </>}
  </section>;
}

export function RecentTrades({ trades, currency, symbol }: { trades: Trade[]; currency: Currency; symbol: string }) {
  return <section className="panel recent-trades" aria-label="최근 시장 체결">
    <div className="panel-title"><h2>최근 체결</h2><span className="muted">최근 100건 · KST</span></div>
    <div className="book-head"><span>가격 ({currency})</span><span>수량 ({symbol})</span><span>시간</span></div>
    <div className="recent-trades-scroll">
      {trades.map((trade) => <div className="book-row" key={trade.id}>
        <span className={`trade-price ${trade.side === 'BUY' ? 'buy' : 'sell'}`}>
          <span className="trade-side">{trade.side === 'BUY' ? '매수' : '매도'}</span>
          {formatPrice(trade.price, currency)}
        </span>
        <span>{formatQuantity(trade.quantity)}</span>
        <time dateTime={new Date(trade.time).toISOString()}>
          {new Date(trade.time).toLocaleTimeString('en-GB', { timeZone: 'Asia/Seoul' })}
        </time>
      </div>)}
      {trades.length === 0 && <div className="empty-state">최근 체결 수신을 기다리고 있습니다.</div>}
    </div>
  </section>;
}
