import { useRef, useState } from 'react';
import type { MouseEvent, PointerEvent } from 'react';
import type { Candle, ChartInterval } from './market';
import {
  chartLayout, chartRegion, createTimeScale, getChartCursor, getChartPriceMarker, getPriceRange,
  getViewportBounds, panPriceRange, viewportDefaults, visibleCandles, zoomPriceRange, zoomTimeScale,
} from './chartGeometry';
import type { ChartPoint, ChartRegion, PriceRange, TimeScale } from './chartGeometry';

interface DragOrigin {
  point: ChartPoint;
  region: ChartRegion;
  scale: TimeScale;
  range: PriceRange;
  pointerId: number;
  movedX: boolean;
  movedY: boolean;
}

function chartPoint(svg: SVGSVGElement, event: { clientX: number; clientY: number }): ChartPoint | null {
  const matrix = svg.getScreenCTM();
  if (!matrix) return null;
  return new DOMPoint(event.clientX, event.clientY).matrixTransform(matrix.inverse());
}

const priceCenterY = chartLayout.plotTop + chartLayout.plotHeight / 2;
const timeEndX = chartLayout.plotWidth - chartLayout.candleInset;

export function useChartViewport(candles: Candle[], options: {
  interval: ChartInterval; currentPrice?: number | null; onLoadEarlier?: () => void;
}) {
  const { interval, currentPrice } = options;
  const [slots, setSlots] = useState<number>(viewportDefaults.slots);
  const [end, setEnd] = useState<number | null>(null);
  const [manualRange, setManualRange] = useState<PriceRange | null>(null);
  const [pointer, setPointer] = useState<ChartPoint | null>(null);
  const [dragging, setDragging] = useState<ChartRegion | null>(null);
  const drag = useRef<DragOrigin | null>(null);
  const bounds = getViewportBounds(candles, { interval, slots });
  const clampEnd = (value: number) => Math.max(bounds.minimum, Math.min(bounds.maximum, value));
  const scale = createTimeScale({ interval, slots, end: clampEnd(end ?? bounds.maximum) });
  const visible = visibleCandles(candles, scale);
  const marker = getChartPriceMarker(visible, { latestTime: candles.at(-1)?.time, currentPrice });
  const range = manualRange ?? getPriceRange(visible, marker?.price);
  const cursor = pointer && visible.length ? getChartCursor(pointer, { range, scale }) : null;

  function panTo(target: number) {
    if (target < bounds.minimum && scale.end === bounds.minimum) options.onLoadEarlier?.();
    if (clampEnd(target) !== scale.end) setEnd(clampEnd(target));
  }

  function pan(direction: -1 | 1) {
    panTo(scale.end + direction * Math.floor(slots / 2) * scale.duration);
    setPointer(null);
  }

  function setTimeWindow(next: { slots: number; end: number }) {
    const limits = getViewportBounds(candles, { interval, slots: next.slots });
    const nextEnd = Math.max(limits.minimum, Math.min(limits.maximum, next.end));
    setSlots(next.slots);
    setEnd(end === null && nextEnd === limits.maximum ? null : nextEnd);
    setPointer(null);
  }

  function zoom(direction: -1 | 1) {
    setTimeWindow(zoomTimeScale(scale, { factor: direction === -1 ? 0.8 : 1.25, anchorX: timeEndX }));
  }

  function zoomPrice(direction: -1 | 1) {
    setManualRange(zoomPriceRange(range, { factor: direction === -1 ? 0.8 : 1.25, anchorY: priceCenterY }));
    setPointer(null);
  }

  function followLatest() {
    setEnd(null);
    setPointer(null);
  }

  function autoPrice() {
    setManualRange(null);
    setPointer(null);
  }

  function resetTime() {
    setSlots(viewportDefaults.slots);
    followLatest();
  }

  function reset() {
    resetTime();
    autoPrice();
  }

  function startDrag(event: PointerEvent<SVGSVGElement>) {
    if (event.button !== 0 || drag.current) return;
    const point = chartPoint(event.currentTarget, event);
    const region = point && chartRegion(point);
    if (!point || !region) return;
    drag.current = { point, region, scale, range, pointerId: event.pointerId, movedX: false, movedY: false };
    event.currentTarget.setPointerCapture(event.pointerId);
  }

  function movePointer(event: PointerEvent<SVGSVGElement>) {
    const point = chartPoint(event.currentTarget, event);
    if (!point) return;
    const origin = drag.current;
    if (!origin) {
      setPointer(point);
      return;
    }
    if (origin.pointerId !== event.pointerId) return;
    const distance = { x: point.x - origin.point.x, y: point.y - origin.point.y };
    if (!dragging && Math.max(Math.abs(distance.x), Math.abs(distance.y)) < 3) return;
    setDragging(origin.region);
    setPointer(null);
    const moved = {
      ...origin,
      movedX: origin.movedX || Math.abs(distance.x) >= 3,
      movedY: origin.movedY || Math.abs(distance.y) >= 3,
    };
    drag.current = moved;
    dragViewport(moved, distance);
  }

  function dragViewport(origin: DragOrigin, distance: ChartPoint) {
    if (origin.region === 'price') {
      const factor = Math.exp(Math.max(-8, Math.min(8, distance.y / 120)));
      setManualRange(zoomPriceRange(origin.range, { factor, anchorY: priceCenterY }));
      return;
    }
    if (origin.region === 'time') {
      const factor = Math.exp(Math.max(-8, Math.min(8, -distance.x / 120)));
      setTimeWindow(zoomTimeScale(origin.scale, { factor, anchorX: timeEndX }));
      return;
    }
    if (origin.movedX) {
      panTo(origin.scale.end - Math.round(distance.x / origin.scale.spacing) * scale.duration);
    }
    if (origin.movedY) setManualRange(panPriceRange(origin.range, distance.y));
  }

  function endDrag(event: PointerEvent<SVGSVGElement>) {
    if (drag.current?.pointerId !== event.pointerId) return;
    drag.current = null;
    setDragging(null);
    setPointer(null);
    if (event.currentTarget.hasPointerCapture(event.pointerId)) {
      event.currentTarget.releasePointerCapture(event.pointerId);
    }
  }

  function wheel(event: WheelEvent) {
    const svg = event.currentTarget as SVGSVGElement;
    const point = chartPoint(svg, event);
    const region = point && chartRegion(point);
    if (!point || !region) return;
    event.preventDefault();
    if (drag.current) return;
    let delta = event.deltaY || event.deltaX;
    if (event.deltaMode === 1) delta *= 16;
    if (event.deltaMode === 2) delta *= chartLayout.plotHeight;
    const factor = Math.exp(Math.max(-200, Math.min(200, delta)) * 0.002);
    if (factor === 1) return;
    if (region === 'price' || event.shiftKey) {
      setManualRange(zoomPriceRange(range, { factor, anchorY: point.y }));
      setPointer(null);
      return;
    }
    setTimeWindow(zoomTimeScale(scale, { factor, anchorX: point.x }));
  }

  function doubleClick(event: MouseEvent<SVGSVGElement>) {
    const point = chartPoint(event.currentTarget, event);
    const region = point && chartRegion(point);
    if (region === 'price') autoPrice();
    if (region === 'time') resetTime();
    if (region === 'plot') reset();
  }

  function jumpToData(direction: -1 | 1) {
    const target = direction === -1
      ? [...candles].reverse().find((bar) => bar.time < scale.start)
      : candles.find((bar) => bar.time > scale.end);
    if (target) setEnd(clampEnd(target.time + viewportDefaults.rightPadding * scale.duration));
    else if (direction === -1) options.onLoadEarlier?.();
    setPointer(null);
  }

  return {
    scale, visible, range, marker, cursor, dragging, slots, pan, zoom, zoomPrice,
    followLatest, autoPrice, reset, jumpToData, wheel,
    priceAutomatic: manualRange === null,
    following: end === null,
    canGoBack: scale.end > bounds.minimum || !!options.onLoadEarlier,
    canGoForward: scale.end < bounds.maximum,
    interaction: {
      onPointerDown: startDrag, onPointerMove: movePointer, onPointerUp: endDrag,
      onPointerCancel: endDrag, onLostPointerCapture: endDrag, onDoubleClick: doubleClick,
      onPointerLeave: () => setPointer(null),
    },
  };
}
