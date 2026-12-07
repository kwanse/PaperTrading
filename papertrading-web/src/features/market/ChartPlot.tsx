import { useEffect, useId, useRef } from 'react';
import type { SVGAttributes } from 'react';
import type { Candle, ChartInterval } from './market';
import type { Currency } from './liveProtocol';
import {
  chartLayout, formatAxisTicks, getCandleX, getPriceY, getTimeTicks, priceMarkerPosition, splitCandleSegments,
} from './chartGeometry';
import type { ChartCursor, ChartPriceMarker, ChartRegion, PriceRange, TimeScale } from './chartGeometry';
import { ChartCrosshair } from './ChartCrosshair';
import { formatPrice } from '../../shared/format';

interface Props {
  candles: Candle[];
  scale: TimeScale;
  range: PriceRange;
  marker: ChartPriceMarker | null;
  cursor: ChartCursor | null;
  interval: ChartInterval;
  currency: Currency;
  chartType: 'candles' | 'line';
  dragging: ChartRegion | null;
  onWheel: (event: WheelEvent) => void;
  interaction: SVGAttributes<SVGSVGElement>;
}

const { width, height, plotWidth, plotTop, plotHeight, timeAxisY, volumeBottom } = chartLayout;

export function ChartPlot(props: Props) {
  const { candles, scale, range, marker, cursor, interval, currency, chartType } = props;
  const gradientId = useId();
  const priceClipId = useId();
  const svg = useRef<SVGSVGElement>(null);
  useEffect(() => {
    const element = svg.current;
    if (!element) return;
    // A non-passive listener keeps chart zoom from also scrolling the page.
    element.addEventListener('wheel', props.onWheel, { passive: false });
    return () => element.removeEventListener('wheel', props.onWheel);
  }, [props.onWheel]);
  const latest = candles.at(-1);
  const description = latest
    ? `${interval}봉, 보이는 마지막 종가 ${formatPrice(latest.close, currency)} ${currency}`
    : `${interval}봉, 이 시간 구간에 수집된 캔들이 없습니다`;

  const dragClass = props.dragging ? `is-dragging is-dragging-${props.dragging}` : '';
  return <svg ref={svg} className={`candle-canvas ${dragClass}`}
    viewBox={`0 0 ${width} ${height}`} role="img" aria-label={description} {...props.interaction}>
    <defs><linearGradient id={gradientId} x1="0" y1="0" x2="0" y2="1">
      <stop offset="0%" stopColor="#60ddba" stopOpacity="0.18" />
      <stop offset="100%" stopColor="#60ddba" stopOpacity="0" />
    </linearGradient>
      <clipPath id={priceClipId}><rect x="0" y={plotTop} width={plotWidth} height={plotHeight} /></clipPath>
      <clipPath id={`${priceClipId}-volume`}>
        <rect x="0" y={volumeBottom - 40} width={plotWidth} height="40" />
      </clipPath>
    </defs>
    <ChartAxes scale={scale} range={range} interval={interval} currency={currency} showPrices={!!latest} />
    <text x="220" y="148" className="chart-watermark">papertrading.</text>
    {chartType === 'line' && <g clipPath={`url(#${priceClipId})`}>
      <LineSeries candles={candles} interval={interval} scale={scale} range={range} gradientId={gradientId} />
    </g>}
    <CandleSeries candles={candles} scale={scale} range={range}
      showCandles={chartType === 'candles'} priceClipId={priceClipId} />
    {marker && <PriceMarker marker={marker} range={range} currency={currency} />}
    {!latest && <text x={plotWidth / 2} y="175" textAnchor="middle" className="chart-missing-label">
      이 구간에 수집된 캔들이 없습니다
    </text>}
    {cursor && <ChartCrosshair cursor={cursor} currency={currency} />}
    <rect className="chart-price-axis-handle" x={plotWidth} y={plotTop}
      width={width - plotWidth} height={plotHeight} fill="transparent">
      <title>가격축: 드래그·휠로 범위 조절, 더블클릭으로 자동 맞춤</title>
    </rect>
    <rect className="chart-time-axis-handle" x="0" y={volumeBottom}
      width={plotWidth} height={height - volumeBottom} fill="transparent">
      <title>시간축: 드래그·휠로 기간 조절, 더블클릭으로 초기화</title>
    </rect>
  </svg>;
}

function ChartAxes({ scale, range, interval, currency, showPrices }: {
  scale: TimeScale; range: PriceRange; interval: ChartInterval; currency: Currency; showPrices: boolean;
}) {
  return <>
    {[0, 1, 2, 3, 4].map((step) => {
      const value = range.maximum - (range.maximum - range.minimum) * step / 4;
      const y = getPriceY(value, range);
      return <g key={step}>
        <line className="chart-grid" x1="0" x2={plotWidth} y1={y} y2={y} />
        {showPrices && <text className="axis-label" x={plotWidth + 12} y={y + 4}>
          {formatPrice(value, currency)}
        </text>}
      </g>;
    })}
    {formatAxisTicks(getTimeTicks(scale), interval).map(({ time, date, clock }, index) => {
      const x = getCandleX(time, scale);
      return <g key={time}>
        <line className="chart-grid" x1={x} x2={x} y1={plotTop} y2={volumeBottom} />
        <text className="axis-label" textAnchor={index === 0 ? 'start' : 'middle'}>
          {date && <tspan x={x} y={clock ? timeAxisY - 5 : timeAxisY}>{date}</tspan>}
          {clock && <tspan x={x} y={timeAxisY + 7}>{clock}</tspan>}
        </text>
      </g>;
    })}
  </>;
}

function LineSeries({ candles, interval, scale, range, gradientId }: {
  candles: Candle[]; interval: ChartInterval; scale: TimeScale; range: PriceRange; gradientId: string;
}) {
  return <>{splitCandleSegments(candles, interval).map((segment) => {
    const firstX = getCandleX(segment[0].time, scale);
    if (segment.length === 1) return <circle key={segment[0].time}
      cx={firstX} cy={getPriceY(segment[0].close, range)} r="2.5" fill="#60ddba" />;
    const lastX = getCandleX(segment[segment.length - 1].time, scale);
    const path = segment.map((bar, index) =>
      `${index === 0 ? 'M' : 'L'} ${getCandleX(bar.time, scale)} ${getPriceY(bar.close, range)}`).join(' ');
    const bottom = plotTop + plotHeight;
    return <g key={segment[0].time}>
      <path d={`${path} L ${lastX} ${bottom} L ${firstX} ${bottom} Z`} fill={`url(#${gradientId})`} />
      <path d={path} fill="none" stroke="#60ddba" strokeWidth="2" />
    </g>;
  })}</>;
}

function CandleSeries({ candles, scale, range, showCandles, priceClipId }: {
  candles: Candle[]; scale: TimeScale; range: PriceRange; showCandles: boolean; priceClipId: string;
}) {
  const candleWidth = scale.spacing * 0.65;
  const maxVolume = Math.max(1e-10, ...candles.map((bar) => bar.volume));
  return <>{candles.map((bar) => {
    const color = bar.close >= bar.open ? 'var(--positive)' : 'var(--negative)';
    const x = getCandleX(bar.time, scale);
    const openY = getPriceY(bar.open, range);
    const closeY = getPriceY(bar.close, range);
    const volumeHeight = bar.volume / maxVolume * 40;
    return <g key={bar.time}>
      {showCandles && <g clipPath={`url(#${priceClipId})`}>
        <line x1={x} x2={x} y1={getPriceY(bar.high, range)} y2={getPriceY(bar.low, range)} stroke={color} />
        <rect x={x - candleWidth / 2} y={Math.min(openY, closeY)} width={candleWidth}
          height={Math.max(1.5, Math.abs(openY - closeY))} fill={color} rx="0.6" />
      </g>}
      <rect x={x - candleWidth / 2} y={volumeBottom - volumeHeight} width={candleWidth}
        height={volumeHeight} fill={color} opacity="0.24" clipPath={`url(#${priceClipId}-volume)`} />
    </g>;
  })}</>;
}

function PriceMarker({ marker, range, currency }: {
  marker: ChartPriceMarker; range: PriceRange; currency: Currency;
}) {
  const { y, outside } = priceMarkerPosition(marker.price, range);
  const label = marker.kind === 'current' ? '현재가' : '종가';
  const price = formatPrice(marker.price, currency);
  const color = marker.kind === 'current' ? '#2f9f82' : '#526278';
  let direction = '';
  if (outside === 'above') direction = ' ↑';
  if (outside === 'below') direction = ' ↓';
  return <g aria-label={`${label} ${price} ${currency}`}>
    {!outside && <line x1="0" x2={plotWidth} y1={y} y2={y}
      stroke={color} strokeDasharray="4 4" opacity="0.65" />}
    <rect x={plotWidth} y={y - 18} width="98" height="34" fill={color} rx="3" />
    <text x={plotWidth + 7} y={y - 5} fill="#ffffff" fontSize="9">{label}{direction}</text>
    <text x={plotWidth + 7} y={y + 9} fill="#ffffff" fontSize="11">{price}</text>
  </g>;
}
