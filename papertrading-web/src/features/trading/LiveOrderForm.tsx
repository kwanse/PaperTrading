import { useEffect, useRef, useState } from 'react';
import { Link } from 'react-router-dom';
import { ApiFailure, decimal, errorText, sendOrder } from './paperApi';
import type { Order, Portfolio, Quote, Receipt, Side } from './paperApi';

export interface TradingSession {
  loginId?: string;
  portfolio?: Portfolio;
  refresh: () => void;
}

export function LiveOrderForm({ asset, session }: { asset: string; session: TradingSession }) {
  if (!session.loginId) return <section className="panel paper-panel"><h2>모의 주문</h2>
    <Link to="/member">로그인하고 거래하기 →</Link></section>;
  return <OrderFields key={session.loginId + ':' + asset} asset={asset} session={session} />;
}

function OrderFields({ asset, session }: { asset: string; session: TradingSession }) {
  const storageKey = 'paper-order:' + JSON.stringify([session.loginId, asset]);
  const [pending, setPending] = useState<Order | null>(() => {
    const saved = sessionStorage.getItem(storageKey);
    return saved ? JSON.parse(saved) : null;
  });
  const [side, setSide] = useState<Side>(pending?.side ?? 'BUY');
  const [quantity, setQuantity] = useState(pending?.quantity ?? '');
  const [estimate, setEstimate] = useState<{ key: string; quote?: Quote; error?: string }>();
  const [message, setMessage] = useState('');
  const [busy, setBusy] = useState(false);
  const sending = useRef(false);
  const key = JSON.stringify([asset, side, quantity]);
  const conversion = asset === 'USDT';
  const quoteAsset = conversion ? 'KRW' : 'USDT';
  const buy = side === 'BUY';
  const inputAsset = buy ? quoteAsset : asset;
  const available = inputAsset === 'KRW' ? session.portfolio?.cashKrw
    : session.portfolio && (session.portfolio.positions.find(p => p.balance.asset === inputAsset)?.balance.quantity ?? '0');
  useEffect(() => {
    if (!/^[0-9]{1,18}(\.[0-9]{1,8})?$/.test(quantity) || !/[1-9]/.test(quantity) || pending) return;
    const controller = new AbortController();
    let timer: number;
    async function preview() {
      try {
        const quote = await sendOrder<Quote>('preview', { side, asset, quantity }, controller.signal);
        if (!controller.signal.aborted) setEstimate({ key, quote });
      } catch (failure) {
        if (!controller.signal.aborted) setEstimate({ key, error: errorText(failure) });
      } finally {
        if (!controller.signal.aborted) timer = window.setTimeout(preview, 3000);
      }
    }
    timer = window.setTimeout(preview, 250);
    return () => { controller.abort(); window.clearTimeout(timer); };
  }, [key, quantity, side, asset, pending]);

  const quote = estimate?.key === key ? estimate.quote : undefined;
  async function submit() {
    if (sending.current || (!pending && !quote)) return;
    const order = pending ?? { requestId: crypto.randomUUID(), side, asset, quantity };
    sending.current = true;
    setBusy(true);
    try {
      sessionStorage.setItem(storageKey, JSON.stringify(order));
      setPending(order);
      const receipt = await sendOrder<Receipt>('orders', order);
      sessionStorage.removeItem(storageKey);
      setPending(null);
      setMessage(receipt.filled && receipt.quote ? '체결 완료 · 실수령 ' + decimal(receipt.quote.received)
        + ' ' + (buy ? asset : quoteAsset) : receipt.message);
      if (receipt.filled) setQuantity('');
      session.refresh();
    } catch (failure) {
      if (failure instanceof ApiFailure && [400, 401, 409].includes(failure.status)) {
        sessionStorage.removeItem(storageKey);
        setPending(null);
        setMessage(errorText(failure));
      } else {
        setMessage('주문 결과를 확인해 주세요. 같은 주문 번호로 다시 확인합니다.');
      }
    } finally {
      sending.current = false;
      setBusy(false);
    }
  }
  const action = conversion ? (buy ? '테더 사기' : '원화로 바꾸기') : asset + (buy ? ' 매수' : ' 매도');
  return <section className="panel paper-panel">
    <h2>{conversion ? '원화 ↔ 테더' : '시장가 주문'}</h2>
    <div className="line-tabs">{(['BUY', 'SELL'] as const).map(value =>
      <button key={value} aria-pressed={side === value} disabled={!!pending} onClick={() => {
        setSide(value); setEstimate(undefined); setMessage('');
      }}>{value === 'BUY' ? '매수' : '매도'}</button>)}</div>
    <p>주문 가능 <strong>{decimal(available)} {inputAsset}</strong></p>
    <label className="paper-field">주문 수량 ({asset})
      <input inputMode="decimal" value={quantity} disabled={!!pending} placeholder="0.00"
        onChange={e => { setQuantity(e.target.value); setEstimate(undefined); setMessage(''); }} /></label>
    <dl className="paper-terms">
      <dt>예상 체결 금액</dt><dd>{decimal(quote?.amount)} {quoteAsset}</dd>
      <dt>예상 수수료 ({conversion ? '0' : '0.10'}%)</dt><dd>{decimal(quote?.fee)} {quote?.feeAsset}</dd>
      <dt>예상 실수령</dt><dd>{decimal(quote?.received)} {buy ? asset : quoteAsset}</dd>
    </dl>
    {estimate?.key === key && estimate.error && !pending && <p role="status">{estimate.error}</p>}
    <button className="primary-button" disabled={busy || (!quote && !pending)} onClick={submit}>
      {busy ? '처리 중…' : pending ? '주문 결과 확인' : action}</button>
    {message && <p role="status">{message}</p>}
  </section>;
}
