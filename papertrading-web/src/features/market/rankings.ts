import type { Coin } from './market';

export const RANKING_LIMIT = 10;
export type RankingCategory = 'hot' | 'gainers' | 'losers';

export function rankCoins(coins: readonly Coin[], category: RankingCategory): Coin[] {
  const candidates = coins.filter((coin) => {
    if (category === 'gainers') return coin.change > 0;
    if (category === 'losers') return coin.change < 0;
    return true;
  });

  return candidates.sort((first, second) => {
    let difference = second.volume - first.volume;
    if (category === 'gainers') difference = second.change - first.change;
    if (category === 'losers') difference = first.change - second.change;
    return difference || first.symbol.localeCompare(second.symbol, 'en');
  }).slice(0, RANKING_LIMIT);
}
