import { useEffect, useRef, useState } from 'react';
import { Link } from 'react-router-dom';
import type { Currency } from '../market/liveProtocol';
import { ApiFailure, balancePortion, decimal, decimalProduct, displayAmount, errorText, sendOrder, won } from './paperApi';
import type { Order, Portfolio, Quote, Receipt, Side, Terms } from './paperApi';

export interface TradingSession {
  loginId?: string;
  portfolio?: Portfolio;
  refresh: () => void;
}
interface Props { asset: string; market: Currency; session: TradingSession }

export function LiveOrderForm(props: Props) {
  const { asset, market, session } = props;
  const account = session.portfolio;
  const tether = account?.positions.find(p => p.balance.asset === 'USDT');
  return <div id="order" className="order-workspace" key={JSON.stringify([session.loginId, market, asset])}>
    <section className="panel trading-balances" aria-label="거래 잔액">
      <div className="order-line"><span>보유 원화</span><strong>{displayAmount(account?.cashKrw, 'KRW')} 원</strong></div>
      {market === 'USDT' && <div className="order-line"><span>보유 테더 평가액</span>
        <strong>{won(tether ? tether.valueKrw : account && '0')}</strong>
      </div>}
      {market === 'USDT' && <details className="inline-funding"><summary>원화로 테더 매수 · 테더를 원화로 매도</summary>
        <OrderFields asset="USDT" market="KRW" session={session} />
      </details>}
    </section>
    <OrderFields {...props} />
  </div>;
}

function OrderFields({ asset, market, session }: Props) {
  // Keep the original key for its original pair so an interrupted legacy order can still be confirmed.
  const original = market === (asset === 'USDT' ? 'KRW' : 'USDT');
  const storageKey = 'paper-order:' + JSON.stringify(original ? [session.loginId, asset] : [session.loginId, asset, market]);
  const [pending, setPending] = useState<Order | null>(() => {
    const saved = sessionStorage.getItem(storageKey);
    return saved ? JSON.parse(saved) : null;
  });
  const [side, setSide] = useState<Side>(pending?.side ?? 'BUY');
  const [input, setInput] = useState(pending?.amount ?? pending?.quantity ?? '');
  const [estimate, setEstimate] = useState<{ key: string; quote?: Quote; error?: string }>();
  const [message, setMessage] = useState('');
  const [busy, setBusy] = useState(false);
  const sending = useRef(false);
  const buy = side === 'BUY';
  const key = JSON.stringify([side, input, asset, market]);
  const spendAsset = buy ? market : asset;
  const inputUnit = buy ? '원' : asset;
  const feeBps = market === 'USDT' ? 10 : asset === 'USDT' ? 0 : 5;
  const account = session.portfolio;
  const holding = account && (account.positions.find(p => p.balance.asset === spendAsset)?.balance.quantity ?? '0');
  const available = buy && market === 'USDT'
    ? (holding === '0' ? '0' : decimalProduct(holding, account?.tetherBidKrw))
    : spendAsset === 'KRW' ? account?.cashKrw : holding;

  useEffect(() => {
    if (!session.loginId || pending || !/^[0-9]{1,18}(\.[0-9]{1,8})?$/.test(input) || !/[1-9]/.test(input)) return;
    const controller = new AbortController();
    let timer: number;
    async function preview() {
      const terms: Terms = { asset, market, side, ...(buy ? { amount: input, amountCurrency: 'KRW' as const } : { quantity: input }) };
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
  }, [session.loginId, key, input, buy, side, asset, market, pending]);

  const quote = estimate?.key === key ? estimate.quote : undefined;
  const fx = market === 'KRW' ? '1' : quote?.usdtKrw;
  const priceKrw = decimalProduct(quote?.price, fx);
  const feeKrw = decimalProduct(quote?.fee, quote?.feeAsset === asset ? priceKrw : fx);
  function received(fill: Quote) {
    if (buy) return decimal(fill.received) + ' ' + asset;
    return won(decimalProduct(fill.received, market === 'KRW' ? '1' : fill.usdtKrw));
  }

  async function submit() {
    if (sending.current || (!pending && !quote)) return;
    const order = pending ?? { requestId: crypto.randomUUID(), side, asset, market,
      ...(buy ? { amount: input, amountCurrency: 'KRW' as const } : { quantity: input }) };
    sending.current = true;
    setBusy(true);
    try {
      sessionStorage.setItem(storageKey, JSON.stringify(order));
      setPending(order);
      const receipt = await sendOrder<Receipt>('orders', order);
      sessionStorage.removeItem(storageKey);
      setPending(null);
      const label = !buy && market === 'USDT' ? '테더 수령액(원화 환산)' : '실수령';
      setMessage(receipt.filled && receipt.quote
        ? '체결 완료 · ' + label + ' ' + received(receipt.quote) : receipt.message);
      if (receipt.filled) setInput('');
      session.refresh();
    } catch (failure) {
      if (failure instanceof ApiFailure && [400, 401, 409].includes(failure.status)) {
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

  return <section className={'panel exchange-order ' + (buy ? 'buy' : 'sell')} aria-label={asset + ' 시장가 주문'}>
    <div className="exchange-panel-head"><h2>{asset === 'USDT' ? '테더' : asset} 주문</h2><span>{market === 'USDT' ? '테더로 결제' : '원화로 결제'}</span></div>
    <div className="side-tabs">{(['BUY', 'SELL'] as const).map(value =>
      <button key={value} aria-pressed={side === value} disabled={!!pending} onClick={() => {
        setSide(value); setInput(''); setEstimate(undefined); setMessage('');
      }}>{value === 'BUY' ? '매수' : '매도'}</button>)}</div>
    <div className="order-body">
      <div className="order-line"><span>주문유형</span><strong>시장가</strong></div>
      <div className="order-line"><span>주문가능</span><strong>{buy ? won(available) : decimal(available) + ' ' + asset}</strong></div>
      <div hidden={!!pending}><label className="amount-label">{buy ? '주문총액' : '주문수량'} ({inputUnit})
        <span><input inputMode="decimal" value={input} disabled={!!pending} placeholder="0"
          onChange={e => { setInput(e.target.value); setMessage(''); }} /><b>{inputUnit}</b></span></label>
      <div className="amount-portions">{[25, 50, 75, 100].map(percent => <button key={percent}
        disabled={!available || !!pending} onClick={() => {
          setInput(balancePortion(available!, percent, buy && market === 'KRW' ? feeBps : 0)); setMessage('');
        }}>{percent}%</button>)}</div></div>
      <dl className="paper-terms"><dt>예상 체결가</dt><dd>{won(priceKrw)}</dd>
        <dt>예상 수수료 ({feeBps / 100}%)</dt><dd>{won(feeKrw)}</dd>
        <dt>예상 차감</dt><dd>{buy ? won(decimalProduct(quote?.spent, fx)) : decimal(quote?.spent) + ' ' + asset}</dd>
        <dt>{!buy && market === 'USDT' ? '테더 수령액(원화 환산)' : '예상 실수령'}</dt>
        <dd>{quote ? received(quote) : '—'}</dd></dl>
      {estimate?.key === key && estimate.error && !pending && <p role="status">{estimate.error}</p>}
      {session.loginId ? <button className="order-submit" disabled={busy || (!quote && !pending)} onClick={submit}>
        {busy ? '처리 중…' : pending ? '주문 결과 확인' : asset + (buy ? ' 매수' : ' 매도')}</button>
        : <Link className="order-submit" to="/member">로그인하고 거래하기</Link>}
      {message && <p role="status">{message}</p>}
    </div>
  </section>;
}
