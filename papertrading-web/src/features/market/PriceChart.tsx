import { CandlestickChart, ChartNoAxesCombined } from 'lucide-react';
import { useId, useMemo, useState } from 'react';
import type { PointerEvent } from 'react';
import { chartIntervals, createCandles } from './market';
import type { ChartInterval, Coin } from './market';
import { formatMoney } from '../../shared/format';
import { ChartCrosshair } from './ChartCrosshair';
import { chartLayout, formatAxisTime, getCandleX, getChartCursor, getPriceY } from './chartGeometry';
import type { ChartCursor } from './chartGeometry';

const { width: WIDTH, height: HEIGHT, plotWidth: PLOT_WIDTH, timeAxisY } = chartLayout;

export function PriceChart({ coin }: { coin: Coin }) {
  const [interval, setInterval] = useState<ChartInterval>('1시간');
  const [chartType, setChartType] = useState<'candles' | 'line'>('candles');
  const [cursor, setCursor] = useState<ChartCursor | null>(null);
  const candles = useMemo(() => createCandles(coin, interval), [coin, interval]);
  const gradientId = useId();
  const highest = Math.max(...candles.map((candle) => candle.high));
  const lowest = Math.min(...candles.map((candle) => candle.low));
  const padding = (highest - lowest) * 0.1;
  const maximum = highest + padding;
  const minimum = lowest - padding;
  const range = { minimum, maximum };
  const y = (price: number) => getPriceY(price, range);
  const x = (index: number) => getCandleX(index, candles.length);
  const selected = candles[cursor?.index ?? candles.length - 1];
  const linePath = candles.map((candle, index) =>
    `${index === 0 ? 'M' : 'L'} ${x(index)} ${y(candle.close)}`,
  ).join(' ');

  function moveCursor(event: PointerEvent<SVGSVGElement>) {
    const matrix = event.currentTarget.getScreenCTM();
    if (!matrix) return;
    // The SVG transform includes responsive scaling and any viewBox letterboxing.
    const point = new DOMPoint(event.clientX, event.clientY).matrixTransform(matrix.inverse());
    setCursor(getChartCursor(point, { range, candleCount: candles.length }));
  }

  function selectInterval(next: ChartInterval) {
    setInterval(next);
    setCursor(null);
  }

  function selectChartType(next: 'candles' | 'line') {
    setChartType(next);
    setCursor(null);
  }

  return <section className="panel price-chart" aria-label={`${coin.name} 예시 차트`}>
    <div className="chart-toolbar"><div className="chart-intervals" aria-label="차트 간격">
      {chartIntervals.map((item) => <button key={item} aria-pressed={interval === item}
        className={interval === item ? 'active' : ''} onClick={() => selectInterval(item)}>{item}</button>)}
    </div><div className="chart-types">
      <button className={`icon-button ${chartType === 'candles' ? 'active' : ''}`}
        aria-label="캔들 차트" aria-pressed={chartType === 'candles'} onClick={() => selectChartType('candles')}>
        <CandlestickChart size={17} /></button>
      <button className={`icon-button ${chartType === 'line' ? 'active' : ''}`}
        aria-label="라인 차트" aria-pressed={chartType === 'line'} onClick={() => selectChartType('line')}>
        <ChartNoAxesCombined size={17} /></button>
    </div></div>
    <div className="chart-caption"><strong>{coin.symbol}/KRW</strong><span>· {interval} · 예시 데이터 · KST</span></div>
    <div className="chart-legend">
      <span>시 <b>{formatMoney(selected.open)}</b></span><span>고 <b>{formatMoney(selected.high)}</b></span>
      <span>저 <b>{formatMoney(selected.low)}</b></span><span>종 <b>{formatMoney(selected.close)}</b></span>
    </div>
    <svg className="candle-canvas" viewBox={`0 0 ${WIDTH} ${HEIGHT}`} role="img"
      aria-label={`${coin.name} ${interval}봉, 마지막 종가 ${formatMoney(coin.price)}원. 예시 차트.`}
      onPointerLeave={() => setCursor(null)} onPointerCancel={() => setCursor(null)} onPointerMove={moveCursor}>
      <defs><linearGradient id={gradientId} x1="0" y1="0" x2="0" y2="1">
        <stop offset="0%" stopColor="#60ddba" stopOpacity="0.18" />
        <stop offset="100%" stopColor="#60ddba" stopOpacity="0" />
      </linearGradient></defs>
      {[0, 1, 2, 3, 4].map((step) => {
        const value = maximum - (maximum - minimum) * step / 4;
        return <g key={step}><line className="chart-grid" x1="0" x2={PLOT_WIDTH} y1={y(value)} y2={y(value)} />
          <text className="axis-label" x={PLOT_WIDTH + 12} y={y(value) + 4}>{formatMoney(value)}</text></g>;
      })}
      {[0, 12, 24, 36, 48].map((index) => <g key={index}>
        <line className="chart-grid" x1={x(index)} x2={x(index)} y1="15" y2="311" />
        <text className="axis-label" x={x(index) + 4} y={timeAxisY}>
          {formatAxisTime(candles[index].time, interval)}
        </text>
      </g>)}
      <text x="220" y="148" className="chart-watermark">papertrading.</text>
      {chartType === 'line' && <>
        <path d={`${linePath} L ${x(59)} 272 L ${x(0)} 272 Z`} fill={`url(#${gradientId})`} />
        <path d={linePath} fill="none" stroke="#60ddba" strokeWidth="2" />
      </>}
      {candles.map((candle, index) => {
        const color = candle.close >= candle.open ? '#48c7a2' : '#ed6c7d';
        const candleX = x(index);
        return <g key={index}>
          {chartType === 'candles' && <>
            <line x1={candleX} x2={candleX} y1={y(candle.high)} y2={y(candle.low)} stroke={color} />
            <rect x={candleX - 3} y={Math.min(y(candle.open), y(candle.close))} width="6"
              height={Math.max(1.5, Math.abs(y(candle.open) - y(candle.close)))} fill={color} rx="0.6" />
          </>}
          <rect x={candleX - 3} y={311 - candle.volume * 0.55} width="6"
            height={candle.volume * 0.55} fill={color} opacity="0.24" />
        </g>;
      })}
      <line x1="0" x2={PLOT_WIDTH} y1={y(coin.price)} y2={y(coin.price)}
        stroke="#48c7a2" strokeDasharray="4 4" opacity="0.65" />
      <rect x={PLOT_WIDTH} y={y(coin.price) - 11} width="98" height="23" fill="#2f9f82" rx="3" />
      <text x={PLOT_WIDTH + 7} y={y(coin.price) + 4} fill="#ffffff" fontSize="11">{formatMoney(coin.price)}</text>
      {cursor && <ChartCrosshair cursor={cursor} time={selected.time} />}
    </svg>
    <div className="chart-bottom"><span>거래량 <b>{selected.volume.toFixed(2)} {coin.symbol}</b></span>
      <span>2026.11.17 기준 예시</span></div>
  </section>;
}
