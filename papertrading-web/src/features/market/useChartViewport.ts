import { useRef, useState } from 'react';
import type { PointerEvent } from 'react';
import type { Candle, ChartInterval } from './market';
import {
  chartLayout, createTimeScale, getChartCursor, getChartPriceMarker, getPriceRange, getViewportBounds,
  viewportDefaults, visibleCandles,
} from './chartGeometry';
import type { ChartPoint } from './chartGeometry';

function pointerPoint(event: PointerEvent<SVGSVGElement>): ChartPoint | null {
  const matrix = event.currentTarget.getScreenCTM();
  if (!matrix) return null;
  return new DOMPoint(event.clientX, event.clientY).matrixTransform(matrix.inverse());
}

export function useChartViewport(candles: Candle[], options: {
  interval: ChartInterval; currentPrice?: number | null;
}) {
  const { interval, currentPrice } = options;
  const [slots, setSlots] = useState<number>(viewportDefaults.slots);
  const [end, setEnd] = useState<number | null>(null);
  const [pointer, setPointer] = useState<ChartPoint | null>(null);
  const [dragging, setDragging] = useState(false);
  const drag = useRef<{ x: number; end: number; pointerId: number } | null>(null);
  const bounds = getViewportBounds(candles, { interval, slots });
  const clampEnd = (value: number) => Math.max(bounds.minimum, Math.min(bounds.maximum, value));
  const scale = createTimeScale({ interval, slots, end: clampEnd(end ?? bounds.maximum) });
  const visible = visibleCandles(candles, scale);
  const marker = getChartPriceMarker(visible, { latestTime: candles.at(-1)?.time, currentPrice });
  const range = getPriceRange(visible, marker?.price);
  const cursor = pointer && visible.length ? getChartCursor(pointer, { range, scale }) : null;

  function pan(direction: -1 | 1) {
    setEnd(clampEnd(scale.end + direction * Math.floor(slots / 2) * scale.duration));
    setPointer(null);
  }

  function zoom(direction: -1 | 1) {
    const next = Math.round(slots * (direction === -1 ? 0.8 : 1.25));
    setSlots(Math.max(viewportDefaults.minimumSlots, Math.min(viewportDefaults.maximumSlots, next)));
    setPointer(null);
  }

  function followLatest() {
    setEnd(null);
    setPointer(null);
  }

  function startDrag(event: PointerEvent<SVGSVGElement>) {
    if (event.button !== 0) return;
    const point = pointerPoint(event);
    if (!point || point.x < 0 || point.x > chartLayout.plotWidth) return;
    if (point.y < chartLayout.plotTop || point.y > chartLayout.volumeBottom) return;
    drag.current = { x: point.x, end: scale.end, pointerId: event.pointerId };
    event.currentTarget.setPointerCapture(event.pointerId);
  }

  function movePointer(event: PointerEvent<SVGSVGElement>) {
    const point = pointerPoint(event);
    if (!point) return;
    const origin = drag.current;
    if (!origin) {
      setPointer(point);
      return;
    }
    if (origin.pointerId !== event.pointerId) return;
    const distance = point.x - origin.x;
    if (!dragging && Math.abs(distance) < 3) return;
    setDragging(true);
    setPointer(null);
    setEnd(clampEnd(origin.end - Math.round(distance / scale.spacing) * scale.duration));
  }

  function endDrag(event: PointerEvent<SVGSVGElement>) {
    if (drag.current?.pointerId !== event.pointerId) return;
    drag.current = null;
    setDragging(false);
    if (event.currentTarget.hasPointerCapture(event.pointerId)) {
      event.currentTarget.releasePointerCapture(event.pointerId);
    }
  }

  function jumpToData(direction: -1 | 1) {
    const target = direction === -1
      ? [...candles].reverse().find((bar) => bar.time < scale.start)
      : candles.find((bar) => bar.time > scale.end);
    if (target) setEnd(clampEnd(target.time + viewportDefaults.rightPadding * scale.duration));
    setPointer(null);
  }

  return {
    scale, visible, range, marker, cursor, dragging, slots, pan, zoom, followLatest, jumpToData,
    following: end === null,
    canGoBack: scale.end > bounds.minimum,
    canGoForward: scale.end < bounds.maximum,
    interaction: {
      onPointerDown: startDrag, onPointerMove: movePointer, onPointerUp: endDrag,
      onPointerCancel: endDrag, onLostPointerCapture: endDrag,
      onPointerLeave: () => setPointer(null),
    },
  };
}
