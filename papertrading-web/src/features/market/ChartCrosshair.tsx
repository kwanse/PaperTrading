import { chartLayout, formatCandleTime } from './chartGeometry';
import type { ChartCursor } from './chartGeometry';
import { formatPrice } from '../../shared/format';
import type { Currency } from './liveProtocol';

const TIME_LABEL_WIDTH = 204;
const LABEL_HEIGHT = 24;

export function ChartCrosshair({ cursor, time, currency }: {
  cursor: ChartCursor; time: number; currency: Currency;
}) {
  const { plotWidth, plotTop, volumeBottom, timeAxisY, width } = chartLayout;
  const timeLabelX = Math.max(0, Math.min(plotWidth - TIME_LABEL_WIDTH, cursor.x - TIME_LABEL_WIDTH / 2));

  return <g className="chart-crosshair" pointerEvents="none">
    <line x1={cursor.x} x2={cursor.x} y1={plotTop} y2={volumeBottom + 5} />
    <line x1="0" x2={plotWidth} y1={cursor.y} y2={cursor.y} />
    <circle cx={cursor.x} cy={cursor.y} r="2.5" />
    <g aria-label={`가격 ${formatPrice(cursor.price, currency)} ${currency}`}>
      <rect x={plotWidth} y={cursor.y - LABEL_HEIGHT / 2}
        width={width - plotWidth - 1} height={LABEL_HEIGHT} rx="3" />
      <text x={plotWidth + 7} y={cursor.y} dominantBaseline="middle">{formatPrice(cursor.price, currency)}</text>
    </g>
    <g aria-label={`시간 ${formatCandleTime(time)}`}>
      <rect x={timeLabelX} y={timeAxisY - LABEL_HEIGHT / 2} width={TIME_LABEL_WIDTH} height={LABEL_HEIGHT} rx="3" />
      <text x={timeLabelX + TIME_LABEL_WIDTH / 2} y={timeAxisY} textAnchor="middle" dominantBaseline="middle">
        {formatCandleTime(time)}
      </text>
    </g>
  </g>;
}
