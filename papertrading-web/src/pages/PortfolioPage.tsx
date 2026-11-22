import { ArrowUpRight, CircleDollarSign, ReceiptText, Wallet } from 'lucide-react';
import { Link, useSearchParams } from 'react-router-dom';
import { PageHeading } from '../components/AppShell';
import { getAccountSummary } from '../features/trading/accountSummary';
import { INITIAL_CAPITAL } from '../features/trading/trading';
import type { TradingDemo } from '../features/trading/useTradingDemo';
import { Change, CoinIdentity } from '../shared/ui';
import { formatMoney, formatQuantity, formatTime } from '../shared/format';

function Allocation({ demo }: { demo: TradingDemo }) {
  const { positions, totalValue } = getAccountSummary(demo.account, demo.coins);
  const allocations = [
    { label: '원화', value: demo.account.cash, color: '#5ed5b4' },
    ...positions.map((position) => ({ label: position.symbol, value: position.value, color: position.coin.color })),
  ];
  let offset = 0;
  const segments = allocations.map((item) => {
    const percent = totalValue > 0 ? item.value / totalValue * 100 : 0;
    const segment = { ...item, percent, offset };
    offset += percent;
    return segment;
  });
  return <section className="panel allocation-card">
    <div className="panel-title"><h2>자산 비중</h2><span>평가금액 기준</span></div>
    <div className="allocation-content">
      <svg viewBox="0 0 160 160" className="allocation-donut" role="img" aria-label="자산 비중 차트">
      <circle cx="80" cy="80" r="58" fill="none" stroke="#26303d" strokeWidth="14" />
      {segments.map((item) => <circle key={item.label} cx="80" cy="80" r="58" pathLength="100"
        fill="none" stroke={item.color} strokeWidth="14" strokeDasharray={`${Math.max(0, item.percent - 1)} 100`}
        strokeDashoffset={-item.offset} transform="rotate(-90 80 80)" />)}
      <text x="80" y="76" textAnchor="middle" className="donut-title">MY ASSETS</text>
      <text x="80" y="101" textAnchor="middle" className="donut-value">{positions.length + 1}<tspan> 자산</tspan></text>
    </svg><div className="allocation-legend">{segments.map((item) => <div key={item.label}>
      <span><i style={{ background: item.color }} />{item.label}</span><strong>{item.percent.toFixed(1)}%</strong>
    </div>)}</div></div>
  </section>;
}

function HoldingsTable({ demo }: { demo: TradingDemo }) {
  const { positions } = getAccountSummary(demo.account, demo.coins);
  return <div className="table-scroll"><table className="data-table holdings-table"><thead><tr>
    <th>보유 자산</th><th>보유 수량</th><th>평균 매수가</th><th>평가금액</th><th>평가손익 / 수익률</th><th />
  </tr></thead><tbody>{positions.map((position) => <tr key={position.symbol}>
    <td><CoinIdentity coin={position.coin} /></td>
    <td>{formatQuantity(position.quantity)}<small className="unit">{position.symbol}</small></td>
    <td>{formatMoney(position.cost / position.quantity)}<small className="unit">KRW</small></td>
    <td><strong>{formatMoney(position.value)}</strong><small className="unit">KRW</small></td>
    <td><div className={position.profit >= 0 ? 'positive' : 'negative'}>
      {position.profit >= 0 ? '+' : ''}{formatMoney(position.profit)} <small>KRW</small></div>
      <Change value={position.returnRate} /></td>
    <td><Link to={`/markets/${position.symbol}`} className="trade-link">거래 <ArrowUpRight size={13} /></Link></td>
  </tr>)}</tbody></table>
    {positions.length === 0 && <div className="empty-state">
      보유한 코인이 없습니다. 첫 모의 거래를 시작해보세요.
    </div>}
  </div>;
}

function HistoryTable({ demo }: { demo: TradingDemo }) {
  if (demo.account.trades.length === 0) return <div className="empty-state portfolio-empty"><ReceiptText size={36} />
    <h3>아직 거래 내역이 없어요.</h3><p>첫 모의 거래를 시작하고 투자 경험을 쌓아보세요.</p>
    <Link to="/markets" className="primary-button">마켓으로 이동 <ArrowUpRight size={16} /></Link></div>;
  return <div className="table-scroll"><table className="data-table history-table"><thead><tr>
    <th>거래 시각</th><th>종목</th><th>구분</th><th>체결 가격</th><th>수량</th><th>체결 금액</th><th>수수료</th><th>상태</th>
  </tr></thead><tbody>{demo.account.trades.map((trade) => <tr key={trade.id}>
    <td>{formatTime(trade.createdAt)}</td><td><strong>{trade.symbol}</strong><small className="unit">KRW</small></td>
    <td><span className={`trade-side ${trade.side}`}>{trade.side === 'buy' ? '매수' : '매도'}</span></td>
    <td>{formatMoney(trade.price)}</td><td>{formatQuantity(trade.quantity)}</td>
    <td>{formatMoney(trade.amount)}</td><td>{formatMoney(trade.fee)}</td>
    <td><span className="filled-label">체결 완료</span></td>
  </tr>)}</tbody></table></div>;
}

export function PortfolioPage({ demo }: { demo: TradingDemo }) {
  const [params, setParams] = useSearchParams();
  const history = params.get('tab') === 'history';
  const summary = getAccountSummary(demo.account, demo.coins);
  return <>
    <PageHeading title="내 자산" subtitle="쌓여가는 경험, 한눈에 보는 나의 투자 기록." />
    <div className="portfolio-overview"><section className="panel portfolio-summary">
      <div className="summary-top"><span><Wallet size={16} /> 총 보유 자산</span>
        <span className="subtle-pill">가상 자산</span></div>
      <div className="total-assets">{formatMoney(summary.totalValue)}<small>KRW</small></div>
      <div className="portfolio-return"><Change value={summary.returnRate} /><span>초기 자금 대비</span></div>
      <div className="summary-details"><div><span>총 투자손익</span>
        <strong className={summary.totalProfit >= 0 ? 'positive' : 'negative'}>
          {summary.totalProfit >= 0 ? '+' : ''}{formatMoney(summary.totalProfit)}<small> KRW</small></strong></div>
        <div><span>코인 평가금액</span><strong>{formatMoney(summary.investmentValue)}<small> KRW</small></strong></div>
        <div><span>주문 가능 원화</span><strong>{formatMoney(demo.account.cash)}<small> KRW</small></strong></div>
      </div>
      <div className="initial-capital"><CircleDollarSign size={14} /> 초기 가상 자금 {formatMoney(INITIAL_CAPITAL)} KRW</div>
    </section><Allocation demo={demo} /></div>
    <section className="panel portfolio-table"><div className="portfolio-table-heading"><div className="line-tabs">
      <button className={!history ? 'active' : ''} aria-pressed={!history} onClick={() => setParams({})}>
        보유 자산 <span>{summary.positions.length}</span></button>
      <button className={history ? 'active' : ''} aria-pressed={history} onClick={() => setParams({ tab: 'history' })}>
        거래 내역 <span>{demo.account.trades.length}</span></button>
    </div><span className="muted">{history ? '이번 연습에서 체결된 주문' : '평균 매수가는 매수 수수료 포함'}</span></div>
      {history ? <HistoryTable demo={demo} /> : <HoldingsTable demo={demo} />}
      <div className="table-footer"><span>모의투자 계정</span><span>새로고침하면 초기 예시 자산으로 돌아갑니다.</span></div>
    </section>
    <div className="portfolio-bottom-note"><span>작은 시도들이 모여, 더 나은 투자자가 됩니다.</span>
      <Link to="/markets">다음 기회 찾아보기 <ArrowUpRight size={15} /></Link></div>
  </>;
}
