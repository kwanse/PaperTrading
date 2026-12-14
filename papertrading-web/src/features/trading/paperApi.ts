import type { Currency } from '../market/liveProtocol';
import { useEffect, useState } from 'react';

export type Side = 'BUY' | 'SELL';
export interface Terms { asset: string; side: Side; quantity?: string; amount?: string; market?: Currency; amountCurrency?: Currency }
export interface Order extends Terms { requestId: string; limitPriceUsdt?: string }
export interface Quote {
  amount: string; price: string; feeRate: string; fee: string; feeAsset: string;
  received: string; spent?: string; quantity?: string; observedAt: number;
}
export interface Receipt extends Order {
  status: 'FILLED' | 'OPEN' | 'PARTIALLY_FILLED' | 'REJECTED' | 'CANCELED'; submittedAt: string;
  version: number; quantity: string; requestedQuantity?: string; remainingQuantity?: string; remainingAmount?: string;
  canceledQuantity?: string; canceledAmount?: string; lastFillQuantity: string;
  filled: boolean; message: string; settledAt: string; quote: Quote | null; feeUsdt: string;
}
interface Position {
  balance: { asset: string; quantity: string; costUsdt: string; realizedUsdt: string };
  valueUsdt: string | null; profitUsdt: string | null; returnPct: string | null; averageCostUsdt: string | null;
}
export interface Portfolio {
  cashUsdt: string; totalUsdt: string | null; profitUsdt: string | null; returnPct: string | null;
  available: Record<string, string>; feesUsdt: string; positions: Position[]; asOf: string;
}
export interface Rankings {
  asOf: string | null; stale: boolean; totalRows: number; rows: { rank: number; nickname: string; profitUsdt: string; returnPct: string | null }[];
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

// Work in units of 10^-8 so a balance shortcut can never round up beyond the available funds.
export function balancePortion(balance: string, percent: number, feeBasisPoints: number): string {
  const [whole, fraction = ''] = balance.split('.');
  const units = BigInt(whole + fraction.padEnd(8, '0').slice(0, 8));
  const portion = units * BigInt(percent * 100) / BigInt(10000 + feeBasisPoints);
  const digits = portion.toString().padStart(9, '0');
  return (digits.slice(0, -8) + '.' + digits.slice(-8)).replace(/\.?0+$/, '') || '0';
}

export const errorText = (error: unknown) => error instanceof ApiFailure ? error.message : '서버 연결을 확인해 주세요.';

// Keep decimal strings intact, including quantities too small for the usual price display.
export function decimal(value: string | null | undefined): string {
  if (value == null) return '—';
  const [whole, fraction] = value.split('.');
  return whole.replace(/\B(?=(\d{3})+(?!\d))/g, ',') + (fraction ? '.' + fraction : '');
}

export function usdt(value: string | null | undefined): string {
  return value == null ? '—' : decimal(value) + ' USDT';
}

const percentFormatter = new Intl.NumberFormat('ko-KR', { maximumFractionDigits: 4 });
export function formatReturn(value: string | null): string {
  return value === null ? '—' : percentFormatter.format(value as Intl.StringNumericLiteral) + '%';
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
        if (!controller.signal.aborted) setState(previous => ({ key, value: previous.key === key ? previous.value : undefined, error: errorText(failure) }));
      } finally {
        if (interval && !controller.signal.aborted) timer = window.setTimeout(load, interval);
      }
    }
    load();
    return () => { controller.abort(); window.clearTimeout(timer); };
  }, [url, key, revision, interval]);
  return state.key === key && url ? state : {};
}
