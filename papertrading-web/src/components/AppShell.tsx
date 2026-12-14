import { ArrowUpRight, ChevronRight, FlaskConical, HelpCircle, Paperclip, Wallet, X } from 'lucide-react';
import { useRef, useState } from 'react';
import { Link, NavLink } from 'react-router-dom';
import { MarketSearchField } from '../features/market-search/MarketSearchField';
import { isLiveMarket } from '../features/market/useMarketFeed';

const navigation = [
  { to: '/markets', label: isLiveMarket ? '거래소' : '마켓' },
  { to: '/portfolio', label: '내 자산' },
  ...(isLiveMarket ? [{ to: '/rankings', label: '투자자 랭킹' }] : []),
];

export function Header({ cash, nickname }: { cash: string; nickname?: string }) {
  return <header className="app-header">
    <NavLink to="/markets" className="brand" aria-label="Paper Trading 홈">
      <svg className="brand-mark" viewBox="0 0 36 36" aria-hidden="true">
        <path d="m4 18 28-13-10 27-6-10-12-4Zm12 4L32 5" />
      </svg>
      <span>paper<span className="brand-light">trading</span><span className="brand-dot">.</span></span>
    </NavLink>
    <nav className="main-nav" aria-label="주 메뉴">
      {navigation.map((item) => <NavLink key={item.to} to={item.to}
        className={({ isActive }) => isActive ? 'nav-link active' : 'nav-link'}>{item.label}</NavLink>)}
      <MarketSearchField />
    </nav>
    <div className="header-account">
      <span className="demo-pill"><FlaskConical size={13} /> 모의투자</span>
      <NavLink to="/portfolio" className="wallet-link"><Wallet size={16} />
        <span>{cash} <small>{isLiveMarket ? 'USDT' : 'KRW'}</small></span></NavLink>
      <NavLink to="/member" className="member-link" aria-label={nickname ? `${nickname} 내 계정` : '로그인'}>
        {nickname ?? '로그인'}
      </NavLink>
    </div>
  </header>;
}

export function DemoNotice() {
  const [visible, setVisible] = useState(true);
  if (!visible) return null;
  return <div className="demo-notice">
    <div><span className="notice-icon"><Paperclip size={15} /></span>
      <strong>부담 없이, 당신의 투자 감각을 깨워보세요.</strong>
      <span>가상 자금으로 연습하는 모의투자 공간입니다.</span>
    </div>
    <button className="icon-button" aria-label="안내 닫기" onClick={() => setVisible(false)}><X size={16} /></button>
  </div>;
}

export function PageHeading({ title, subtitle, parent, statusLabel = '예시 시세 · KRW 마켓' }: {
  title: string;
  subtitle: string;
  parent?: { to: string; label: string };
  statusLabel?: string;
}) {
  return <div className="page-heading"><div>
    <div className="breadcrumb">
      {parent ? <Link to={parent.to}>{parent.label}</Link> : '워크스페이스'}
      <ChevronRight size={12} /> {title}
    </div>
    <h1>{title}<span className="heading-dot" /></h1>
    <p>{subtitle}</p>
  </div><span className="sample-label"><span /> {statusLabel}</span></div>;
}

export function Footer() {
  const dialogRef = useRef<HTMLDialogElement>(null);
  return <>
    <footer className="app-footer">
      <span><span className="status-dot" /> 모의투자 환경 <i /> 실제 자산은 사용되지 않습니다.</span>
      <span className="footer-right">© 2026 Paper Trading
        <button onClick={() => dialogRef.current?.showModal()}><HelpCircle size={13} /> 이용 안내</button>
      </span>
    </footer>
    <dialog ref={dialogRef} className="help-dialog">
      <div className="dialog-heading"><span className="eyebrow">PAPER TRADING GUIDE</span>
        <button className="icon-button" aria-label="이용 안내 닫기"
          onClick={() => dialogRef.current?.close()}><X size={20} /></button></div>
      <h2>투자 연습, 가볍게 시작하세요.</h2>
      <p>{isLiveMarket ? '가입하면 모의 계좌에 10,000 USDT가 지급됩니다.' : '가상 원화와 예시 보유 자산을 합쳐 1,000만 원으로 시작합니다.'}</p>
      <ol><li>마켓에서 관심 있는 코인을 찾아보세요.</li><li>종목을 선택하고 상세 화면에서 주문을 해보세요.</li>
        <li>내 자산에서 보유 현황과 거래 내역을 확인하세요.</li></ol>
      <div className="help-note">{isLiveMarket
        ? '바이낸스 USDT 현물 호가로 거래합니다. 주문창에서 예상 체결가와 수수료를 확인하세요.'
        : '예시 모드의 계좌는 새로고침하면 초기화됩니다. 주문 수수료는 0.05%, 최소 주문 금액은 5,000원입니다.'}</div>
      <button className="primary-button" onClick={() => dialogRef.current?.close()}>
        연습 시작하기 <ArrowUpRight size={16} />
      </button>
    </dialog>
  </>;
}
