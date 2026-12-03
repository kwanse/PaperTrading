import { useEffect, useMemo, useState } from 'react';
import { useOverviewSymbols } from '../market/MarketCatalogContext';
import { assetForPair } from '../market/liveProtocol';
import { mockCoins, type MarketAsset } from '../market/market';
import { isLiveMarket } from '../market/useMarketFeed';

export function useSearchCatalog(open: boolean) {
  const overview = useOverviewSymbols();
  const liveAssets = useMemo(() => overview?.map(assetForPair), [overview]);
  const [assets, setAssets] = useState<MarketAsset[]>([]);
  const [status, setStatus] = useState<'loading' | 'ready' | 'error'>('loading');

  useEffect(() => {
    if (!open || !isLiveMarket || overview !== null) return;
    const controller = new AbortController();
    setStatus('loading');
    async function load() {
      try {
        const response = await fetch('/api/markets/symbols', { signal: controller.signal });
        if (!response.ok) throw new Error(`종목 목록 조회 실패 (HTTP ${response.status})`);
        const pairs: string[] = await response.json();
        if (controller.signal.aborted) return;
        setAssets(pairs.map(assetForPair));
        setStatus('ready');
      } catch {
        if (!controller.signal.aborted) setStatus('error');
      }
    }
    void load();
    return () => controller.abort();
  }, [open, overview]);

  if (!isLiveMarket) return { assets: mockCoins, status: 'ready' as const };
  if (liveAssets) return { assets: liveAssets, status: 'ready' as const };
  return { assets, status };
}
