export const INITIAL_CAPITAL = 10000000;
export const FEE_RATE = 0.0005;
export const MINIMUM_ORDER = 5000;
const QUANTITY_SCALE = 100000000;

export type OrderSide = 'buy' | 'sell';
export interface Holding { symbol: string; quantity: number; cost: number }
export interface Trade {
  id: string;
  symbol: string;
  side: OrderSide;
  quantity: number;
  price: number;
  amount: number;
  fee: number;
  createdAt: string;
}
export interface Account {
  cash: number;
  holdings: Holding[];
  trades: Trade[];
}
export interface MarketOrder {
  symbol: string;
  side: OrderSide;
  quantity: number;
  price: number;
  id: string;
  createdAt: string;
}
export type TradeResult = { success: true; account: Account } | { success: false; message: string };

export function createInitialAccount(): Account {
  return {
    cash: 4588000,
    holdings: [
      { symbol: 'BTC', quantity: 0.025, cost: 3100000 },
      { symbol: 'ETH', quantity: 0.4, cost: 1700000 },
      { symbol: 'SOL', quantity: 3, cost: 612000 },
    ],
    trades: [],
  };
}

export function truncateQuantity(quantity: number) {
  return Math.floor(quantity * QUANTITY_SCALE) / QUANTITY_SCALE;
}

export function orderTotals(quantity: number, price: number) {
  const amount = Math.round(quantity * price);
  const fee = Math.round(amount * FEE_RATE);
  return { amount, fee };
}

function validateOrder(account: Account, order: MarketOrder): string | undefined {
  if (!Number.isFinite(order.quantity) || order.quantity <= 0) return '주문 수량을 입력해주세요.';
  if (!Number.isFinite(order.price) || order.price <= 0) return '유효한 시세를 확인할 수 없습니다.';
  const units = order.quantity * QUANTITY_SCALE;
  if (Math.abs(units - Math.round(units)) > 0.00001) return '수량은 소수점 8자리까지 입력할 수 있습니다.';
  const { amount, fee } = orderTotals(order.quantity, order.price);
  if (amount < MINIMUM_ORDER) return '최소 주문 금액은 5,000 KRW입니다.';
  if (order.side === 'buy' && amount + fee > account.cash) return '주문 가능한 원화가 부족합니다.';
  const holding = account.holdings.find((item) => item.symbol === order.symbol);
  if (order.side === 'sell' && order.quantity > (holding?.quantity ?? 0)) return '보유 수량이 부족합니다.';
}

function updateHolding(holding: Holding, order: MarketOrder): Holding {
  const { amount, fee } = orderTotals(order.quantity, order.price);
  if (order.side === 'buy') {
    return {
      ...holding,
      quantity: Math.round((holding.quantity + order.quantity) * QUANTITY_SCALE) / QUANTITY_SCALE,
      cost: holding.cost + amount + fee,
    };
  }
  const quantity = Math.round((holding.quantity - order.quantity) * QUANTITY_SCALE) / QUANTITY_SCALE;
  return { ...holding, quantity, cost: holding.cost * (quantity / holding.quantity) };
}

// A UI demo only: the server will own fills, validation, precision, and balances in production.
export function executeMarketOrder(account: Account, order: MarketOrder): TradeResult {
  if (account.trades.some((trade) => trade.id === order.id)) return { success: true, account };
  const error = validateOrder(account, order);
  if (error) return { success: false, message: error };
  const existing = account.holdings.find((holding) => holding.symbol === order.symbol);
  const holding = existing ?? { symbol: order.symbol, quantity: 0, cost: 0 };
  const updated = updateHolding(holding, order);
  const holdings = account.holdings.filter((item) => item.symbol !== order.symbol);
  if (updated.quantity > 0) holdings.push(updated);
  const { amount, fee } = orderTotals(order.quantity, order.price);
  const cashChange = order.side === 'buy' ? -amount - fee : amount - fee;
  return {
    success: true,
    account: {
      cash: account.cash + cashChange,
      holdings,
      trades: [{ ...order, amount, fee }, ...account.trades],
    },
  };
}
