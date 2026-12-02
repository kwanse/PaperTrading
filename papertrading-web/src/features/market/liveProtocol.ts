import { marketAsset } from './market.ts';
import type { Candle, ChartInterval, Coin } from './market';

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
export interface CurrentPrice { price: number; time: number }
export interface MarketStatus {
  binance: boolean; upbit: boolean; enabled: boolean; storageHealthy: boolean;
  pendingLive: number; pendingHistory: number;
}
export interface MarketOverviewFrame { symbols: string[]; tickers: Ticker[]; rate: Rate | null; status: MarketStatus }
export interface MarketFrame {
  symbol: string; currency: Currency; interval: ChartInterval; candles: LiveCandle[];
  ticker: Ticker | null; book: Book | null; trades: Trade[];
  rate: Rate | null; status: MarketStatus; cutoff: number;
}
export type MarketSelection = Pick<MarketFrame, 'symbol' | 'currency' | 'interval'>;
export interface TradeUpdate extends MarketSelection { trade: Trade; candle: LiveCandle }
export type DetailMessage =
  | { type: 'snapshot' | 'update'; sequence: number; payload: MarketFrame }
  | { type: 'trade'; sequence: number; payload: TradeUpdate };

export interface CandlePage { candles: LiveCandle[]; before: number | null; cutoff: number }

export function assetForPair(pair: string) {
  return marketAsset(pair.slice(0, -'USDT'.length));
}

export function tickerCoin(ticker: Ticker): Coin {
  return { ...assetForPair(ticker.symbol), price: ticker.price, high: ticker.high, low: ticker.low,
    volume: ticker.volume, change: ticker.change };
}

export function currentMarketPrice(frame: Pick<MarketFrame, 'trades' | 'ticker'> | null): CurrentPrice | null {
  if (!frame) return null;
  // Trades are ordered by descending exchange trade ID. Ticker time is an event time,
  // so comparing it with trade execution time would let a delayed ticker replace a newer trade.
  const quote = frame.trades[0] ?? frame.ticker;
  return quote ? { price: quote.price, time: quote.time } : null;
}

export function mergeCandles(previous: LiveCandle[], incoming: LiveCandle[]) {
  if (incoming.length === 0) return previous;
  if (incoming.length === 1 && previous.at(-1)?.time === incoming[0].time) {
    return [...previous.slice(0, -1), incoming[0]];
  }
  const byTime = new Map(previous.map((bar) => [bar.time, bar]));
  incoming.forEach((bar) => byTime.set(bar.time, bar));
  return [...byTime.values()].sort((a, b) => a.time - b.time).slice(-300);
}

export function applyTradeUpdate(frame: MarketFrame, update: TradeUpdate): MarketFrame {
  return { ...frame, candles: mergeCandles(frame.candles, [update.candle]),
    trades: [update.trade, ...frame.trades.slice(0, 99)] };
}

export function matchesSelection(frame: MarketSelection, selection: MarketSelection) {
  return frame.symbol === selection.symbol && frame.currency === selection.currency
    && frame.interval === selection.interval;
}
