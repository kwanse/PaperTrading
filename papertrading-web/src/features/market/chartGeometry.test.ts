import test from 'node:test';
import assert from 'node:assert/strict';
import { chartIntervals, intervalMilliseconds } from './market.ts';
import type { Candle, ChartInterval } from './market.ts';
import {
  chartLayout, chartRegion, createTimeScale, formatAxisTicks, formatCandleTime, getCandleX, getChartCursor,
  getChartPriceMarker,
  getPriceRange, getPriceY, getTimeTicks, getViewportBounds, panPriceRange, priceMarkerPosition,
  splitCandleSegments, viewportDefaults, visibleCandles, zoomPriceRange, zoomTimeScale,
} from './chartGeometry.ts';

// A Monday UTC boundary also exercises weekly alignment in KST.
const latestTime = Date.parse('2026-11-23T00:00:00Z');

test('the first tick and each new KST year show the year, even when the viewport moves', () => {
  const midnight = Date.parse('2025-12-31T15:00:00Z');
  const times = [midnight - 1000, midnight, midnight + 86400000];
  for (const interval of chartIntervals) {
    const ticks = formatAxisTicks(times, interval);
    assert.deepEqual(ticks.map(tick => tick.date), ['’25 12-31', '’26 01-01', '01-02']);
    assert.equal(formatAxisTicks(times.slice(-1), interval)[0].date, '’26 01-02');
  }
  assert.equal(formatCandleTime(midnight), '2026-01-01 00:00:00 KST');
  assert.equal(formatAxisTicks(times, '1D')[0].clock, null);
});

test('later intraday ticks on the same KST day show only the time', () => {
  const first = Date.parse('2026-11-24T00:00:00+09:00');
  const next = first + 1000;
  assert.deepEqual(formatAxisTicks([first, next], '1s'), [
    { time: first, date: '’26 11-24', clock: '00:00:00' },
    { time: next, date: null, clock: '00:00:01' },
  ]);
  assert.equal(formatAxisTicks([first], '1H')[0].clock, '00:00');
});

function bar(time: number): Candle {
  return { time, open: 100, high: 110, low: 90, close: 105, volume: 2 };
}

function series(count: number, interval: ChartInterval) {
  const duration = intervalMilliseconds[interval];
  return Array.from({ length: count }, (_, index) => bar(latestTime - (count - 1 - index) * duration));
}

function latestScale(candles: Candle[], interval: ChartInterval, slots = viewportDefaults.slots) {
  const { maximum } = getViewportBounds(candles, { interval, slots });
  return createTimeScale({ interval, slots, end: maximum });
}

function assertClose(actual: number, expected: number) {
  assert.ok(Math.abs(actual - expected) < 1e-6, `${actual} should be close to ${expected}`);
}

for (const interval of chartIntervals) {
  test(`${interval}: two bars and 300 bars keep the same width and right alignment`, () => {
    const sparse = series(2, interval);
    const dense = series(300, interval);
    const sparseScale = latestScale(sparse, interval);
    const denseScale = latestScale(dense, interval);
    const previousTime = sparse[0].time;
    const sparseSpacing = getCandleX(latestTime, sparseScale) - getCandleX(previousTime, sparseScale);
    const denseSpacing = getCandleX(latestTime, denseScale) - getCandleX(previousTime, denseScale);

    assertClose(sparseSpacing, denseSpacing);
    assert.ok(sparseSpacing > 7 && sparseSpacing < 10);
    assert.equal(getCandleX(latestTime, sparseScale), getCandleX(latestTime, denseScale));
    assert.ok(getCandleX(previousTime, sparseScale) > chartLayout.plotWidth * 0.8);
    assert.equal(visibleCandles(sparse, sparseScale).length, 2);
    assert.ok(visibleCandles(dense, denseScale).length < 100);
  });
}

test('an uncollected hour occupies four 15-minute slots and the cursor identifies the gap', () => {
  const duration = intervalMilliseconds['15m'];
  const candles = [bar(latestTime - duration * 4), bar(latestTime)];
  const scale = latestScale(candles, '15m');
  const gapTime = latestTime - duration * 2;
  const x = getCandleX(gapTime, scale);
  const cursor = getChartCursor({ x, y: 100 }, { scale, range: getPriceRange(candles) });

  assertClose(getCandleX(latestTime, scale) - getCandleX(candles[0].time, scale), scale.spacing * 4);
  assert.equal(cursor?.time, gapTime);
  assert.equal(candles.find((candle) => candle.time === cursor?.time), undefined);
  assert.deepEqual(visibleCandles(candles, scale), candles);
});

test('line segments stop at gaps instead of connecting prices across missing periods', () => {
  const duration = intervalMilliseconds['1H'];
  const candles = [0, 1, 4, 5, 9].map((hour) => bar(latestTime + hour * duration));
  assert.deepEqual(splitCandleSegments(candles, '1H'), [
    candles.slice(0, 2), candles.slice(2, 4), candles.slice(4),
  ]);
  assert.deepEqual(splitCandleSegments([], '1H'), []);
});

test('prices outside the visible window do not compress the visible price range', () => {
  const candles = series(300, '1s');
  candles[0] = { ...candles[0], high: 1000000, low: 1 };
  const visible = visibleCandles(candles, latestScale(candles, '1s'));
  const range = getPriceRange(visible);
  assert.ok(range.maximum < 120);
  assert.ok(range.minimum > 80);
});

test('moving into an unrecovered multi-day gap produces an empty window, not invented candles', () => {
  const candles = [bar(Date.parse('2026-11-01T00:00:00Z')), bar(latestTime)];
  const scale = createTimeScale({ interval: '1H', slots: 80, end: Date.parse('2026-11-12T00:00:00Z') });
  assert.deepEqual(visibleCandles(candles, scale), []);
  assert.equal(getTimeTicks(scale).at(-1), scale.end);
});

test('pan boundaries allow the oldest loaded candle to appear without leaving the dataset behind', () => {
  const candles = series(300, '1H');
  const options = { interval: '1H' as const, slots: 80 };
  const bounds = getViewportBounds(candles, options);
  const oldestScale = createTimeScale({ ...options, end: bounds.minimum });
  assert.equal(oldestScale.start, candles[0].time);
  assertClose(getCandleX(candles[0].time, oldestScale), chartLayout.candleInset);
  assert.ok(bounds.maximum > latestTime);

  const sparseBounds = getViewportBounds(series(2, '1H'), options);
  assert.equal(sparseBounds.minimum, sparseBounds.maximum);
});

test('zoom is bounded and keeps the selected weekly timestamps on Monday boundaries', () => {
  const candles = series(100, '1W');
  for (const slots of [1, 10, 80, 500, 1000]) {
    const scale = createTimeScale({ interval: '1W', slots, end: latestTime });
    assert.ok(scale.slots >= 10 && scale.slots <= 500);
    const x = getCandleX(latestTime, scale);
    const cursor = getChartCursor({ x, y: 100 }, { scale, range: getPriceRange(candles) });
    assert.equal(cursor?.time, latestTime);
  }
  assert.equal(formatCandleTime(latestTime), '2026-11-23 09:00:00 KST');
});

test('following a new candle moves the previous candle one slot instead of rescaling the chart', () => {
  const candles = series(300, '1s');
  const before = latestScale(candles, '1s');
  const after = latestScale([...candles.slice(1), bar(latestTime + 1000)], '1s');
  assertClose(getCandleX(latestTime, before) - getCandleX(latestTime, after), before.spacing);
  assertClose(before.spacing, after.spacing);
});

test('empty and flat-price data stay finite and cursors outside the price plot are ignored', () => {
  const scale = latestScale([], '1s');
  const range = getPriceRange([]);
  assert.ok(Number.isFinite(getCandleX(0, scale)));
  assert.ok(Number.isFinite(getPriceY(10, { minimum: 10, maximum: 10 })));
  for (const point of [{ x: -1, y: 100 }, { x: 700, y: 100 }, { x: 100, y: 0 }, { x: 100, y: 300 }]) {
    assert.equal(getChartCursor(point, { range, scale }), null);
  }
});

test('the live marker follows trade prices while cached candle OHLC and volume remain unchanged', () => {
  const candles = series(80, '1s');
  const saved = structuredClone(candles);
  const before = getChartPriceMarker(candles, { latestTime, currentPrice: 106 });
  const after = getChartPriceMarker(candles, { latestTime, currentPrice: 108 });
  assert.deepEqual(before, { price: 106, kind: 'current' });
  assert.deepEqual(after, { price: 108, kind: 'current' });
  assert.deepEqual(candles, saved);
});

test('current price spikes stay visible on the price axis before the next candle arrives', () => {
  const candles = [bar(latestTime)];
  for (const price of [50, 200]) {
    const range = getPriceRange(candles, price);
    const y = getPriceY(price, range);
    assert.ok(y > chartLayout.plotTop);
    assert.ok(y < chartLayout.plotTop + chartLayout.plotHeight);
    assert.ok(range.minimum < candles[0].low && range.maximum > candles[0].high);
  }
});

test('history pages and older viewports label the visible close instead of showing a live price', () => {
  const candles = series(300, '1H');
  assert.deepEqual(getChartPriceMarker(candles, { latestTime }), { price: 105, kind: 'close' });
  assert.deepEqual(getChartPriceMarker(candles.slice(0, 80), { latestTime, currentPrice: 200 }), {
    price: 105, kind: 'close',
  });
});

test('missing live quotes do not silently turn a cached candle close into a current price', () => {
  assert.equal(getChartPriceMarker([bar(latestTime)], { latestTime, currentPrice: null }), null);
  assert.equal(getChartPriceMarker([], { latestTime, currentPrice: 200 }), null);
});

test('time zoom keeps the candle beneath the pointer within half a slot for every interval', () => {
  for (const interval of chartIntervals) {
    const scale = latestScale(series(300, interval), interval);
    const anchorTime = scale.start + 25 * scale.duration;
    const anchorX = getCandleX(anchorTime, scale);
    for (const factor of [0.5, 2]) {
      const next = createTimeScale({ interval, ...zoomTimeScale(scale, { factor, anchorX }) });
      assert.ok(Math.abs(getCandleX(anchorTime, next) - anchorX) <= next.spacing / 2 + 1e-6);
      assert.equal(Math.abs((next.end - scale.end) % scale.duration), 0);
    }
  }
});

test('time axis zoom can show all 300 loaded candles without exceeding the zoom limits', () => {
  const candles = series(300, '1H');
  const scale = latestScale(candles, '1H');
  const anchorX = chartLayout.plotWidth - chartLayout.candleInset;
  const expanded = createTimeScale({ interval: '1H', ...zoomTimeScale(scale, { factor: 100, anchorX }) });
  const narrowed = createTimeScale({ interval: '1H', ...zoomTimeScale(scale, { factor: 0.01, anchorX }) });
  assert.equal(expanded.slots, 500);
  assert.equal(narrowed.slots, 10);
  assert.equal(expanded.end, scale.end);
  assert.equal(narrowed.end, scale.end);
  assert.equal(visibleCandles(candles, expanded).length, 300);
});

test('small trackpad wheel movements still change the time range', () => {
  const scale = latestScale(series(300, '1s'), '1s');
  const anchorX = chartLayout.plotWidth / 2;
  assert.ok(zoomTimeScale(scale, { factor: 0.999, anchorX }).slots < scale.slots);
  assert.ok(zoomTimeScale(scale, { factor: 1.001, anchorX }).slots > scale.slots);
  assert.equal(zoomTimeScale(scale, { factor: 1, anchorX }).slots, scale.slots);
});

test('price zoom narrows and widens the range while preserving the price under the pointer', () => {
  const range = { minimum: 80, maximum: 120 };
  const anchorY = getPriceY(110, range);
  const narrowed = zoomPriceRange(range, { factor: 0.5, anchorY });
  const expanded = zoomPriceRange(range, { factor: 2, anchorY });
  assertClose(narrowed.maximum - narrowed.minimum, 20);
  assertClose(expanded.maximum - expanded.minimum, 80);
  assertClose(getPriceY(110, narrowed), anchorY);
  assertClose(getPriceY(110, expanded), anchorY);
  assert.deepEqual(range, { minimum: 80, maximum: 120 });
});

test('price panning moves a candle with the pointer without changing scale', () => {
  const range = { minimum: 80, maximum: 120 };
  const moved = panPriceRange(range, 40);
  assertClose(moved.maximum - moved.minimum, 40);
  assertClose(getPriceY(100, moved) - getPriceY(100, range), 40);
  assert.deepEqual(range, { minimum: 80, maximum: 120 });
});

test('extreme price zoom remains finite and nonzero for KRW and very small USDT prices', () => {
  const anchorY = chartLayout.plotTop + chartLayout.plotHeight / 2;
  for (const original of [{ minimum: 99999999, maximum: 100000001 }, { minimum: 1e-8, maximum: 2e-8 }]) {
    for (const factor of [1e-100, 1e100]) {
      const range = zoomPriceRange(original, { factor, anchorY });
      assert.ok(Number.isFinite(range.minimum) && Number.isFinite(range.maximum));
      assert.ok(range.maximum > range.minimum);
    }
  }
});

test('current prices outside a manual range retain their values and indicate the correct edge', () => {
  const range = { minimum: 80, maximum: 120 };
  assert.deepEqual(priceMarkerPosition(130, range), { y: chartLayout.plotTop, outside: 'above' });
  assert.deepEqual(priceMarkerPosition(70, range), {
    y: chartLayout.plotTop + chartLayout.plotHeight, outside: 'below',
  });
  assert.equal(priceMarkerPosition(100, range).outside, null);
  assert.deepEqual(range, { minimum: 80, maximum: 120 });
  assert.equal(getChartPriceMarker([bar(latestTime)], { latestTime, currentPrice: 130 })?.price, 130);
});

test('crosshair reads the manually zoomed price range without changing its timestamp', () => {
  const scale = latestScale(series(80, '1H'), '1H');
  const range = zoomPriceRange({ minimum: 80, maximum: 120 }, { factor: 0.5, anchorY: 100 });
  const point = { x: getCandleX(latestTime, scale), y: getPriceY(110, range) };
  const cursor = getChartCursor(point, { scale, range });
  assert.ok(cursor);
  assert.equal(cursor.time, latestTime);
  assertClose(cursor.price, 110);
});

test('time and price axes have separate hit areas from the draggable plot', () => {
  assert.equal(chartRegion({ x: 100, y: 100 }), 'plot');
  assert.equal(chartRegion({ x: 700, y: 100 }), 'price');
  assert.equal(chartRegion({ x: 100, y: 330 }), 'time');
  assert.equal(chartRegion({ x: 700, y: 330 }), null);
  assert.equal(chartRegion({ x: 800, y: 100 }), null);
  assert.equal(chartRegion({ x: 100, y: 400 }), null);
});

test('auto fit, manual zoom and pan stop at zero without collapsing the price axis', () => {
  const penny = { ...bar(latestTime), open: 1e-10, close: 1e-10, high: 2e-10, low: 1e-10 };
  const auto = getPriceRange([penny]);
  assert.equal(auto.minimum, 0);
  assert.ok(auto.maximum > penny.high);

  const zoomed = zoomPriceRange({ minimum: 1, maximum: 3 }, { factor: 10, anchorY: chartLayout.plotTop });
  assert.deepEqual(zoomed, { minimum: 0, maximum: 20 });
  const panned = panPriceRange({ minimum: 1, maximum: 3 }, -10 * chartLayout.plotHeight);
  assert.deepEqual(panned, { minimum: 0, maximum: 2 });
  const scale = latestScale([penny], '1s');
  const bottom = { x: chartLayout.candleInset, y: chartLayout.plotTop + chartLayout.plotHeight };
  for (const range of [auto, zoomed, panned]) {
    assert.equal(getChartCursor(bottom, { scale, range })?.price, 0);
  }
});
