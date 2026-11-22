import assert from 'node:assert/strict';
import { test } from 'node:test';
import { createInitialAccount, executeMarketOrder } from './trading.ts';
import type { MarketOrder } from './trading.ts';

function createOrder(overrides: Partial<MarketOrder> = {}): MarketOrder {
  return {
    id: 'test-order', symbol: 'BTC', side: 'buy', quantity: 0.01,
    price: 134600000, createdAt: '2026-11-17T12:00:00.000Z', ...overrides,
  };
}

test('buy updates cash, weighted cost and history without mutating the previous account', () => {
  const initial = createInitialAccount();
  const result = executeMarketOrder(initial, createOrder());
  assert.ok(result.success);
  assert.equal(result.account.cash, 3241327);
  assert.deepEqual(result.account.holdings.find((item) => item.symbol === 'BTC'), {
    symbol: 'BTC', quantity: 0.035, cost: 4446673,
  });
  assert.equal(result.account.trades[0].fee, 673);
  assert.equal(initial.cash, 4588000);
  assert.equal(initial.holdings[0].quantity, 0.025);
  assert.equal(initial.trades.length, 0);
});

test('partial sell pays proceeds minus fees and preserves the average acquisition cost', () => {
  const result = executeMarketOrder(createInitialAccount(), createOrder({ side: 'sell', quantity: 0.01 }));
  assert.ok(result.success);
  assert.equal(result.account.cash, 5933327);
  const holding = result.account.holdings.find((item) => item.symbol === 'BTC');
  assert.equal(holding?.quantity, 0.015);
  assert.equal(holding?.cost, 1860000);
});

test('selling the full holding removes it and retains the other positions', () => {
  const result = executeMarketOrder(createInitialAccount(), createOrder({ side: 'sell', quantity: 0.025 }));
  assert.ok(result.success);
  assert.equal(result.account.cash, 7951317);
  assert.equal(result.account.holdings.some((item) => item.symbol === 'BTC'), false);
  assert.equal(result.account.holdings.length, 2);
});

test('buying a new coin adds one position', () => {
  const result = executeMarketOrder(createInitialAccount(), createOrder({ symbol: 'XRP', price: 3180, quantity: 10 }));
  assert.ok(result.success);
  assert.deepEqual(result.account.holdings.find((item) => item.symbol === 'XRP'), {
    symbol: 'XRP', quantity: 10, cost: 31816,
  });
});

test('repeated order IDs do not debit the account twice', () => {
  const order = createOrder();
  const first = executeMarketOrder(createInitialAccount(), order);
  assert.ok(first.success);
  const second = executeMarketOrder(first.account, order);
  assert.ok(second.success);
  assert.equal(second.account, first.account);
  assert.equal(second.account.trades.length, 1);
});

test('insufficient cash or holdings cannot create a trade', () => {
  const initial = createInitialAccount();
  const tooExpensive = executeMarketOrder(initial, createOrder({ quantity: 1 }));
  const insufficientHoldings = executeMarketOrder(initial, createOrder({ side: 'sell', quantity: 0.026 }));
  assert.deepEqual(tooExpensive, { success: false, message: '주문 가능한 원화가 부족합니다.' });
  assert.deepEqual(insufficientHoldings, { success: false, message: '보유 수량이 부족합니다.' });
  assert.equal(initial.cash, 4588000);
  assert.equal(initial.trades.length, 0);
});

test('invalid quantities, excessive precision and orders below the minimum are rejected', () => {
  for (const quantity of [0, -1, NaN, Infinity, 0.000000001, 0.00001]) {
    assert.equal(executeMarketOrder(createInitialAccount(), createOrder({ quantity })).success, false);
  }
});

test('cash validation includes the trading fee', () => {
  const initial = { ...createInitialAccount(), cash: 1346000 };
  const result = executeMarketOrder(initial, createOrder());
  assert.deepEqual(result, { success: false, message: '주문 가능한 원화가 부족합니다.' });
});

test('a complete buy and sell cycle loses exactly the two fees at a fixed price', () => {
  const first = executeMarketOrder(createInitialAccount(), createOrder({ symbol: 'XRP', price: 3180, quantity: 10 }));
  assert.ok(first.success);
  const second = executeMarketOrder(first.account, createOrder({
    id: 'sell-order', symbol: 'XRP', price: 3180, quantity: 10, side: 'sell',
  }));
  assert.ok(second.success);
  assert.equal(second.account.cash, createInitialAccount().cash - 32);
  assert.deepEqual(second.account.holdings, createInitialAccount().holdings);
});
