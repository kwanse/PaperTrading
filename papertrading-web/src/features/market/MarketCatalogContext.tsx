import { createContext, useCallback, useContext, useState, type ReactNode } from 'react';

type Catalog = readonly string[] | null;
const Symbols = createContext<Catalog>(null);
const PublishSymbols = createContext<((symbols: Catalog) => void) | null>(null);

export function MarketCatalogProvider({ children }: { children: ReactNode }) {
  const [symbols, setSymbols] = useState<Catalog>(null);
  const publish = useCallback((next: Catalog) => {
    setSymbols(previous => {
      if (previous && next && previous.length === next.length && next.every((symbol, i) => symbol === previous[i])) {
        return previous;
      }
      return next;
    });
  }, []);
  return <PublishSymbols.Provider value={publish}>
    <Symbols.Provider value={symbols}>{children}</Symbols.Provider>
  </PublishSymbols.Provider>;
}

export const useOverviewSymbols = () => useContext(Symbols);
export const usePublishSymbols = () => useContext(PublishSymbols);
