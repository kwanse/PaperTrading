import { ArrowUp } from 'lucide-react';
import type { Coin } from '../market/market';
import { formatMoney } from '../../shared/format';

function BookRows({ coin, side }: { coin: Coin; side: 'ask' | 'bid' }) {
  const rows = Array.from({ length: 7 }, (_, index) => {
    const distance = side === 'ask' ? 7 - index : index + 1;
    const price = Math.round(coin.price * (1 + distance * 0.00012 * (side === 'ask' ? 1 : -1)));
    const quantity = (0.04 + ((index * 13 + 7) % 23) / 19) * (134600000 / coin.price);
    return { price, quantity, depth: 18 + ((index * 27 + (side === 'ask' ? 10 : 25)) % 75) };
  });
  return <div className={`book-rows ${side}`}>{rows.map((row, index) =>
    <div className="book-row" key={index}>
      <span className="depth-fill" style={{ width: `${row.depth}%` }} />
      <span className="book-price">{formatMoney(row.price)}</span>
      <span>{row.quantity.toFixed(4)}</span><span>{formatMoney(row.price * row.quantity / 1000)}</span>
    </div>)}
  </div>;
}

export function OrderBook({ coin }: { coin: Coin }) {
  return <section className="panel order-book" aria-label="예시 호가">
    <div className="panel-title"><h2>호가</h2><span className="muted">예시</span></div>
    <div className="book-head"><span>가격 (KRW)</span><span>수량 ({coin.symbol})</span><span>금액 (천원)</span></div>
    <BookRows coin={coin} side="ask" />
    <div className="book-current"><strong className={coin.change >= 0 ? 'positive' : 'negative'}>
      {formatMoney(coin.price)} <ArrowUp size={16} className={coin.change < 0 ? 'rotate-down' : ''} /></strong>
      <small>최근 가격</small></div>
    <BookRows coin={coin} side="bid" />
    <div className="book-ratio"><span>매수 62.4%</span><span>매도 37.6%</span></div>
    <div className="ratio-bar"><i /><i /></div>
  </section>;
}
