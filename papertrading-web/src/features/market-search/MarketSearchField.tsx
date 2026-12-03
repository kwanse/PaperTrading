import { useId, useState, type KeyboardEvent } from 'react';
import { useNavigate } from 'react-router-dom';
import { SearchField } from '../../shared/ui';
import type { MarketAsset } from '../market/market';

const suggestionLimit = 5;

interface Props {
  query: string;
  onQueryChange: (query: string) => void;
  matches: readonly MarketAsset[];
}

export function MarketSearchField({ query, onQueryChange, matches }: Props) {
  const navigate = useNavigate();
  const listId = useId();
  const [open, setOpen] = useState(false);
  const [activeSymbol, setActiveSymbol] = useState('');
  const suggestions = query.trim() ? matches.slice(0, suggestionLimit) : [];
  const expanded = open && suggestions.length > 0;
  const activeIndex = suggestions.findIndex(asset => asset.symbol === activeSymbol);

  function updateQuery(value: string) {
    onQueryChange(value);
    setActiveSymbol('');
    setOpen(true);
  }

  function close() {
    setOpen(false);
    setActiveSymbol('');
  }

  function select(asset: MarketAsset) {
    close();
    navigate(`/markets/${encodeURIComponent(asset.symbol)}`);
  }

  function handleKey(event: KeyboardEvent<HTMLInputElement>) {
    if (event.nativeEvent.isComposing || event.nativeEvent.keyCode === 229) return;
    if (event.key === 'Escape' && expanded) {
      event.preventDefault();
      close();
      return;
    }
    if (!suggestions.length) return;
    if (event.key === 'Enter' && expanded) {
      event.preventDefault();
      select(suggestions[Math.max(0, activeIndex)]);
      return;
    }
    if (event.key !== 'ArrowDown' && event.key !== 'ArrowUp') return;
    event.preventDefault();
    const count = suggestions.length;
    const next = event.key === 'ArrowDown' ? (activeIndex + 1) % count
      : (Math.max(0, activeIndex) + count - 1) % count;
    setActiveSymbol(suggestions[next].symbol);
    setOpen(true);
  }

  return <div className="market-search">
    <SearchField value={query} onChange={updateQuery} role="combobox" autoComplete="off"
      aria-autocomplete="list" aria-expanded={expanded} aria-controls={expanded ? listId : undefined}
      aria-activedescendant={expanded && activeIndex >= 0 ? `${listId}-${activeIndex}` : undefined}
      onFocus={() => setOpen(true)} onClick={() => setOpen(true)} onBlur={close} onKeyDown={handleKey} />
    {expanded && <ul className="market-suggestions" role="listbox" id={listId} aria-label="추천 종목">
      {suggestions.map((asset, index) => <li key={asset.symbol} id={`${listId}-${index}`} role="option"
        aria-selected={index === activeIndex} onMouseDown={event => event.preventDefault()}
        onClick={() => select(asset)}>
        <span>{asset.name}</span><small>{asset.symbol}</small>
      </li>)}
    </ul>}
  </div>;
}
