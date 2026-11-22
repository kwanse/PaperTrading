import { ArrowDownUp, Info, ShieldCheck, Wallet } from 'lucide-react';
import { useState } from 'react';
import type { FormEvent } from 'react';
import type { Coin } from '../market/market';
import type { TradingDemo } from './useTradingDemo';
import { FEE_RATE, orderTotals, truncateQuantity } from './trading';
import type { OrderSide } from './trading';
import { formatMoney, formatQuantity } from '../../shared/format';

export function OrderForm({ coin, demo, onSuccess }: {
  coin: Coin; demo: TradingDemo; onSuccess: (message: string) => void;
}) {
  const [side, setSide] = useState<OrderSide>('buy');
  const [quantity, setQuantity] = useState('');
  const [error, setError] = useState('');
  const holding = demo.account.holdings.find((item) => item.symbol === coin.symbol);
  const available = side === 'buy' ? demo.account.cash : (holding?.quantity ?? 0);
  const parsedQuantity = Number(quantity);
  const { amount, fee } = orderTotals(Number.isFinite(parsedQuantity) ? parsedQuantity : 0, coin.price);
  const total = side === 'buy' ? amount + fee : amount - fee;

  function changeSide(next: OrderSide) {
    setSide(next);
    setQuantity('');
    setError('');
  }

  function choosePercent(percent: number) {
    const maximum = side === 'buy' ? Math.max(0, available - 1) / (coin.price * (1 + FEE_RATE)) : available;
    setQuantity(String(truncateQuantity(maximum * percent / 100)));
    setError('');
  }

  function submitOrder(event: FormEvent) {
    event.preventDefault();
    const result = demo.placeOrder({ symbol: coin.symbol, side, quantity: parsedQuantity });
    if (!result.success) {
      setError(result.message);
      return;
    }
    onSuccess(`${coin.name} ${formatQuantity(parsedQuantity)} ${coin.symbol} ${side === 'buy' ? '매수' : '매도'} 완료`);
    setQuantity('');
    setError('');
  }

  return <section className="panel order-form-panel" aria-label="모의 주문">
    <div className="panel-title"><h2>주문하기</h2><span className="subtle-pill">모의투자</span></div>
    <div className="side-toggle">
      <button className={side === 'buy' ? 'active buy' : ''} aria-pressed={side === 'buy'}
        onClick={() => changeSide('buy')}>매수</button>
      <button className={side === 'sell' ? 'active sell' : ''} aria-pressed={side === 'sell'}
        onClick={() => changeSide('sell')}>매도</button>
    </div>
    <form onSubmit={submitOrder} noValidate>
      <div className="order-type"><strong>시장가 주문</strong>
        <span title="표시된 예시 가격으로 즉시 체결됩니다."><Info size={14} /></span></div>
      <div className="available-balance"><span><Wallet size={13} /> 주문 가능</span>
        <strong>{side === 'buy' ? formatMoney(available) : formatQuantity(available)}
          <small>{side === 'buy' ? 'KRW' : coin.symbol}</small></strong></div>
      <label className="field-label">주문 가격</label>
      <div className="readonly-field"><span>시장가</span><span>{formatMoney(coin.price)} <small>KRW</small></span></div>
      <label className="field-label" htmlFor="order-quantity">주문 수량</label>
      <div className={`quantity-field ${error ? 'invalid' : ''}`}>
        <input id="order-quantity" inputMode="decimal" type="text" placeholder="0.00" value={quantity}
          autoComplete="off" aria-invalid={Boolean(error)} aria-describedby={error ? 'order-error' : 'order-minimum'}
          onChange={(event) => { setQuantity(event.target.value); setError(''); }} />
        <span>{coin.symbol}</span>
      </div>
      <div className="percentage-buttons">{[25, 50, 75, 100].map((percent) =>
        <button type="button" key={percent} onClick={() => choosePercent(percent)}>{percent}%</button>)}</div>
      <div className="order-calculation"><div><span>주문 금액</span>
        <strong>{formatMoney(amount)} <small>KRW</small></strong></div>
        <div><span>예상 수수료 <small>0.05%</small></span><span>{formatMoney(fee)} KRW</span></div></div>
      <div className="order-total"><span>{side === 'buy' ? '총 주문 금액' : '예상 수령 금액'}</span>
        <strong>{formatMoney(total)} <small>KRW</small></strong></div>
      {error && <p className="form-error" id="order-error" role="alert">{error}</p>}
      <button className={`submit-order ${side}`} type="submit">
        {coin.symbol} {side === 'buy' ? '매수' : '매도'}<ArrowDownUp size={16} />
      </button>
      <p className="order-minimum" id="order-minimum">최소 주문 금액 5,000 KRW</p>
    </form>
    <div className="practice-note"><ShieldCheck size={20} /><div><strong>실전처럼, 부담 없이.</strong>
      <p>가상 자금으로 진행되는 연습 거래입니다.<br />실제 자산에는 영향을 주지 않습니다.</p></div></div>
  </section>;
}
