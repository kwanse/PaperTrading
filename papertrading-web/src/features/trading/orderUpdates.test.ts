import assert from 'node:assert/strict';
import { test } from 'node:test';
import type { Receipt } from './paperApi';
import { applyOrder } from './orderUpdates.ts';

const open: Receipt = {
  requestId: 'btc-1', asset: 'BTC', market: 'USDT', side: 'BUY', version: 1,
  quantity: '0', requestedQuantity: '3', remainingQuantity: '3', lastFillQuantity: '0',
  filled: false, status: 'OPEN', quote: null, message: '', feeKrw: '0', feeUsdt: '0',
  submittedAt: '2026-12-01T00:00:00Z', settledAt: '2026-12-01T00:00:00Z',
};
const partial: Receipt = { ...open, version: 2, status: 'PARTIALLY_FILLED',
  lastFillQuantity: '1', quantity: '1', remainingQuantity: '2' };

test('a partial fill received first remains visible after an older acceptance and a duplicate', () => {
  const orders = applyOrder([], partial);
  assert.equal(applyOrder(orders, open), orders);
  assert.equal(applyOrder(orders, partial), orders);
  assert.equal(orders[0].quantity, '1');
});

test('replayed fills and a cancellation update the same row with the cumulative quantity', () => {
  const next = { ...partial, version: 3, lastFillQuantity: '0.5', quantity: '1.5', remainingQuantity: '1.5' };
  const canceled: Receipt = { ...next, version: 4, status: 'CANCELED', lastFillQuantity: '0',
    remainingQuantity: '0', canceledQuantity: '1.5' };
  const result = [partial, next, partial, canceled, next].reduce(applyOrder, [open] as readonly Receipt[]);
  assert.deepEqual(result, [canceled]);
});
