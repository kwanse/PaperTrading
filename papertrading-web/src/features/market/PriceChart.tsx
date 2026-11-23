import { CandlestickChart, ChartNoAxesCombined } from 'lucide-react';
import { memo, useId, useMemo, useState } from 'react';
import type { PointerEvent } from 'react';
import { chartIntervals, createCandles } from './market';
import type { Candle, ChartInterval, Coin } from './market';
import type { Currency } from './liveProtocol';
import { formatPrice } from '../../shared/format';
import { ChartCrosshair } from './ChartCrosshair';
import { chartLayout, formatAxisTime, getCandleX, getChartCursor, getPriceY } from './chartGeometry';
import type { ChartCursor } from './chartGeometry';

interface Props {
  coin: Coin;
  candles?: Candle[];
  currency?: Currency;
  interval?: ChartInterval;
  onIntervalChange?: (interval: ChartInterval) => void;
}

const { width, height, plotWidth, timeAxisY } = chartLayout;

export const PriceChart = memo(function PriceChart(props: Props) {
  const { coin, currency = 'KRW' } = props;
  const [localInterval, setLocalInterval] = useState<ChartInterval>('1H');
  const [chartType, setChartType] = useState<'candles' | 'line'>('candles');
  const [cursor, setCursor] = useState<ChartCursor | null>(null);
  const interval = props.interval ?? localInterval;
  const candles = useMemo(() => props.candles ?? createCandles(coin, interval), [props.candles, coin, interval]);
  const gradientId = useId();
  const highest = candles.length ? Math.max(...candles.map((bar) => bar.high)) : 1;
  const lowest = candles.length ? Math.min(...candles.map((bar) => bar.low)) : 0;
  const padding = Math.max((highest - lowest) * 0.1, highest * 0.0001, 1e-8);
  const range = { maximum: highest + padding, minimum: lowest - padding };
  const y = (price: number) => getPriceY(price, range);
  const x = (index: number) => getCandleX(index, candles.length);
  const projectedCursor = cursor ? getChartCursor(cursor, { range, candleCount: candles.length }) : null;
  const selected = candles[projectedCursor?.index ?? candles.length - 1];
  const price = candles.at(-1)?.close ?? 0;
  const candleWidth = Math.max(1, Math.min(6, (plotWidth - 24) / Math.max(candles.length, 1) * 0.65));
  const maxVolume = Math.max(1e-10, ...candles.map((bar) => bar.volume));
  const format = (value: number) => formatPrice(value, currency);
  const ticks = [...new Set(Array.from({ length: 5 }, (_, step) => Math.floor((candles.length - 1) * step / 4)))];
  const linePath = candles.map((bar, index) => `${index === 0 ? 'M' : 'L'} ${x(index)} ${y(bar.close)}`).join(' ');

  function moveCursor(event: PointerEvent<SVGSVGElement>) {
    const matrix = event.currentTarget.getScreenCTM();
    if (!matrix) return;
    const point = new DOMPoint(event.clientX, event.clientY).matrixTransform(matrix.inverse());
    setCursor(getChartCursor(point, { range, candleCount: candles.length }));
  }

  function selectInterval(next: ChartInterval) {
    setLocalInterval(next);
    setCursor(null);
    props.onIntervalChange?.(next);
  }

  return <section className="panel price-chart" aria-label={`${coin.name} 캔들 차트`}>
    <div className="chart-toolbar"><div className="chart-intervals" aria-label="차트 간격">
      {chartIntervals.map((item) => <button key={item} aria-pressed={interval === item}
        className={interval === item ? 'active' : ''} onClick={() => selectInterval(item)}>{item}</button>)}
    </div><div className="chart-types">
      <button className={`icon-button ${chartType === 'candles' ? 'active' : ''}`}
        aria-label="캔들 차트" aria-pressed={chartType === 'candles'} onClick={() => setChartType('candles')}>
        <CandlestickChart size={17} /></button>
      <button className={`icon-button ${chartType === 'line' ? 'active' : ''}`}
        aria-label="라인 차트" aria-pressed={chartType === 'line'} onClick={() => setChartType('line')}>
        <ChartNoAxesCombined size={17} /></button>
    </div></div>
    <div className="chart-caption"><strong>{coin.symbol}/{currency}</strong>
      <span>· {interval} · {props.candles ? '바이낸스' : '예시 데이터'} · KST</span></div>
    {!selected ? <div className="chart-empty" role="status">표시할 캔들이 없습니다. 시세 수신과 과거 복구를 기다리고 있습니다.</div>
      : <>
        <div className="chart-legend">
          <span>시 <b>{format(selected.open)}</b></span><span>고 <b>{format(selected.high)}</b></span>
          <span>저 <b>{format(selected.low)}</b></span><span>종 <b>{format(selected.close)}</b></span>
        </div>
        <svg className="candle-canvas" viewBox={`0 0 ${width} ${height}`} role="img"
          aria-label={`${coin.name} ${interval}봉, 마지막 종가 ${format(price)} ${currency}`}
          onPointerLeave={() => setCursor(null)} onPointerCancel={() => setCursor(null)} onPointerMove={moveCursor}>
          <defs><linearGradient id={gradientId} x1="0" y1="0" x2="0" y2="1">
            <stop offset="0%" stopColor="#60ddba" stopOpacity="0.18" />
            <stop offset="100%" stopColor="#60ddba" stopOpacity="0" />
          </linearGradient></defs>
          {[0, 1, 2, 3, 4].map((step) => {
            const value = range.maximum - (range.maximum - range.minimum) * step / 4;
            return <g key={step}><line className="chart-grid" x1="0" x2={plotWidth} y1={y(value)} y2={y(value)} />
              <text className="axis-label" x={plotWidth + 12} y={y(value) + 4}>{format(value)}</text></g>;
          })}
          {ticks.map((index) => <g key={index}>
            <line className="chart-grid" x1={x(index)} x2={x(index)} y1="15" y2="311" />
            <text className="axis-label" x={x(index) + 4} y={timeAxisY}>{formatAxisTime(candles[index].time, interval)}</text>
          </g>)}
          <text x="220" y="148" className="chart-watermark">papertrading.</text>
          {chartType === 'line' && <>
            <path d={`${linePath} L ${x(candles.length - 1)} 272 L ${x(0)} 272 Z`} fill={`url(#${gradientId})`} />
            <path d={linePath} fill="none" stroke="#60ddba" strokeWidth="2" />
          </>}
          {candles.map((bar, index) => {
            const color = bar.close >= bar.open ? '#48c7a2' : '#ed6c7d';
            const candleX = x(index);
            const volumeHeight = bar.volume / maxVolume * 40;
            return <g key={bar.time}>
              {chartType === 'candles' && <>
                <line x1={candleX} x2={candleX} y1={y(bar.high)} y2={y(bar.low)} stroke={color} />
                <rect x={candleX - candleWidth / 2} y={Math.min(y(bar.open), y(bar.close))} width={candleWidth}
                  height={Math.max(1.5, Math.abs(y(bar.open) - y(bar.close)))} fill={color} rx="0.6" />
              </>}
              <rect x={candleX - candleWidth / 2} y={311 - volumeHeight} width={candleWidth}
                height={volumeHeight} fill={color} opacity="0.24" />
            </g>;
          })}
          <line x1="0" x2={plotWidth} y1={y(price)} y2={y(price)}
            stroke="#48c7a2" strokeDasharray="4 4" opacity="0.65" />
          <rect x={plotWidth} y={y(price) - 11} width="98" height="23" fill="#2f9f82" rx="3" />
          <text x={plotWidth + 7} y={y(price) + 4} fill="#ffffff" fontSize="11">{format(price)}</text>
          {projectedCursor && <ChartCrosshair cursor={projectedCursor} time={selected.time} currency={currency} />}
        </svg>
        <div className="chart-bottom"><span>거래량 <b>{selected.volume.toFixed(4)} {coin.symbol}</b></span>
          <span>{props.candles ? 'UTC 기준 봉 · KST 표시' : '연습용 예시'}</span></div>
      </>}
  </section>;
});
