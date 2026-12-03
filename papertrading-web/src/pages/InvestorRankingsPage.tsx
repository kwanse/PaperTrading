import { useState } from 'react';
import { PageHeading } from '../components/AppShell';
import { won, usePaperQuery, type Rankings } from '../features/trading/paperApi';

export function InvestorRankingsPage() {
  const [scope, setScope] = useState('*');
  const [period, setPeriod] = useState('LIFETIME');
  const [basis, setBasis] = useState('TOTAL');
  const assets = usePaperQuery<string[]>('/api/trading/ranking-assets', '', 0, 15000);
  const query = new URLSearchParams({ scope, period, basis });
  const result = usePaperQuery<Rankings>('/api/trading/rankings?' + query);
  const board = result.value;
  return <>
    <PageHeading title="투자자 랭킹" subtitle="회원별 원화 순손익 순위" statusLabel="KRW" />
    <section className="panel paper-panel">
      <div className="paper-filters">
        <label>종목<select value={scope} onChange={e => setScope(e.target.value)}>
          <option value="*">전체 종목</option>
          {assets.value?.map(asset => <option key={asset}>{asset}</option>)}</select></label>
        <label>기간<select value={period} onChange={e => setPeriod(e.target.value)}>
          <option value="LIFETIME">누적</option><option value="MONTH">이번 달</option></select></label>
        <label>손익 기준<select value={basis} onChange={e => setBasis(e.target.value)}>
          <option value="TOTAL">보유분 포함 손익</option><option value="REALIZED">실현손익</option></select></label>
      </div>
      {period === 'MONTH' && <p>{basis === 'TOTAL' ? '한국시간 월초 대비 손익 변화' : '이번 달 매도에서 확정한 손익'}</p>}
      {(result.error || assets.error) && <p role="alert">{result.error || assets.error}</p>}
      {board?.asOf && <p>{board.stale ? '마지막 평가' : '집계 시각'} · {new Date(board.asOf).toLocaleString('ko-KR',
        { timeZone: 'Asia/Seoul' })} KST</p>}
      {board?.rows.length ? <table className="data-table"><thead><tr><th>순위</th><th>회원</th><th>원화 순손익</th></tr></thead>
        <tbody>{board.rows.map((row, index) => <tr key={index}><td>{row.rank}</td><td>{row.nickname}</td>
          <td>{won(row.profitKrw)}</td></tr>)}</tbody></table>
        : <p role="status">{!board ? '순위를 불러오는 중…' : board.stale ? '평가에 필요한 호가를 기다리고 있습니다.'
          : '이 조건에 해당하는 투자자가 없습니다.'}</p>}
    </section>
  </>;
}
