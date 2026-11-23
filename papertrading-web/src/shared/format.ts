export const formatMoney = (value: number) => Math.round(value).toLocaleString('ko-KR');

export function formatPrice(value: number, currency: 'USDT' | 'KRW' = 'USDT') {
  if (!Number.isFinite(value)) return '—';
  const digits = currency === 'KRW' && value >= 1 ? 0 : (Math.abs(value) >= 1 ? 2 : 8);
  return value.toLocaleString('ko-KR', { maximumFractionDigits: digits });
}

export const formatMarketVolume = (value: number) => value.toLocaleString('ko-KR', {
  notation: 'compact', maximumFractionDigits: 2,
});

export const formatQuantity = (value: number) => value.toLocaleString('en-US', {
  maximumFractionDigits: 8,
});

export const formatPercent = (value: number) => `${value >= 0 ? '+' : ''}${value.toFixed(2)}%`;

export function formatVolume(value: number) {
  if (value >= 1000000000000) return `${(value / 1000000000000).toFixed(2)}조`;
  return `${(value / 100000000).toLocaleString('ko-KR', { maximumFractionDigits: 0 })}억`;
}

export const formatTime = (value: string) => new Date(value).toLocaleString('ko-KR', {
  month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit', hour12: false,
});
