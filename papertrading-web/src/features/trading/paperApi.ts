import { useEffect, useState } from 'react';

export type Side = 'BUY' | 'SELL';
export interface Terms { asset: string; side: Side; quantity: string }
export interface Order extends Terms { requestId: string }
export interface Quote {
  amount: string; price: string; feeRate: string; fee: string; feeAsset: string;
  received: string; usdtKrw: string; observedAt: number;
}
export interface Receipt extends Order {
  filled: boolean; message: string; settledAt: string; quote: Quote | null; feeKrw: string; feeUsdt: string;
}
interface Position {
  balance: { asset: string; quantity: string; costKrw: string; realizedKrw: string };
  valueKrw: string | null; profitKrw: string | null; returnPct: string | null; averageCostKrw: string | null;
}
export interface Portfolio {
  cashKrw: string; totalKrw: string | null; profitKrw: string | null; returnPct: string | null;
  feesKrw: string; feesUsdt: string; positions: Position[]; asOf: string;
}
export interface Rankings {
  asOf: string | null; stale: boolean; rows: { rank: number; nickname: string; profitKrw: string }[];
}

export class ApiFailure extends Error {
  constructor(readonly status: number, message: string) { super(message); }
}

export async function readApi<T>(url: string, options: RequestInit = {}): Promise<T> {
  const response = await fetch(url, { cache: 'no-store', ...options });
  if (!response.ok) {
    const detail = await response.json().catch(() => null);
    throw new ApiFailure(response.status, detail?.message || '요청을 처리할 수 없습니다.');
  }
  return response.json();
}

export function sendOrder<T>(path: string, body: Terms | Order, signal?: AbortSignal) {
  return readApi<T>('/api/trading/' + path, {
    method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body), signal,
  });
}

export const errorText = (error: unknown) => error instanceof ApiFailure ? error.message : '서버 연결을 확인해 주세요.';

// Keep decimal strings intact, including quantities too small for the usual price display.
export function decimal(value: string | null | undefined): string {
  if (value == null) return '—';
  const [whole, fraction] = value.split('.');
  return whole.replace(/\B(?=(\d{3})+(?!\d))/g, ',') + (fraction ? '.' + fraction : '');
}

// Intl accepts decimal strings directly, so formatting never converts an amount to binary floating point.
const wonFormatter = new Intl.NumberFormat('ko-KR', { maximumFractionDigits: 8 });
export function won(value: string | null | undefined): string {
  return value == null ? '—' : wonFormatter.format(value as Intl.StringNumericLiteral) + '원';
}

export function usePaperQuery<T>(
  url: string | null, identity = '', revision = 0, interval = 5000,
): { value?: T; error?: string } {
  const key = identity + ':' + url;
  const [state, setState] = useState<{ key: string; value?: T; error?: string }>({ key: '' });
  useEffect(() => {
    if (!url) return;
    const controller = new AbortController();
    let timer: number;
    async function load() {
      try {
        const value = await readApi<T>(url!, { signal: controller.signal });
        if (!controller.signal.aborted) setState({ key, value });
      } catch (failure) {
        if (!controller.signal.aborted) setState({ key, error: errorText(failure) });
      } finally {
        if (interval && !controller.signal.aborted) timer = window.setTimeout(load, interval);
      }
    }
    load();
    return () => { controller.abort(); window.clearTimeout(timer); };
  }, [url, key, revision, interval]);
  return state.key === key && url ? state : {};
}
