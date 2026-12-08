import { CheckCircle2, X } from 'lucide-react';
import { useEffect, useState } from 'react';
import { Link, Navigate, Route, Routes, useParams } from 'react-router-dom';
import { DemoNotice, Footer, Header } from './components/AppShell';
import { MemberPage } from './features/member/MemberPage';
import { useMemberSession } from './features/member/useMemberSession';
import { useTradingDemo } from './features/trading/useTradingDemo';
import { isLiveMarket } from './features/market/useMarketFeed';
import { displayAmount, usePaperQuery, type Portfolio } from './features/trading/paperApi';
import { orderMessage, useOrderStream } from './features/trading/useOrderStream';
import { InvestorRankingsPage } from './pages/InvestorRankingsPage';
import { PaperPortfolioPage } from './pages/PaperPortfolioPage';
import { formatMoney } from './shared/format';
import { MarketsPage } from './pages/MarketsPage';
import { PortfolioPage } from './pages/PortfolioPage';
import { TradePage } from './pages/TradePage';

function LegacyTradeRedirect() {
  const { symbol } = useParams();
  return <Navigate to={symbol ? `/markets/${encodeURIComponent(symbol)}` : '/markets'} replace />;
}

export default function App() {
  const demo = useTradingDemo();
  const session = useMemberSession();
  const [revision, setRevision] = useState(0);
  const loginId = session.member?.loginId;
  const stream = useOrderStream(isLiveMarket ? loginId : undefined);
  const portfolio = usePaperQuery<Portfolio>(isLiveMarket && loginId ? '/api/trading/portfolio' : null, loginId, revision);
  const trading = { loginId, orders: stream.orders, disconnected: stream.disconnected, portfolio: portfolio.value, refresh: () => setRevision(value => value + 1) };
  const cash = isLiveMarket ? displayAmount(portfolio.value?.cashKrw, 'KRW') : formatMoney(demo.account.cash);
  const [toast, setToast] = useState('');
  useEffect(() => {
    const order = stream.latest;
    if (order) setToast(order.asset + ' · ' + orderMessage(order));
    else setToast('');
    setRevision(value => value + 1);
  }, [loginId, stream.orders]);
  useEffect(() => {
    if (!toast) return;
    const timeout = window.setTimeout(() => setToast(''), 5000);
    return () => window.clearTimeout(timeout);
  }, [toast]);

  return <div className={isLiveMarket ? 'app-shell live-shell' : 'app-shell'}><a className="skip-link" href="#main-content">본문으로 건너뛰기</a>
    <Header cash={cash} nickname={session.member?.nickname} />{!isLiveMarket && <DemoNotice />}
    <main id="main-content" className="main-content"><Routes>
      <Route path="/" element={<Navigate to="/markets" replace />} />
      <Route path="/trade/:symbol?" element={<LegacyTradeRedirect />} />
      <Route path="/markets" element={<MarketsPage demo={demo} />} />
      <Route path="/markets/trading-data" element={<MarketsPage demo={demo} />} />
      <Route path="/markets/:symbol" element={<TradePage session={trading} demo={demo} onSuccess={setToast} />} />
      <Route path="/portfolio" element={isLiveMarket
        ? <PaperPortfolioPage session={trading} error={portfolio.error} />
        : <PortfolioPage demo={demo} />} />
      {isLiveMarket && <Route path="/rankings" element={<InvestorRankingsPage />} />}
      <Route path="/member" element={<MemberPage mode="login" session={session} />} />
      <Route path="/member/signup" element={<MemberPage key="signup" mode="signup" session={session} />} />
      <Route path="*" element={<div className="not-found"><h1>페이지를 찾을 수 없습니다.</h1>
        <Link to="/markets">마켓으로 돌아가기</Link></div>} />
    </Routes></main><Footer />
    {toast && <div className="toast" role="status"><CheckCircle2 size={20} /><div><strong>{toast}</strong>
      <Link to="/portfolio?tab=history" onClick={() => setToast('')}>거래 내역 확인</Link></div>
      <button className="icon-button" aria-label="알림 닫기" onClick={() => setToast('')}><X size={16} /></button></div>}
  </div>;
}
