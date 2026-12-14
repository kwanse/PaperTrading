import { useState } from 'react';
import { ArrowLeft } from 'lucide-react';
import { Link, useSearchParams } from 'react-router-dom';
import { pairPath } from '../features/market/ExchangeMarketList';
import { formatReturn, usdt, usePaperQuery, type Rankings } from '../features/trading/paperApi';

const pageSize = 50;
type Basis = 'TOTAL' | 'REALIZED';
type Metric = 'PROFIT' | 'RETURN';

export function InvestorRankingsPage() {
  const [params, setParams] = useSearchParams();
  const scope = params.get('scope') || '*';
  const [basis, setBasis] = useState<Basis>('TOTAL');
  const [metric, setMetric] = useState<Metric>('PROFIT');
  const assets = usePaperQuery<string[]>('/api/trading/ranking-assets', '', 0, 15000);

  function selectScope(asset: string) {
    const next = new URLSearchParams(params);
    if (asset === '*') next.delete('scope');
    else next.set('scope', asset);
    setParams(next, { replace: true });
  }

  return <div className="investor-rankings">
    <header className="exchange-heading">
      <div><h1>{scope === '*' ? '투자자 랭킹' : scope + ' 투자자 랭킹'}</h1>
        <p>USDT 기준 누적 성과 · 3초마다 갱신</p></div>
      {assets.value?.includes(scope) && <Link className="exchange-action" to={pairPath(scope)}>
        <ArrowLeft size={15} aria-hidden="true" />{scope} 거래 화면
      </Link>}
    </header>
    <section className="panel" aria-label="투자자 순위">
      <div className="side-tabs" role="group" aria-label="손익 기준">
        {(['TOTAL', 'REALIZED'] as const).map(value =>
          <button key={value} aria-pressed={basis === value} onClick={() => setBasis(value)}>
            {value === 'TOTAL' ? '종합손익' : '실현손익'}
          </button>)}
      </div>
      <div className="paper-filters">
        <label>범위<select value={scope} onChange={event => selectScope(event.target.value)}>
          <option value="*">전체 계좌</option>
          {scope !== '*' && !assets.value?.includes(scope) && <option>{scope}</option>}
          {assets.value?.map(asset => <option key={asset}>{asset}</option>)}
        </select></label>
        <label>순위 기준<select value={metric} onChange={event => setMetric(event.target.value as Metric)}>
          <option value="PROFIT">수익금</option><option value="RETURN">수익률</option>
        </select></label>
      </div>
      {assets.error && <p role="alert">{assets.error}</p>}
      <RankingBoard key={[scope, basis, metric].join('/')} scope={scope} basis={basis} metric={metric} />
    </section>
  </div>;
}

function RankingBoard({ scope, basis, metric }: { scope: string; basis: Basis; metric: Metric }) {
  const [offset, setOffset] = useState(0);
  const query = new URLSearchParams({ scope, basis, metric, offset: String(offset), limit: String(pageSize) });
  const result = usePaperQuery<Rankings>('/api/trading/rankings?' + query, '', 0, 3000);
  const board = result.value;
  const label = (basis === 'TOTAL' ? '종합' : '실현') + (metric === 'PROFIT' ? '수익금' : '수익률');

  return <>
    {result.error && <p role="alert">{result.error}</p>}
    {board?.asOf && <p className="ranking-as-of">{board.stale ? '마지막 유효 평가' : '집계 시각'} · {new Date(board.asOf)
      .toLocaleString('ko-KR', { timeZone: 'Asia/Seoul' })} KST</p>}
    {board?.rows.length ? <table className="data-table"><thead>
      <tr><th>순위</th><th>회원</th><th>{label}</th></tr></thead>
      <tbody>{board.rows.map((row, index) => <tr key={index}><td>{row.rank}</td><td>{row.nickname}</td>
        <td>{metric === 'PROFIT' ? usdt(row.profitUsdt) : formatReturn(row.returnPct)}</td></tr>)}</tbody></table>
      : <p role="status">{!board || board.stale ? '첫 유효 집계를 기다리고 있습니다.'
        : '이 조건에 해당하는 투자자가 없습니다.'}</p>}
    {(offset > 0 || (board?.totalRows ?? 0) > pageSize) && <nav className="ranking-pages" aria-label="랭킹 페이지">
      <button disabled={!offset} onClick={() => setOffset(Math.max(0, offset - pageSize))}>이전</button>
      <span>{Math.floor(offset / pageSize) + 1}페이지</span>
      <button disabled={!board || offset + pageSize >= board.totalRows}
        onClick={() => setOffset(offset + pageSize)}>다음</button>
    </nav>}
  </>;
}
