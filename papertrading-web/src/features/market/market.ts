export interface MarketAsset {
  symbol: string;
  name: string;
  englishName: string;
  mark: string;
  color: string;
}

export interface Coin extends MarketAsset {
  price: number;
  change: number;
  volume: number;
  high: number;
  low: number;
}

// Illustrative quotes, not live exchange data. Replace this source when an API is available.
export const mockCoins: Coin[] = [
  {
    symbol: 'BTC', name: '비트코인', englishName: 'Bitcoin', mark: '₿', color: '#f7931a',
    price: 134600000, change: 2.31, volume: 1284300000000, high: 135900000, low: 130250000,
  },
  {
    symbol: 'ETH', name: '이더리움', englishName: 'Ethereum', mark: 'Ξ', color: '#7c8deb',
    price: 4730000, change: 1.84, volume: 684200000000, high: 4812000, low: 4585000,
  },
  {
    symbol: 'SOL', name: '솔라나', englishName: 'Solana', mark: '≋', color: '#b08aff',
    price: 217000, change: 5.12, volume: 312600000000, high: 221500, low: 203400,
  },
  {
    symbol: 'XRP', name: '리플', englishName: 'XRP', mark: '×', color: '#c2ccda',
    price: 3180, change: -1.27, volume: 248500000000, high: 3285, low: 3120,
  },
  {
    symbol: 'DOGE', name: '도지코인', englishName: 'Dogecoin', mark: 'Ð', color: '#c8aa5f',
    price: 286, change: 3.46, volume: 184200000000, high: 295, low: 271,
  },
  {
    symbol: 'ADA', name: '에이다', englishName: 'Cardano', mark: '⁙', color: '#4c91e9',
    price: 1060, change: -0.84, volume: 82500000000, high: 1088, low: 1031,
  },
  {
    symbol: 'AVAX', name: '아발란체', englishName: 'Avalanche', mark: '▲', color: '#e85c64',
    price: 48850, change: 4.21, volume: 76300000000, high: 49700, low: 45900,
  },
  {
    symbol: 'LINK', name: '체인링크', englishName: 'Chainlink', mark: '⬡', color: '#5685e8',
    price: 24560, change: 2.87, volume: 59400000000, high: 25100, low: 23600,
  },
  {
    symbol: 'DOT', name: '폴카닷', englishName: 'Polkadot', mark: '●', color: '#e46ba5',
    price: 6420, change: -2.13, volume: 42100000000, high: 6720, low: 6280,
  },
  {
    symbol: 'SUI', name: '수이', englishName: 'Sui', mark: '◊', color: '#75b9eb',
    price: 4320, change: 7.24, volume: 36800000000, high: 4410, low: 3950,
  },
];

export function findCoin(symbol: string) {
  return mockCoins.find((coin) => coin.symbol === symbol);
}

export function marketAsset(symbol: string): MarketAsset {
  if (symbol === 'USDT') return { symbol, name: '테더', englishName: 'Tether', mark: '₮', color: '#26a17b' };
  const known = findCoin(symbol);
  if (known) return known;
  return { symbol, name: symbol, englishName: symbol, mark: Array.from(symbol)[0], color: '#537899' };
}

export function matchesCoin(coin: MarketAsset, query: string) {
  const normalized = query.trim().toLowerCase();
  return `${coin.symbol} ${coin.name} ${coin.englishName}`.toLowerCase().includes(normalized);
}

export const chartIntervals = ['1s', '15m', '1H', '4H', '1D', '1W'] as const;
export type ChartInterval = typeof chartIntervals[number];
export interface Candle {
  time: number;
  open: number;
  close: number;
  high: number;
  low: number;
  volume: number;
}

export const intervalMilliseconds: Record<ChartInterval, number> = {
  '1s': 1000, '15m': 900000, '1H': 3600000,
  '4H': 14400000, '1D': 86400000, '1W': 604800000,
};
const MOCK_QUOTE_TIME = Date.parse('2026-11-17T14:00:00+09:00');
const CANDLE_COUNT = 60;

export function createCandles(coin: Coin, interval: ChartInterval): Candle[] {
  const scale = chartIntervals.indexOf(interval) + 1;
  const duration = intervalMilliseconds[interval];
  const weekOrigin = Date.parse('1970-01-05T00:00:00Z');
  const origin = interval === '1W' ? weekOrigin : 0;
  const lastOpenTime = Math.floor((MOCK_QUOTE_TIME - origin) / duration) * duration + origin;
  let previous = coin.price * (1 - 0.025 * scale);
  const candles = Array.from({ length: CANDLE_COUNT }, (_, index) => {
    const wave = Math.sin(index * 1.87 + scale) * 0.003 + Math.cos(index * 0.61) * 0.002;
    const close = previous + coin.price * (wave + 0.00045 * scale);
    const candle = {
      time: lastOpenTime - (CANDLE_COUNT - 1 - index) * duration,
      open: previous,
      close,
      high: Math.max(previous, close) + coin.price * (0.0006 + (index % 4) * 0.0004),
      low: Math.min(previous, close) - coin.price * (0.0007 + (index % 3) * 0.0004),
      volume: 16 + Math.abs(Math.sin(index * 2.3)) * 30 + (index % 9 === 0 ? 24 : 0),
    };
    previous = close;
    return candle;
  });
  const adjustment = coin.price / candles[candles.length - 1].close;
  return candles.map((candle) => ({
    ...candle,
    open: candle.open * adjustment,
    close: candle.close * adjustment,
    high: candle.high * adjustment,
    low: candle.low * adjustment,
  }));
}
