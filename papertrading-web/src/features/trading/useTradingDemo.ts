import { useRef, useState } from 'react';
import { mockCoins } from '../market/market';
import { createInitialAccount, executeMarketOrder } from './trading';
import type { OrderSide } from './trading';

export function useTradingDemo() {
  const [account, setAccount] = useState(createInitialAccount);
  const accountRef = useRef(account);
  const [favorites, setFavorites] = useState(['BTC', 'ETH', 'SOL']);

  function toggleFavorite(symbol: string) {
    setFavorites((current) => current.includes(symbol)
      ? current.filter((item) => item !== symbol)
      : [...current, symbol]);
  }

  function placeOrder(request: { symbol: string; side: OrderSide; quantity: number }) {
    const coin = mockCoins.find((item) => item.symbol === request.symbol);
    if (!coin) return { success: false as const, message: '종목을 찾을 수 없습니다.' };
    const result = executeMarketOrder(accountRef.current, {
      ...request,
      price: coin.price,
      id: crypto.randomUUID(),
      createdAt: new Date().toISOString(),
    });
    if (result.success) {
      accountRef.current = result.account;
      setAccount(result.account);
    }
    return result;
  }

  return { account, coins: mockCoins, favorites, toggleFavorite, placeOrder };
}

export type TradingDemo = ReturnType<typeof useTradingDemo>;
