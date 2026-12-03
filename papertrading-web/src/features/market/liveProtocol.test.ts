import test from 'node:test';
import assert from 'node:assert/strict';
import { formatPrice } from '../../shared/format.ts';
import { applyTradeUpdate, currentMarketPrice, matchesSelection, mergeCandles, tickerCoin } from './liveProtocol.ts';
import type { LiveCandle, MarketFrame, Ticker, Trade } from './liveProtocol.ts';

function bar(time: number, volume = 2): LiveCandle {
  return { time, open: 10, high: 12, low: 9, close: 11, volume, samples: 1, complete: true };
}

test('repeated delivery and a correction replace the candle without inflating volume', () => {
  const initial = [bar(1000), bar(2000)];
  assert.deepEqual(mergeCandles(initial, initial), initial);
  assert.deepEqual(mergeCandles(initial, [bar(1000, 3)]), [bar(1000, 3), bar(2000)]);
});

test('out of order delivery is sorted and the live window stays bounded', () => {
  const candles = Array.from({ length: 301 }, (_, index) => bar(index * 1000)).reverse();
  const merged = mergeCandles([], candles);
  assert.equal(merged.length, 300);
  assert.equal(merged[0].time, 1000);
  assert.equal(merged.at(-1)?.time, 300000);
});

test('loading sparse history keeps the latest revision received while the request was in flight', () => {
  const live = [bar(8000, 3), bar(9000)];
  const page = [bar(1000), bar(8000)];
  assert.deepEqual(mergeCandles(page, live), [bar(1000), ...live]);
  assert.deepEqual(mergeCandles([], live), live);
});

test('late messages from a previous currency or interval are rejected', () => {
  const frame = { symbol: 'BTCUSDT', currency: 'KRW', interval: '1s' } as MarketFrame;
  assert.equal(matchesSelection(frame, { symbol: 'BTCUSDT', currency: 'USDT', interval: '1s' }), false);
  assert.equal(matchesSelection(frame, { symbol: 'BTCUSDT', currency: 'KRW', interval: '1H' }), false);
  assert.equal(matchesSelection(frame, { symbol: 'BTCUSDT', currency: 'KRW', interval: '1s' }), true);
});

function ticker(price: number, time: number): Ticker {
  return { symbol: 'BTCUSDT', price, time, high: 120, low: 80, volume: 1000, change: 1 };
}

function trade(price: number, time: number): Trade {
  return { id: '101', price, time, quantity: 1, side: 'BUY' };
}

test('current price uses the latest execution even when a lagging ticker has a later event time', () => {
  const frame = { ticker: ticker(100, 2500), trades: [trade(105, 2000), { ...trade(99, 2000), id: '100' }] };
  assert.deepEqual(currentMarketPrice(frame), { price: 105, time: 2000 });
});

test('current price falls back to ticker only until a trade is available', () => {
  assert.deepEqual(currentMarketPrice({ ticker: ticker(100, 1000), trades: [] }), { price: 100, time: 1000 });
  assert.equal(currentMarketPrice({ ticker: null, trades: [] }), null);
  assert.equal(currentMarketPrice(null), null);
});

test('each frame updates current price without waiting for ticker or candle changes', () => {
  const staleTicker = ticker(100, 1000);
  const before = currentMarketPrice({ ticker: staleTicker, trades: [trade(101, 2000)] });
  const after = currentMarketPrice({ ticker: staleTicker, trades: [trade(102, 2100)] });
  assert.equal(before?.price, 101);
  assert.equal(after?.price, 102);
});

test('KRW prices use the frame conversion and update when the rate changes without a new trade', () => {
  const usdt = trade(100, 2000);
  const before = currentMarketPrice({ ticker: null, trades: [{ ...usdt, price: 140000 }] });
  const after = currentMarketPrice({ ticker: null, trades: [{ ...usdt, price: 141000 }] });
  assert.deepEqual(before, { price: 140000, time: 2000 });
  assert.deepEqual(after, { price: 141000, time: 2000 });
});

test('an exchange ticker outside the demo list retains its symbol and actual quote', () => {
  const coin = tickerCoin({ ...ticker(0.25, 1000), symbol: '币安人生USDT' });
  assert.equal(coin.symbol, '币安人生');
  assert.equal(coin.name, '바이낸스 라이프');
  assert.equal(coin.price, 0.25);
});

test('small changes above one USDT or one won stay visible in market rows', () => {
  assert.notEqual(formatPrice(1.0001), formatPrice(1.0002));
  assert.notEqual(formatPrice(12.01, 'KRW'), formatPrice(12.02, 'KRW'));
});

test('each compact trade frame updates the price, chart and recent executions together', () => {
  const previous = { symbol: 'BTCUSDT', interval: '15m', currency: 'USDT',
    candles: [bar(0)], trades: [trade(10, 20)] } as MarketFrame;
  const nextTrade = { ...trade(12, 22), id: '102' };
  const candle = { ...bar(0, 3), close: 12, complete: false };
  const next = applyTradeUpdate(previous, { ...previous, trade: nextTrade, candle });
  assert.deepEqual(next.candles, [candle]);
  assert.equal(currentMarketPrice(next)?.price, candle.close);
  assert.deepEqual(next.trades.map(row => row.id), ['102', '101']);
  assert.equal(previous.candles[0].volume, 2);
});
