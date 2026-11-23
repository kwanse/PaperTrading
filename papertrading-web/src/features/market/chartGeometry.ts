import type { ChartInterval } from './market';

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
export interface ChartCursor { index: number; x: number; y: number; price: number }
interface ChartPoint { x: number; y: number }

export function getCandleX(index: number, candleCount: number) {
  if (candleCount <= 1) return chartLayout.plotWidth / 2;
  const width = chartLayout.plotWidth - chartLayout.candleInset * 2;
  return chartLayout.candleInset + index * width / (candleCount - 1);
}

export function getPriceY(price: number, range: PriceRange) {
  if (range.maximum === range.minimum) return chartLayout.plotTop + chartLayout.plotHeight / 2;
  const fraction = (range.maximum - price) / (range.maximum - range.minimum);
  return chartLayout.plotTop + fraction * chartLayout.plotHeight;
}

export function getChartCursor(point: ChartPoint, options: { range: PriceRange; candleCount: number }) {
  const { plotWidth, plotTop, plotHeight, candleInset } = chartLayout;
  const { range, candleCount } = options;
  if (candleCount === 0) return null;
  if (point.x < 0 || point.x > plotWidth || point.y < plotTop || point.y > plotTop + plotHeight) return null;
  const position = (point.x - candleInset) / (plotWidth - candleInset * 2);
  const index = Math.max(0, Math.min(candleCount - 1, Math.round(position * (candleCount - 1))));
  const price = range.maximum - (point.y - plotTop) / plotHeight * (range.maximum - range.minimum);
  return { index, x: getCandleX(index, candleCount), y: point.y, price };
}

const candleDateFormatter = new Intl.DateTimeFormat('sv-SE', {
  timeZone: 'Asia/Seoul', year: 'numeric', month: '2-digit', day: '2-digit',
  hour: '2-digit', minute: '2-digit', second: '2-digit', hourCycle: 'h23',
});
const axisTimeFormatter = new Intl.DateTimeFormat('en-GB', {
  timeZone: 'Asia/Seoul', hour: '2-digit', minute: '2-digit', hourCycle: 'h23',
});
const axisDateFormatter = new Intl.DateTimeFormat('en-US', {
  timeZone: 'Asia/Seoul', month: '2-digit', day: '2-digit',
});

export function formatCandleTime(time: number) {
  return `${candleDateFormatter.format(time)} KST`;
}

export function formatAxisTime(time: number, interval: ChartInterval) {
  if (interval === '1s') return new Date(time).toLocaleTimeString('en-GB', { timeZone: 'Asia/Seoul' });
  const formatter = interval === '15m' || interval === '1H' ? axisTimeFormatter : axisDateFormatter;
  return formatter.format(time);
}
