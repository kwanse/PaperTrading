import type { Receipt } from './paperApi';

export function applyOrder(previous: readonly Receipt[], update: Receipt): readonly Receipt[] {
  const index = previous.findIndex(order => order.requestId === update.requestId);
  if (index < 0) return [update, ...previous];
  if (previous[index].version >= update.version) return previous;
  const next = [...previous];
  next[index] = update;
  return next;
}
