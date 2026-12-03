import { Search } from 'lucide-react';
import { useEffect, useId, useState, type KeyboardEvent } from 'react';
import { useLocation, useNavigate } from 'react-router-dom';
import { isLiveMarket } from '../market/useMarketFeed';
import { searchMarkets } from './searchMarkets';
import { useSearchCatalog } from './useSearchCatalog';

const suggestionLimit = 5;
const quote = isLiveMarket ? 'USDT' : 'KRW';

export function MarketSearchField() {
  const navigate = useNavigate();
  const location = useLocation();
  const listId = useId();
  const applied = new URLSearchParams(location.search).get('q') ?? '';
  const [draft, setDraft] = useState(applied);
  const [open, setOpen] = useState(false);
  const [activeSymbol, setActiveSymbol] = useState('');
  const { assets, status } = useSearchCatalog(open);
  const showPopup = open && Boolean(draft.trim());
  const suggestions = showPopup && status === 'ready'
    ? searchMarkets(assets, draft, quote).slice(0, suggestionLimit) : [];
  const activeIndex = suggestions.findIndex(asset => asset.symbol === activeSymbol);

  useEffect(() => {
    setDraft(applied);
    setOpen(false);
    setActiveSymbol('');
  }, [location.key, applied]);

  function close() {
    setOpen(false);
    setActiveSymbol('');
  }

  function submit(value: string) {
    const query = value.trim();
    const search = new URLSearchParams();
    if (query) search.set('q', query);
    setDraft(query);
    close();
    const destination = { pathname: '/markets', search: search.toString() };
    if (location.pathname !== '/markets' || location.search.slice(1) !== destination.search) navigate(destination);
  }

  function select(symbol: string) {
    submit(`${symbol}/${quote}`);
  }

  function handleKey(event: KeyboardEvent<HTMLInputElement>) {
    if (event.nativeEvent.isComposing || event.nativeEvent.keyCode === 229) {
      if (event.key === 'Enter') event.preventDefault();
      return;
    }
    if (event.key === 'Enter') {
      event.preventDefault();
      if (activeIndex >= 0) select(suggestions[activeIndex].symbol);
      else submit(draft);
      return;
    }
    if (event.key === 'Escape') {
      close();
      return;
    }
    if (event.key !== 'ArrowDown' && event.key !== 'ArrowUp') return;
    if (!draft.trim()) return;
    event.preventDefault();
    setOpen(true);
    const count = suggestions.length;
    if (!count) return;
    const next = event.key === 'ArrowDown' ? (activeIndex + 1) % count
      : (Math.max(0, activeIndex) + count - 1) % count;
    setActiveSymbol(suggestions[next].symbol);
  }

  return <form role="search" className="market-search" aria-label="마켓 종목 검색"
    onBlur={event => { if (!event.currentTarget.contains(event.relatedTarget)) close(); }}
    onSubmit={event => { event.preventDefault(); submit(draft); }}>
    <div className="search-field">
      <input role="combobox" aria-label="코인 검색" placeholder="코인명 또는 심볼 검색" value={draft}
        autoComplete="off" enterKeyHint="search" aria-autocomplete="list" aria-expanded={suggestions.length > 0}
        aria-controls={suggestions.length ? listId : undefined}
        aria-activedescendant={activeIndex >= 0 ? `${listId}-${activeIndex}` : undefined}
        onChange={event => { setDraft(event.target.value); setActiveSymbol(''); setOpen(true); }}
        onFocus={() => setOpen(true)} onClick={() => setOpen(true)} onKeyDown={handleKey} />
      <button type="submit" aria-label="검색 실행" title="검색"><Search size={17} aria-hidden="true" /></button>
    </div>
    {suggestions.length > 0 && <ul className="market-suggestions" role="listbox" id={listId} aria-label="추천 종목">
      {suggestions.map((asset, index) => <li key={asset.symbol} id={`${listId}-${index}`} role="option"
        aria-selected={index === activeIndex} onMouseDown={event => event.preventDefault()}
        onClick={() => select(asset.symbol)}>
        <span>{asset.name}</span><small>{asset.symbol}</small>
      </li>)}
    </ul>}
    {showPopup && !suggestions.length && <div className="market-suggestions search-status" role="status">
      {status === 'loading' && '종목을 불러오는 중입니다.'}
      {status === 'error' && '추천 종목을 불러오지 못했습니다.'}
      {status === 'ready' && '추천 종목이 없습니다.'}
    </div>}
  </form>;
}
