import type { Candle, ChartInterval } from './market';

export type Currency = 'USDT' | 'KRW';
export interface LiveCandle extends Candle { samples: number; complete: boolean }
export interface Ticker {
  symbol: string; price: number; high: number; low: number;
  volume: number; change: number; time: number;
}
export interface Rate { time: number; price: number; receivedAt: number }
export interface Level { price: number; quantity: number }
export interface Book { bids: Level[]; asks: Level[]; time: number }
export interface Trade { id: string; price: number; quantity: number; time: number; side: 'BUY' | 'SELL' }
export interface MarketStatus {
  binance: boolean; upbit: boolean; enabled: boolean; storageHealthy: boolean;
  pendingLive: number; pendingHistory: number;
}
export interface MarketOverviewFrame { tickers: Ticker[]; rate: Rate | null; status: MarketStatus }
export interface MarketFrame {
  symbol: string; currency: Currency; interval: ChartInterval; candles: LiveCandle[];
  ticker: Ticker | null; book: Book | null; trades: Trade[];
  rate: Rate | null; status: MarketStatus; cutoff: number;
}
export interface CandlePage { candles: LiveCandle[]; before: number | null; cutoff: number }

export function mergeCandles(previous: LiveCandle[], incoming: LiveCandle[]) {
  if (incoming.length === 0) return previous;
  const byTime = new Map(previous.map((bar) => [bar.time, bar]));
  incoming.forEach((bar) => byTime.set(bar.time, bar));
  return [...byTime.values()].sort((a, b) => a.time - b.time).slice(-300);
}

export function matchesSelection(frame: MarketFrame, selection: {
  symbol: string; currency: Currency; interval: ChartInterval;
}) {
  return frame.symbol === selection.symbol && frame.currency === selection.currency
    && frame.interval === selection.interval;
}
