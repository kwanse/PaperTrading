import { useEffect, useRef, useState } from 'react';
import { Link } from 'react-router-dom';
import type { Currency } from '../market/liveProtocol';
import { ApiFailure, balancePortion, decimal, errorText, sendOrder, usdt } from './paperApi';
import type { Order, Portfolio, Quote, Receipt, Side, Terms } from './paperApi';

import { orderMessage } from './useOrderStream';

export interface TradingSession {
  loginId?: string;
  orders?: readonly Receipt[];
  disconnected?: boolean;
  portfolio?: Portfolio;
}
interface Props { asset: string; market: Currency; session: TradingSession }

export function LiveOrderForm(props: Props) {
  const { asset, market, session } = props;
  return <div id="order" className="order-workspace" key={JSON.stringify([session.loginId, market, asset])}>
    <OrderFields {...props} />
  </div>;
}

function OrderFields({ asset, market, session }: Props) {
  const storageKey = 'paper-usdt-order:' + JSON.stringify([session.loginId, asset]);
  const [pending, setPending] = useState<Order | null>(() => {
    const saved = sessionStorage.getItem(storageKey);
    return saved ? JSON.parse(saved) : null;
  });
  const [side, setSide] = useState<Side>(pending?.side ?? 'BUY');
  const [limitOrder, setLimitOrder] = useState(pending ? !!pending.limitPriceUsdt : true);
  const [limitPrice, setLimitPrice] = useState(pending?.limitPriceUsdt ?? '');
  const [input, setInput] = useState(pending?.amount ?? pending?.quantity ?? '');
  const [estimate, setEstimate] = useState<{ key: string; quote?: Quote; error?: string }>();
  const [message, setMessage] = useState('');
  const [openOrderId, setOpenOrderId] = useState<string>();
  const result = session.orders?.find(order => order.requestId === openOrderId);
  const [busy, setBusy] = useState(false);
  const sending = useRef(false);
  const buy = side === 'BUY';
  const validDecimal = (value: string) => /^[0-9]{1,18}(\.[0-9]{1,8})?$/.test(value) && /[1-9]/.test(value);

  const key = JSON.stringify([side, input, asset, market]);
  const spendAsset = buy ? market : asset;
  const inputUnit = buy ? 'USDT' : asset;
  const feeBps = 10;
  const available = session.portfolio?.available[spendAsset] ?? (session.portfolio ? '0' : undefined);

  useEffect(() => {
    if (limitOrder || !session.loginId || pending || !/^[0-9]{1,18}(\.[0-9]{1,8})?$/.test(input) || !/[1-9]/.test(input)) return;
    const controller = new AbortController();
    let timer: number;
    async function preview() {
      const terms: Terms = { asset, market, side, ...(buy ? { amount: input } : { quantity: input }) };
      try {
        const quote = await sendOrder<Quote>('preview', terms, controller.signal);
        if (!controller.signal.aborted) setEstimate({ key, quote });
      } catch (failure) {
        if (!controller.signal.aborted) setEstimate({ key, error: errorText(failure) });
      } finally {
        if (!controller.signal.aborted) timer = window.setTimeout(preview, 3000);
      }
    }
    timer = window.setTimeout(preview, 250);
    return () => { controller.abort(); window.clearTimeout(timer); };
  }, [session.loginId, key, input, buy, side, asset, market, pending, limitOrder]);

  const quote = estimate?.key === key ? estimate.quote : undefined;
  const canSubmit = validDecimal(input) && (limitOrder ? validDecimal(limitPrice) : !!quote);
  async function submit() {
    if (sending.current || (!pending && !canSubmit)) return;
    const order = pending ?? { requestId: crypto.randomUUID(), side, asset, market,
      ...(limitOrder ? { limitPriceUsdt: limitPrice } : {}),
      ...(buy ? { amount: input } : { quantity: input }) };
    sending.current = true;
    setOpenOrderId(order.requestId);
    setMessage('');
    setBusy(true);
    try {
      sessionStorage.setItem(storageKey, JSON.stringify(order));
      setPending(order);
      await sendOrder<{ requestId: string }>('orders', order);
      sessionStorage.removeItem(storageKey);
      setPending(null);
      setMessage('주문 접수');
      setInput('');
    } catch (failure) {
      if (failure instanceof ApiFailure && [400, 401, 409, 422, 503].includes(failure.status)) {
        sessionStorage.removeItem(storageKey);
        setPending(null);
        setMessage(errorText(failure));
      } else {
        setMessage('같은 주문 번호로 체결 결과를 다시 확인할 수 있습니다.');
      }
    } finally {
      sending.current = false;
      setBusy(false);
    }
  }

  const resultMessage = result ? orderMessage(result) : message;

  return <section className={'panel exchange-order ' + (buy ? 'buy' : 'sell')} aria-label={asset + ' 주문'}>
    <div className="exchange-panel-head"><h2>{asset === 'USDT' ? '테더' : asset} 주문</h2><span>USDT 결제</span></div>
    <div className="side-tabs">{(['BUY', 'SELL'] as const).map(value =>
      <button key={value} aria-pressed={side === value} disabled={!!pending} onClick={() => {
        setSide(value); setInput(''); setEstimate(undefined); setMessage('');
      }}>{value === 'BUY' ? '매수' : '매도'}</button>)}</div>
    <div className="order-body">
      <div className="order-line"><label htmlFor={'type-' + market + '-' + asset}>주문유형</label>
        <select id={'type-' + market + '-' + asset} value={limitOrder ? 'limit' : 'market'} disabled={!!pending}
          onChange={e => { setLimitOrder(e.target.value === 'limit'); setMessage(''); }}>
          <option value="limit">지정가</option><option value="market">시장가</option>
        </select></div>
      {limitOrder && <label className="amount-label">지정가 (USDT)
        <span><input inputMode="decimal" value={limitPrice} disabled={!!pending} placeholder="0"
          onChange={e => { setLimitPrice(e.target.value); setMessage(''); }} /><b>USDT</b></span>
      </label>}
      <div className="order-line"><span>주문가능</span><strong>{buy ? usdt(available) : decimal(available) + ' ' + asset}</strong></div>
      <div hidden={!!pending}><label className="amount-label">{buy ? '주문총액' : '주문수량'} ({inputUnit})
        <span><input inputMode="decimal" value={input} disabled={!!pending} placeholder="0"
          onChange={e => { setInput(e.target.value); setMessage(''); }} /><b>{inputUnit}</b></span></label>
      <div className="amount-portions">{[25, 50, 75, 100].map(percent => <button key={percent}
        disabled={!available || !!pending} onClick={() => {
          setInput(balancePortion(available!, percent, 0)); setMessage('');
        }}>{percent}%</button>)}</div></div>
      <dl className="paper-terms" hidden={limitOrder}><dt>예상 체결가</dt><dd>{usdt(quote?.price)}</dd>
        <dt>예상 수수료 ({feeBps / 100}%)</dt><dd>{quote ? decimal(quote.fee) + ' ' + quote.feeAsset : '—'}</dd>
        <dt>예상 차감</dt><dd>{buy ? usdt(quote?.spent) : decimal(quote?.spent) + ' ' + asset}</dd>
        <dt>예상 실수령</dt>
        <dd>{quote ? decimal(quote.received) + ' ' + (buy ? asset : 'USDT') : '—'}</dd></dl>
      {estimate?.key === key && estimate.error && !pending && !limitOrder && <p role="status">{estimate.error}</p>}
      {session.loginId ? <button className="order-submit" disabled={busy || (!canSubmit && !pending)} onClick={submit}>
        {busy ? '처리 중…' : pending ? '주문 결과 확인' : asset + (buy ? ' 매수' : ' 매도')}</button>
        : <Link className="order-submit" to="/member">로그인하고 거래하기</Link>}
      {resultMessage && <p role="status">{resultMessage} <Link to="/portfolio?tab=history#history">주문 내역</Link></p>}
    </div>
  </section>;
}
