import { CandlestickChart, ChartNoAxesCombined, ChevronLeft, ChevronRight, Minus, Plus } from 'lucide-react';
import { memo, useMemo, useState } from 'react';
import { chartIntervals, createCandles } from './market';
import type { Candle, ChartInterval, Coin, MarketAsset } from './market';
import type { Currency } from './liveProtocol';
import { formatPrice } from '../../shared/format';
import { ChartPlot } from './ChartPlot';
import { viewportDefaults } from './chartGeometry';
import { useChartViewport } from './useChartViewport';

type Props = ({ coin: Coin; candles?: undefined } | { coin: MarketAsset; candles: Candle[] }) & {
  currency?: Currency;
  source?: string;
  interval?: ChartInterval;
  onIntervalChange?: (interval: ChartInterval) => void;
  onLoadEarlier?: () => void;
  currentPrice?: number | null;
}

export const PriceChart = memo(function PriceChart(props: Props) {
  const { coin, currency = 'KRW' } = props;
  const [localInterval, setLocalInterval] = useState<ChartInterval>('1H');
  const [chartType, setChartType] = useState<'candles' | 'line'>('candles');
  const interval = props.interval ?? localInterval;
  const candles = useMemo(
    () => props.candles !== undefined ? props.candles : createCandles(props.coin, interval),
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
    <div className="chart-caption"><strong>{props.source ? coin.symbol + ' · 원' : coin.symbol + '/' + currency}</strong>
      <span>· {interval} · {props.source ?? (props.candles ? '바이낸스' : '예시 데이터')} · KST</span></div>
    <ChartViewport key={`${coin.symbol}-${currency}-${interval}`} candles={candles}
      interval={interval} currency={currency} coin={coin} chartType={chartType}
      currentPrice={props.currentPrice} onLoadEarlier={props.onLoadEarlier} />
  </section>;
});

function ChartViewport({ candles, interval, currency, coin, chartType, currentPrice, onLoadEarlier }: {
  candles: Candle[];
  interval: ChartInterval;
  currency: Currency;
  coin: MarketAsset;
  chartType: 'candles' | 'line';
  onLoadEarlier?: () => void;
  currentPrice?: number | null;
}) {
  const viewport = useChartViewport(candles, { interval, currentPrice, onLoadEarlier });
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
      dragging={viewport.dragging} interaction={viewport.interaction} onWheel={viewport.wheel} />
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
  return <>
    <div className="chart-viewport-toolbar" aria-label="차트 표시 범위">
      <div role="group" aria-label="기간 범위">
        <span>기간 · {viewport.slots}봉</span>
        <button aria-label="기간 확대" title="기간 확대" disabled={viewport.slots <= viewportDefaults.minimumSlots}
          onClick={() => viewport.zoom(-1)}><Plus size={15} /></button>
        <button aria-label="기간 축소" title="기간 축소" disabled={viewport.slots >= viewportDefaults.maximumSlots}
          onClick={() => viewport.zoom(1)}><Minus size={15} /></button>
      </div>
      <div role="group" aria-label="가격 범위">
        <span>가격</span>
        <button aria-label="가격 확대" title="가격 확대" onClick={() => viewport.zoomPrice(-1)}>
          <Plus size={15} /></button>
        <button aria-label="가격 축소" title="가격 축소" onClick={() => viewport.zoomPrice(1)}>
          <Minus size={15} /></button>
        <button className={viewport.priceAutomatic ? 'active' : ''} aria-label="가격 자동 맞춤"
          aria-pressed={viewport.priceAutomatic} onClick={viewport.autoPrice}>가격 자동</button>
      </div>
      <div role="group" aria-label="차트 이동과 초기화">
        <button aria-label="이전 구간" title="이전 구간" disabled={!viewport.canGoBack}
          onClick={() => viewport.pan(-1)}><ChevronLeft size={15} /></button>
        <button aria-label="다음 구간" title="다음 구간" disabled={!viewport.canGoForward}
          onClick={() => viewport.pan(1)}><ChevronRight size={15} /></button>
        <button className={viewport.following ? 'active' : ''} aria-label="조회한 마지막 봉 따라가기"
          aria-pressed={viewport.following} onClick={viewport.followLatest}>끝으로</button>
        <button onClick={viewport.reset}>초기화</button>
      </div>
    </div>
    <p className="chart-navigation-help">휠: 기간 · Shift+휠: 가격 · 축 드래그: 범위 조절 · 차트 드래그: 이동</p>
  </>;
}
