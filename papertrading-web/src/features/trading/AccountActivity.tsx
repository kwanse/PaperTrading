import { ArrowUpRight, ReceiptText } from 'lucide-react';
import { useState } from 'react';
import { Link } from 'react-router-dom';
import type { TradingDemo } from './useTradingDemo';
import { getAccountSummary } from './accountSummary';
import { formatMoney, formatQuantity, formatTime } from '../../shared/format';
import { Change, CoinIcon } from '../../shared/ui';

export function AccountActivity({ demo }: { demo: TradingDemo }) {
  const [tab, setTab] = useState<'holdings' | 'history'>('holdings');
  const { positions } = getAccountSummary(demo.account, demo.coins);
  return <section className="panel account-activity">
    <div className="activity-heading"><div className="line-tabs">
      <button className={tab === 'holdings' ? 'active' : ''} aria-pressed={tab === 'holdings'}
        onClick={() => setTab('holdings')}>보유 자산 <span>{positions.length}</span></button>
      <button className={tab === 'history' ? 'active' : ''} aria-pressed={tab === 'history'}
        onClick={() => setTab('history')}>거래 내역 <span>{demo.account.trades.length}</span></button>
    </div><Link to={`/portfolio${tab === 'history' ? '?tab=history' : ''}`} aria-label="자산 상세 보기">
      <ArrowUpRight size={17} /></Link></div>
    {tab === 'holdings' && <div className="compact-positions">
      <div className="compact-table-head"><span>보유 코인</span><span>평가금액 / 수익률</span></div>
      {positions.map((position) => <Link className="compact-position" key={position.symbol}
        to={`/markets/${position.symbol}`}>
        <CoinIcon coin={position.coin} small /><div><strong>{position.coin.name}</strong>
          <small>{formatQuantity(position.quantity)} {position.symbol}</small></div>
        <div>
          <strong>{formatMoney(position.value)} <small>KRW</small></strong>
          <Change value={position.returnRate} />
        </div>
      </Link>)}
      {positions.length === 0 && <div className="empty-state">첫 코인을 매수해보세요.</div>}
      <div className="asset-hint"><span className="status-dot" /> 평가금액은 예시 시세를 기준으로 계산합니다.</div>
    </div>}
    {tab === 'history' && <div className="compact-history">
      {demo.account.trades.length === 0 && <div className="empty-state history-empty"><ReceiptText size={28} />
        <strong>첫 거래를 기다리고 있어요</strong><span>모의 주문을 하면 이곳에서 확인할 수 있습니다.</span></div>}
      {demo.account.trades.slice(0, 5).map((trade) => <div className="compact-trade" key={trade.id}>
        <span className={`trade-side ${trade.side}`}>{trade.side === 'buy' ? '매수' : '매도'}</span>
        <div><strong>{trade.symbol}</strong><small>{formatTime(trade.createdAt)}</small></div>
        <div><strong>{formatMoney(trade.amount)} KRW</strong>
          <small>{formatQuantity(trade.quantity)} {trade.symbol}</small></div>
      </div>)}
    </div>}
  </section>;
}
