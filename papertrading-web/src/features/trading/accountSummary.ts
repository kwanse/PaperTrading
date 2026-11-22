import type { Coin } from '../market/market';
import type { Account } from './trading';
import { INITIAL_CAPITAL } from './trading';

export function getAccountSummary(account: Account, coins: Coin[]) {
  const positions = account.holdings.flatMap((holding) => {
    const coin = coins.find((item) => item.symbol === holding.symbol);
    if (!coin) return [];
    const value = Math.round(holding.quantity * coin.price);
    const profit = value - holding.cost;
    return [{ ...holding, coin, value, profit, returnRate: holding.cost > 0 ? profit / holding.cost * 100 : 0 }];
  });
  const investmentValue = positions.reduce((sum, position) => sum + position.value, 0);
  const totalValue = account.cash + investmentValue;
  const totalProfit = totalValue - INITIAL_CAPITAL;
  return { positions, investmentValue, totalValue, totalProfit, returnRate: totalProfit / INITIAL_CAPITAL * 100 };
}
