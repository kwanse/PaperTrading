import test from 'node:test';
import assert from 'node:assert/strict';
import { matchesSelection, mergeCandles } from './liveProtocol.ts';
import type { LiveCandle, MarketFrame } from './liveProtocol.ts';
import { getCandleX, getChartCursor, getPriceY } from './chartGeometry.ts';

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

test('late messages from a previous currency or interval are rejected', () => {
  const frame = { symbol: 'BTCUSDT', currency: 'KRW', interval: '1s' } as MarketFrame;
  assert.equal(matchesSelection(frame, { symbol: 'BTCUSDT', currency: 'USDT', interval: '1s' }), false);
  assert.equal(matchesSelection(frame, { symbol: 'BTCUSDT', currency: 'KRW', interval: '1H' }), false);
  assert.equal(matchesSelection(frame, { symbol: 'BTCUSDT', currency: 'KRW', interval: '1s' }), true);
});

test('empty and single-price charts never produce invalid coordinates', () => {
  assert.ok(Number.isFinite(getCandleX(0, 1)));
  assert.ok(Number.isFinite(getPriceY(10, { minimum: 10, maximum: 10 })));
  assert.equal(getChartCursor({ x: 100, y: 100 }, { range: { minimum: 10, maximum: 10 }, candleCount: 0 }), null);
});
