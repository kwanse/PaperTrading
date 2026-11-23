import { CandlestickChart, ChartNoAxesCombined, ChevronLeft, ChevronRight, Minus, Plus } from 'lucide-react';
import { memo, useMemo, useState } from 'react';
import { chartIntervals, createCandles } from './market';
import type { Candle, ChartInterval, Coin } from './market';
import type { Currency } from './liveProtocol';
import { formatPrice } from '../../shared/format';
import { ChartPlot } from './ChartPlot';
import { viewportDefaults } from './chartGeometry';
import { useChartViewport } from './useChartViewport';

interface Props {
  coin: Coin;
  candles?: Candle[];
  currency?: Currency;
  interval?: ChartInterval;
  onIntervalChange?: (interval: ChartInterval) => void;
  currentPrice?: number | null;
}

export const PriceChart = memo(function PriceChart(props: Props) {
  const { coin, currency = 'KRW' } = props;
  const [localInterval, setLocalInterval] = useState<ChartInterval>('1H');
  const [chartType, setChartType] = useState<'candles' | 'line'>('candles');
  const interval = props.interval ?? localInterval;
  const candles = useMemo(
    () => props.candles ?? createCandles(coin, interval),
    [props.candles, coin, interval],
  );

  function selectInterval(next: ChartInterval) {
    setLocalInterval(next);
    props.onIntervalChange?.(next);
  }

  return <section className="panel price-chart" aria-label={`${coin.name} 캔들 차트`}>
    <div className="chart-toolbar">
      <div className="chart-intervals" aria-label="차트 간격">
        {chartIntervals.map((item) => <button key={item} aria-pressed={interval === item}
          className={interval === item ? 'active' : ''} onClick={() => selectInterval(item)}>{item}</button>)}
      </div>
      <div className="chart-types">
        <button className={`icon-button ${chartType === 'candles' ? 'active' : ''}`}
          aria-label="캔들 차트" aria-pressed={chartType === 'candles'} onClick={() => setChartType('candles')}>
          <CandlestickChart size={17} />
        </button>
        <button className={`icon-button ${chartType === 'line' ? 'active' : ''}`}
          aria-label="라인 차트" aria-pressed={chartType === 'line'} onClick={() => setChartType('line')}>
          <ChartNoAxesCombined size={17} />
        </button>
      </div>
    </div>
    <div className="chart-caption"><strong>{coin.symbol}/{currency}</strong>
      <span>· {interval} · {props.candles ? '바이낸스' : '예시 데이터'} · KST</span></div>
    <ChartViewport key={`${coin.symbol}-${currency}-${interval}`} candles={candles}
      interval={interval} currency={currency} coin={coin} chartType={chartType} currentPrice={props.currentPrice} />
  </section>;
});

function ChartViewport({ candles, interval, currency, coin, chartType, currentPrice }: {
  candles: Candle[];
  interval: ChartInterval;
  currency: Currency;
  coin: Coin;
  chartType: 'candles' | 'line';
  currentPrice?: number | null;
}) {
  const viewport = useChartViewport(candles, { interval, currentPrice });
  const { visible, cursor } = viewport;
  const selected = cursor ? visible.find((bar) => bar.time === cursor.time) : visible.at(-1);
  const format = (value: number) => formatPrice(value, currency);

  if (!candles.length) return <div className="chart-empty" role="status">
    표시할 캔들이 없습니다. 시세 수신과 과거 복구를 기다리고 있습니다.
  </div>;

  return <>
    <ViewportControls viewport={viewport} />
    <div className="chart-legend">
      {selected ? <>
        <span>시 <b>{format(selected.open)}</b></span><span>고 <b>{format(selected.high)}</b></span>
        <span>저 <b>{format(selected.low)}</b></span><span>종 <b>{format(selected.close)}</b></span>
      </> : <span>{cursor ? '해당 시간의 캔들 없음' : '이 구간에 수집된 캔들 없음'}</span>}
    </div>
    <ChartPlot candles={visible} scale={viewport.scale} range={viewport.range} marker={viewport.marker} cursor={cursor}
      interval={interval} currency={currency} chartType={chartType}
      dragging={viewport.dragging} interaction={viewport.interaction} />
    {!visible.length && <div className="chart-gap-actions">
      <button disabled={!viewport.canGoBack} onClick={() => viewport.jumpToData(-1)}>이전 데이터로 이동</button>
      <button disabled={!viewport.canGoForward} onClick={() => viewport.jumpToData(1)}>다음 데이터로 이동</button>
    </div>}
    <div className="chart-bottom"><span>거래량
      <b>{selected ? `${selected.volume.toFixed(4)} ${coin.symbol}` : '—'}</b></span>
      <span>UTC 기준 봉 · KST 표시</span></div>
  </>;
}

function ViewportControls({ viewport }: { viewport: ReturnType<typeof useChartViewport> }) {
  return <div className="chart-viewport-toolbar" aria-label="차트 표시 범위">
    <span>{viewport.slots}봉 범위 · 드래그로 이동</span>
    <div>
      <button aria-label="이전 구간" title="이전 구간" disabled={!viewport.canGoBack}
        onClick={() => viewport.pan(-1)}><ChevronLeft size={15} /></button>
      <button aria-label="다음 구간" title="다음 구간" disabled={!viewport.canGoForward}
        onClick={() => viewport.pan(1)}><ChevronRight size={15} /></button>
      <button aria-label="차트 확대" title="차트 확대" disabled={viewport.slots <= viewportDefaults.minimumSlots}
        onClick={() => viewport.zoom(-1)}><Plus size={15} /></button>
      <button aria-label="차트 축소" title="차트 축소" disabled={viewport.slots >= viewportDefaults.maximumSlots}
        onClick={() => viewport.zoom(1)}><Minus size={15} /></button>
      <button className={viewport.following ? 'active' : ''} aria-label="조회한 마지막 봉 따라가기"
        aria-pressed={viewport.following} onClick={viewport.followLatest}>끝으로</button>
    </div>
  </div>;
}
