import { useEffect, useState } from 'react';
import { applyOrder } from './orderUpdates';
import { decimal, type Portfolio, type Receipt } from './paperApi';

interface StreamState {
  member?: string;
  portfolio?: Portfolio;
  orders?: readonly Receipt[];
  disconnected?: boolean;
  latest?: Receipt;
  committedAt?: number;
}

export function orderMessage(order: Receipt) {
  const quantity = decimal(order.quantity) + ' ' + order.asset;
  if (order.status === 'PARTIALLY_FILLED') return '부분 체결 · 누적 ' + quantity;
  if (order.status === 'FILLED') return '체결 완료 · ' + quantity;
  if (order.status === 'CANCELED' && order.quote) return '잔여 주문 취소 · 누적 체결 ' + quantity;
  return order.message;
}

export function useOrderStream(member?: string) {
  const [state, setState] = useState<StreamState>({});
  useEffect(() => {
    if (!member) { setState({}); return; }
    let active = true;
    setState({ member });
    const stream = new EventSource('/api/trading/events');
    stream.addEventListener('portfolio', event => {
      if (active) {
        const portfolio: Portfolio = JSON.parse(event.data);
        setState(current => ({ ...current, member, portfolio }));
      }
    });
    stream.addEventListener('snapshot', event => {
      if (!active) return;
      const orders: Receipt[] = JSON.parse(event.data);
      setState(current => ({ ...current, member, orders }));
    });
    stream.addEventListener('order', event => {
      if (!active) return;
      const { order: receipt, committedAt }: { order: Receipt; committedAt?: number } = JSON.parse(event.data);
      setState(current => {
        const orders = applyOrder(current.orders ?? [], receipt);
        return orders === current.orders ? current : { ...current, member, orders, latest: receipt, committedAt };
      });
    });
    stream.onopen = () => { if (active) setState(current => ({ ...current, disconnected: false })); };
    stream.onerror = () => { if (active) setState(current => ({ ...current, disconnected: true })); };
    return () => { active = false; stream.close(); };
  }, [member]);
  useEffect(() => {
    if (!state.committedAt || state.member !== member) return;
    const start = state.committedAt - performance.timeOrigin;
    // Cross-machine wall clocks must agree for this end-to-end measurement.
    const frame = requestAnimationFrame(() => {
      if (start < 0 || start > performance.now()) return;
      performance.clearMeasures('paper.trading.commit.to.render');
      performance.measure('paper.trading.commit.to.render', { start, end: performance.now() });
    });
    return () => cancelAnimationFrame(frame);
  }, [member, state.member, state.committedAt, state.latest]);
  return member && state.member === member ? state : {};
}
