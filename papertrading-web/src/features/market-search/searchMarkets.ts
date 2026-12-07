import type { MarketAsset } from '../market/market';
import type { Currency } from '../market/liveProtocol';
import { marketNames } from './marketNames.ts';

function normalize(value: string) {
  return value.normalize('NFKC').toLowerCase().replace(/\s+/gu, '');
}

function relevance(asset: MarketAsset, query: string, quote: Currency) {
  const symbol = normalize(asset.symbol);
  const pair = quote.toLowerCase();
  if (query === symbol || query === symbol + pair || query === symbol + '/' + pair) return 0;

  const names = [asset.name, asset.englishName, ...(marketNames.get(asset.symbol) ?? [])];
  const terms = [symbol, ...names.map(normalize)];
  if (terms.includes(query)) return 0;
  if (terms.some(term => term.startsWith(query))) return 1;
  if (terms.some(term => term.includes(query))) return 2;
  return Infinity;
}

export function matchesMarket(asset: MarketAsset, input: string, quote: Currency) {
  const query = normalize(input);
  return !query || Number.isFinite(relevance(asset, query, quote));
}

export function searchMarkets<T extends MarketAsset>(assets: readonly T[], input: string, quote: Currency) {
  const query = normalize(input);
  if (!query) return [...assets];
  return assets.map(asset => ({ asset, rank: relevance(asset, query, quote) }))
    .filter(match => Number.isFinite(match.rank))
    .sort((a, b) => a.rank - b.rank || a.asset.symbol.localeCompare(b.asset.symbol, 'en'))
    .map(match => match.asset);
}
