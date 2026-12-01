import { CheckCircle2, X } from 'lucide-react';
import { useEffect, useState } from 'react';
import { Link, Navigate, Route, Routes, useParams } from 'react-router-dom';
import { DemoNotice, Footer, Header } from './components/AppShell';
import { MemberPage } from './features/member/MemberPage';
import { useMemberSession } from './features/member/useMemberSession';
import { useTradingDemo } from './features/trading/useTradingDemo';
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
  const [toast, setToast] = useState('');
  useEffect(() => {
    if (!toast) return;
    const timeout = window.setTimeout(() => setToast(''), 5000);
    return () => window.clearTimeout(timeout);
  }, [toast]);

  return <div className="app-shell"><a className="skip-link" href="#main-content">본문으로 건너뛰기</a>
    <Header cash={demo.account.cash} nickname={session.member?.nickname} /><DemoNotice />
    <main id="main-content" className="main-content"><Routes>
      <Route path="/" element={<Navigate to="/markets" replace />} />
      <Route path="/trade/:symbol?" element={<LegacyTradeRedirect />} />
      <Route path="/markets" element={<MarketsPage demo={demo} />} />
      <Route path="/markets/trading-data" element={<MarketsPage demo={demo} />} />
      <Route path="/markets/:symbol" element={<TradePage demo={demo} onSuccess={setToast} />} />
      <Route path="/portfolio" element={<PortfolioPage demo={demo} />} />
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
