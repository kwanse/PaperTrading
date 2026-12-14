import { useState } from 'react';
import { PageHeading } from '../components/AppShell';
import { formatReturn, usdt, usePaperQuery, type Rankings } from '../features/trading/paperApi';

const pageSize = 50;

export function InvestorRankingsPage() {
  const [scope, setScope] = useState('*');
  const [basis, setBasis] = useState('TOTAL');
  const [metric, setMetric] = useState('PROFIT');
  const [offset, setOffset] = useState(0);
  const assets = usePaperQuery<string[]>('/api/trading/ranking-assets', '', 0, 15000);
  const query = new URLSearchParams({ scope, basis, metric, offset: String(offset), limit: String(pageSize) });
  const result = usePaperQuery<Rankings>('/api/trading/rankings?' + query, '', 0, 3000);
  const board = result.value;
  const label = (basis === 'TOTAL' ? '종합' : '실현') + (metric === 'PROFIT' ? '수익금' : '수익률');
  return <>
    <PageHeading title="투자자 랭킹" subtitle="3초마다 갱신되는 누적 투자 성과" statusLabel="USDT" />
    <section className="panel paper-panel">
      <div className="side-tabs" aria-label="손익 기준">
        {(['TOTAL', 'REALIZED'] as const).map(value =>
          <button key={value} aria-pressed={basis === value} onClick={() => { setOffset(0); setBasis(value); }}>
            {value === 'TOTAL' ? '종합손익' : '실현손익'}
          </button>)}
      </div>
      <div className="paper-filters">
        <label>범위<select value={scope} onChange={event => { setOffset(0); setScope(event.target.value); }}>
          <option value="*">전체 계좌</option>
          {assets.value?.map(asset => <option key={asset}>{asset}</option>)}
        </select></label>
        <label>순위 기준<select value={metric} onChange={event => { setOffset(0); setMetric(event.target.value); }}>
          <option value="PROFIT">수익금</option><option value="RETURN">수익률</option>
        </select></label>
      </div>
      {(result.error || assets.error) && <p role="alert">{result.error || assets.error}</p>}
      {board?.asOf && <p>{board.stale ? '마지막 유효 평가' : '집계 시각'} · {new Date(board.asOf)
        .toLocaleString('ko-KR', { timeZone: 'Asia/Seoul' })} KST</p>}
      {board?.rows.length ? <table className="data-table"><thead>
        <tr><th>순위</th><th>회원</th><th>{label}</th></tr></thead>
        <tbody>{board.rows.map((row, index) => <tr key={index}><td>{row.rank}</td><td>{row.nickname}</td>
          <td>{metric === 'PROFIT' ? usdt(row.profitUsdt) : formatReturn(row.returnPct)}</td></tr>)}</tbody></table>
        : <p role="status">{!board || board.stale ? '첫 유효 집계를 기다리고 있습니다.'
          : '이 조건에 해당하는 투자자가 없습니다.'}</p>}
      {(offset > 0 || (board?.totalRows ?? 0) > pageSize) && <nav className="paper-filters" aria-label="랭킹 페이지">
        <button disabled={!offset} onClick={() => setOffset(Math.max(0, offset - pageSize))}>이전</button>
        <span>{Math.floor(offset / pageSize) + 1}페이지</span>
        <button disabled={!board || offset + pageSize >= board.totalRows}
          onClick={() => setOffset(offset + pageSize)}>다음</button>
      </nav>}
    </section>
  </>;
}
