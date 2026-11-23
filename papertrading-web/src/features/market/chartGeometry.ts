import { intervalMilliseconds } from './market.ts';
import type { Candle, ChartInterval } from './market';

export const chartLayout = {
  width: 760,
  height: 348,
  plotWidth: 660,
  plotHeight: 245,
  plotTop: 20,
  candleInset: 12,
  volumeBottom: 311,
  timeAxisY: 332,
};

export interface PriceRange { minimum: number; maximum: number }
export interface ChartPriceMarker { price: number; kind: 'current' | 'close' }
export interface ChartCursor { time: number; x: number; y: number; price: number }
export interface ChartPoint { x: number; y: number }
export type ChartRegion = 'plot' | 'time' | 'price';
export interface TimeScale {
  start: number;
  end: number;
  duration: number;
  slots: number;
  spacing: number;
}

export const viewportDefaults = { slots: 80, minimumSlots: 10, maximumSlots: 500, rightPadding: 3 };

export function chartRegion(point: ChartPoint): ChartRegion | null {
  if (point.x < 0 || point.x > chartLayout.width || point.y < chartLayout.plotTop) return null;
  if (point.x > chartLayout.plotWidth) {
    return point.y <= chartLayout.plotTop + chartLayout.plotHeight ? 'price' : null;
  }
  if (point.y > chartLayout.height) return null;
  return point.y > chartLayout.volumeBottom ? 'time' : 'plot';
}

export function createTimeScale(options: { interval: ChartInterval; end: number; slots: number }): TimeScale {
  const slots = Math.max(viewportDefaults.minimumSlots, Math.min(viewportDefaults.maximumSlots, options.slots));
  const duration = intervalMilliseconds[options.interval];
  return {
    start: options.end - (slots - 1) * duration,
    end: options.end,
    duration,
    slots,
    spacing: (chartLayout.plotWidth - chartLayout.candleInset * 2) / (slots - 1),
  };
}

export function getViewportBounds(candles: Candle[], options: { interval: ChartInterval; slots: number }) {
  const duration = intervalMilliseconds[options.interval];
  const first = candles[0]?.time ?? 0;
  const last = candles.at(-1)?.time ?? 0;
  const maximum = last + viewportDefaults.rightPadding * duration;
  const minimum = Math.min(maximum, first + (options.slots - 1) * duration);
  return { minimum, maximum };
}

export function zoomTimeScale(scale: TimeScale, options: { factor: number; anchorX: number }) {
  const rounded = Math.round(scale.slots * options.factor);
  const requested = rounded === scale.slots ? scale.slots + Math.sign(options.factor - 1) : rounded;
  const slots = Math.max(viewportDefaults.minimumSlots,
    Math.min(viewportDefaults.maximumSlots, requested));
  const fraction = Math.max(0, Math.min(1,
    (options.anchorX - chartLayout.candleInset) / (chartLayout.plotWidth - chartLayout.candleInset * 2)));
  const end = scale.end + Math.round((slots - scale.slots) * (1 - fraction)) * scale.duration;
  return { slots, end };
}

export function zoomPriceRange(range: PriceRange, options: { factor: number; anchorY: number }): PriceRange {
  const fraction = Math.max(0, Math.min(1, (options.anchorY - chartLayout.plotTop) / chartLayout.plotHeight));
  const span = range.maximum - range.minimum;
  const anchor = range.maximum - fraction * span;
  const minimumSpan = Math.max(Math.abs(anchor) * 1e-9, 1e-12);
  const maximumSpan = Math.max(Math.abs(anchor) * 10000, 1);
  const nextSpan = Math.max(minimumSpan, Math.min(maximumSpan, span * options.factor));
  const maximum = anchor + fraction * nextSpan;
  return { minimum: maximum - nextSpan, maximum };
}

export function panPriceRange(range: PriceRange, distance: number): PriceRange {
  const offset = distance / chartLayout.plotHeight * (range.maximum - range.minimum);
  return { minimum: range.minimum + offset, maximum: range.maximum + offset };
}

export function priceMarkerPosition(price: number, range: PriceRange) {
  let outside: 'above' | 'below' | null = null;
  if (price > range.maximum) outside = 'above';
  if (price < range.minimum) outside = 'below';
  const y = Math.max(chartLayout.plotTop,
    Math.min(chartLayout.plotTop + chartLayout.plotHeight, getPriceY(price, range)));
  return { y, outside };
}

export function getCandleX(time: number, scale: TimeScale) {
  return chartLayout.candleInset + (time - scale.start) / scale.duration * scale.spacing;
}

export function visibleCandles(candles: Candle[], scale: TimeScale) {
  return candles.filter((bar) => bar.time >= scale.start && bar.time <= scale.end);
}

export function getChartPriceMarker(candles: Candle[], options: {
  latestTime: number | undefined; currentPrice?: number | null;
}): ChartPriceMarker | null {
  const lastVisible = candles.at(-1);
  if (!lastVisible) return null;
  if (lastVisible.time !== options.latestTime || options.currentPrice === undefined) {
    return { price: lastVisible.close, kind: 'close' };
  }
  return options.currentPrice === null ? null : { price: options.currentPrice, kind: 'current' };
}

export function getPriceRange(candles: Candle[], markerPrice?: number): PriceRange {
  if (candles.length === 0) return { minimum: 0, maximum: 1 };
  const high = Math.max(markerPrice ?? -Infinity, ...candles.map((bar) => bar.high));
  const low = Math.min(markerPrice ?? Infinity, ...candles.map((bar) => bar.low));
  const padding = Math.max((high - low) * 0.1, high * 0.0001, 1e-8);
  return { maximum: high + padding, minimum: low - padding };
}

export function splitCandleSegments(candles: Candle[], interval: ChartInterval) {
  const segments: Candle[][] = [];
  candles.forEach((bar, index) => {
    if (index === 0 || bar.time - candles[index - 1].time !== intervalMilliseconds[interval]) {
      segments.push([]);
    }
    segments[segments.length - 1].push(bar);
  });
  return segments;
}

export function getTimeTicks(scale: TimeScale) {
  return Array.from({ length: 5 }, (_, step) =>
    scale.start + Math.round((scale.slots - 1) * step / 4) * scale.duration);
}

export function getPriceY(price: number, range: PriceRange) {
  if (range.maximum === range.minimum) return chartLayout.plotTop + chartLayout.plotHeight / 2;
  const fraction = (range.maximum - price) / (range.maximum - range.minimum);
  return chartLayout.plotTop + fraction * chartLayout.plotHeight;
}

export function getChartCursor(point: ChartPoint, options: { range: PriceRange; scale: TimeScale }) {
  const { plotWidth, plotTop, plotHeight, candleInset } = chartLayout;
  const { range, scale } = options;
  if (point.x < 0 || point.x > plotWidth || point.y < plotTop || point.y > plotTop + plotHeight) return null;
  const slot = Math.max(0, Math.min(scale.slots - 1, Math.round((point.x - candleInset) / scale.spacing)));
  const time = scale.start + slot * scale.duration;
  const price = range.maximum - (point.y - plotTop) / plotHeight * (range.maximum - range.minimum);
  return { time, x: getCandleX(time, scale), y: point.y, price };
}

const candleDateFormatter = new Intl.DateTimeFormat('sv-SE', {
  timeZone: 'Asia/Seoul', year: 'numeric', month: '2-digit', day: '2-digit',
  hour: '2-digit', minute: '2-digit', second: '2-digit', hourCycle: 'h23',
});
const axisTimeFormatter = new Intl.DateTimeFormat('en-GB', {
  timeZone: 'Asia/Seoul', month: '2-digit', day: '2-digit',
  hour: '2-digit', minute: '2-digit', hourCycle: 'h23',
});
const axisDateFormatter = new Intl.DateTimeFormat('sv-SE', {
  timeZone: 'Asia/Seoul', year: '2-digit', month: '2-digit', day: '2-digit',
});

export function formatCandleTime(time: number) {
  return `${candleDateFormatter.format(time)} KST`;
}

export function formatAxisTime(time: number, interval: ChartInterval) {
  if (interval === '1s') return new Date(time).toLocaleTimeString('en-GB', { timeZone: 'Asia/Seoul' });
  const formatter = interval === '1D' || interval === '1W' ? axisDateFormatter : axisTimeFormatter;
  return formatter.format(time);
}
