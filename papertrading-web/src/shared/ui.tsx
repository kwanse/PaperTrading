import { Search, Star } from 'lucide-react';
import type { CSSProperties, InputHTMLAttributes } from 'react';
import type { MarketAsset } from '../features/market/market';
import { formatPercent } from './format';

export function CoinIcon({ coin, small = false }: { coin: MarketAsset; small?: boolean }) {
  return (
    <span className={`coin-icon ${small ? 'small' : ''}`}
      style={{ '--coin-color': coin.color } as CSSProperties} aria-hidden="true">
      {coin.mark}
    </span>
  );
}

export function CoinIdentity({ coin, quote = 'KRW' }: { coin: MarketAsset; quote?: string }) {
  return <div className="coin-identity"><CoinIcon coin={coin} />
    <div><strong>{coin.name}</strong><span>{coin.symbol}<i>/ {quote}</i></span></div>
  </div>;
}

export function Change({ value }: { value: number }) {
  return <span className={`change ${value >= 0 ? 'positive' : 'negative'}`}>{formatPercent(value)}</span>;
}

export function FavoriteButton({ symbol, selected, onToggle }: {
  symbol: string; selected: boolean; onToggle: (symbol: string) => void;
}) {
  return <button type="button" className={`icon-button favorite ${selected ? 'selected' : ''}`}
    aria-label={`${symbol} 관심 종목 ${selected ? '해제' : '추가'}`} aria-pressed={selected}
    onClick={() => onToggle(symbol)}><Star size={15} /></button>;
}

type SearchFieldProps = Omit<InputHTMLAttributes<HTMLInputElement>, 'value' | 'onChange'> & {
  value: string;
  onChange: (value: string) => void;
};

export function SearchField({ value, onChange, ...inputProps }: SearchFieldProps) {
  return <label className="search-field"><Search size={16} aria-hidden="true" />
    <input {...inputProps} aria-label="코인 검색" placeholder="코인명 또는 심볼 검색" value={value}
      onChange={(event) => onChange(event.target.value)} />
  </label>;
}

export function Sparkline({ positive = true, seed = 0 }: { positive?: boolean; seed?: number }) {
  const points = Array.from({ length: 30 }, (_, index) => {
    const trend = positive ? 27 - index * 0.6 : 8 + index * 0.6;
    return `${index * 3.4},${trend + Math.sin(index * 1.4 + seed) * 5 + Math.cos(index * 0.6) * 4}`;
  }).join(' ');
  return <svg className={`sparkline ${positive ? 'positive' : 'negative'}`}
    viewBox="0 0 100 40" aria-hidden="true">
    <polyline points={points} fill="none" stroke="currentColor" strokeWidth="1.6" />
  </svg>;
}
