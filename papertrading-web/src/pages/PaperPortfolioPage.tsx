import { useState } from 'react';
import { Link } from 'react-router-dom';
import { PageHeading } from '../components/AppShell';
import { pairPath } from '../features/market/ExchangeMarketList';
import type { TradingSession } from '../features/trading/LiveOrderForm';
import { decimal, decimalProduct, errorText, readApi, won, type Receipt } from '../features/trading/paperApi';

function orderValue(order: Receipt, value: string, currency?: string) {
  const rate = order.budgetRateKrw ?? order.quote?.usdtKrw;
  if (currency === 'USDT' && rate) return won(decimalProduct(value, rate));
  return currency === 'USDT' ? decimal(value) + ' USDT' : won(value);
}

function remainder(order: Receipt) {
  if (order.canceledQuantity) return '취소 ' + decimal(order.canceledQuantity) + ' ' + order.asset;
  if (order.canceledAmount) return '취소 ' + orderValue(order, order.canceledAmount, order.market);
  if (order.remainingQuantity) return decimal(order.remainingQuantity) + ' ' + order.asset;
  if (order.remainingAmount) return orderValue(order, order.remainingAmount, order.market);
  return '—';
}

export function PaperPortfolioPage({ session, error }: {
  session: TradingSession; error?: string;
}) {
  const account = session.portfolio;
  const history = session.orders;
  const [canceling, setCanceling] = useState<string>();
  const [cancelError, setCancelError] = useState<string>();
  async function cancel(requestId: string) {
    setCanceling(requestId);
    setCancelError(undefined);
    try {
      await readApi<{ requestId: string }>('/api/trading/orders/' + requestId, { method: 'DELETE' });

    } catch (failure) {
      setCancelError(errorText(failure));
    } finally {
      setCanceling(undefined);
    }
  }
  return <>
    <PageHeading title="내 자산" subtitle="원화 기준 보유 자산과 거래 성과" statusLabel="모의 계좌 · KRW" />
    {!session.loginId ? <section className="panel paper-panel"><Link to="/member">로그인하고 내 자산 보기 →</Link></section>
      : <>{error && <p role="alert">{error}</p>}
        {account ? <section className="panel paper-panel">
          <div className="panel-title"><h2>총자산</h2><Link to="/rankings">투자자 랭킹 →</Link></div>
          <div className="total-assets">{won(account.totalKrw)}</div>
          <dl className="paper-terms"><dt>시작 자금 대비 손익</dt>
            <dd>{won(account.profitKrw)} ({decimal(account.returnPct)}%)</dd>
            <dt>보유 원화</dt><dd>{won(account.cashKrw)}</dd>
            <dt>누적 거래 수수료</dt><dd>{won(account.feesKrw)}</dd></dl>
          {account.totalKrw === null && <p role="status">보유 수량을 평가할 최신 호가를 기다리고 있습니다.</p>}
        </section> : !error && <p role="status">계좌를 불러오는 중…</p>}
        <nav className="pair-shortcuts" aria-label="거래소 바로가기"><Link to={pairPath('USDT', 'KRW')}>테더 거래</Link>
          <Link to={pairPath('BTC', 'USDT')}>비트코인 거래</Link></nav>
        <section className="panel paper-panel"><h2>종목별 보유 및 손익</h2>
          <div className="table-scroll"><table className="data-table"><thead><tr>
            {['종목', '보유 수량', '평균 매수가', '매도 예상액', '평가손익', '수익률', '누적 실현손익']
              .map(title => <th key={title}>{title}</th>)}</tr></thead>
            <tbody>{account?.positions.map(p => <tr key={p.balance.asset}><td>
              <Link to={pairPath(p.balance.asset, p.market)}>{p.balance.asset}</Link></td><td>{decimal(p.balance.quantity)}</td>
              <td>{won(p.averageCostKrw)}</td><td>{won(p.valueKrw)}</td>
              <td>{won(p.profitKrw)}</td><td>{decimal(p.returnPct)}%</td>
              <td>{won(p.balance.realizedKrw)}</td>
            </tr>)}</tbody></table></div>
          {account?.positions.length === 0 && <p>아직 거래한 자산이 없습니다.</p>}
        </section>
        <section className="panel paper-panel" id="history"><h2>주문 내역</h2>
          {cancelError && <p role="alert">{cancelError}</p>}
          {session.disconnected ? <p role="status">주문 알림 재연결 중…</p> :
            !history && <p role="status">주문 내역을 불러오는 중…</p>}
          <div className="table-scroll"><table className="data-table"><thead><tr>
            {['주문 시각 (한국시간)', '종목', '구분', '주문 금액 또는 수량', '누적 체결 수량', '미체결 잔여', '지정가', '평균 체결가', '수수료', '결과']
              .map(title => <th key={title}>{title}</th>)}</tr></thead><tbody>
            {history?.map(order => <tr key={order.requestId}><td>{new Date(order.submittedAt ?? order.settledAt).toLocaleString('ko-KR',
              { timeZone: 'Asia/Seoul' })}</td><td>{order.asset}</td><td>{order.side === 'BUY' ? '매수' : '매도'}</td>
              <td>{order.amount ? orderValue(order, order.amount, order.amountCurrency ?? order.market)
                : decimal(order.requestedQuantity) + ' ' + order.asset}</td>
              <td>{decimal(order.quantity)} {order.asset}</td>
              <td>{remainder(order)}</td>
              <td>{won(order.limitPriceKrw)}</td>
              <td>{won(order.quote?.price && order.market === 'KRW' ? order.quote.price :
                order.averagePriceKrw ?? decimalProduct(order.quote?.price, order.quote?.usdtKrw))}</td>
              <td>{order.quote ? won(order.feeKrw) : '—'}</td>
              <td>{order.message} {(order.status === 'OPEN' || order.status === 'PARTIALLY_FILLED') &&
                <button disabled={!!canceling} onClick={() => void cancel(order.requestId)}>주문 취소</button>}</td></tr>)}
          </tbody></table></div>{history?.length === 0 && <p>아직 주문 내역이 없습니다.</p>}
        </section></>}
  </>;
}
