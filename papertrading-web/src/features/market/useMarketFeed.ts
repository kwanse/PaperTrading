import { useCallback, useEffect, useRef, useState } from 'react';
import { applyTradeUpdate, matchesSelection, mergeCandles } from './liveProtocol';
import type {
  CandlePage, Currency, DetailMessage, MarketFrame, MarketOverviewFrame, MarketSelection,
} from './liveProtocol';

export const isLiveMarket = import.meta.env.VITE_MARKET_MODE !== 'mock';
export type ConnectionState = 'connecting' | 'connected' | 'reconnecting' | 'error';

function socketAddress() {
  const url = new URL('/ws/market', window.location.href);
  url.protocol = window.location.protocol === 'https:' ? 'wss:' : 'ws:';
  return url.toString();
}

function subscribe(request: object, receive: (message: unknown) => void,
  onState: (state: ConnectionState) => void) {
  let stopped = false;
  let socket: WebSocket;
  let retries = 0;
  let retryTimer: ReturnType<typeof setTimeout>;
  let watchdog: ReturnType<typeof setInterval>;
  let receivedAt = Date.now();

  function connect() {
    socket = new WebSocket(socketAddress());
    const current = socket;
    socket.onopen = () => {
      if (stopped) return;
      receivedAt = Date.now();
      current.send(JSON.stringify(request));
    };
    socket.onmessage = (event) => {
      if (stopped || current !== socket) return;
      try {
        const message = JSON.parse(event.data);
        if (message.type === 'error') { onState('error'); stopped = true; current.close(); return; }
        receivedAt = Date.now();
        retries = 0;
        onState('connected');
        if (message.type !== 'heartbeat') receive(message);
      } catch {
        onState('error');
        current.close();
      }
    };
    socket.onerror = () => current.close();
    socket.onclose = () => {
      if (stopped || current !== socket) return;
      onState('reconnecting');
      retryTimer = setTimeout(connect, Math.min(30000, 1000 * 2 ** retries++) + Math.random() * 500);
    };
  }

  connect();
  watchdog = setInterval(() => { if (Date.now() - receivedAt > 10000) socket.close(); }, 5000);
  return () => { stopped = true; clearTimeout(retryTimer); clearInterval(watchdog); socket.close(); };
}

export function useCurrency() {
  const [currency, setValue] = useState<Currency>(() => {
    try { return localStorage.getItem('market-currency') === 'KRW' ? 'KRW' : 'USDT'; }
    catch { return 'USDT'; }
  });
  function setCurrency(next: Currency) {
    setValue(next);
    try { localStorage.setItem('market-currency', next); }
    catch { /* Currency selection still works when browser storage is disabled. */ }
  }
  return [currency, setCurrency] as const;
}

export function useMarketFeed(selection: MarketSelection) {
  const { symbol, currency, interval } = selection;
  const [frame, setFrame] = useState<MarketFrame | null>(null);
  const [connection, setConnection] = useState<ConnectionState>('connecting');
  const [history, setHistory] = useState<CandlePage | null>(null);
  const [historyError, setHistoryError] = useState('');
  const [loading, setLoading] = useState(false);
  const request = useRef<AbortController>();
  const generation = useRef(0);

  useEffect(() => {
    generation.current += 1;
    request.current?.abort();
    setFrame(null); setHistory(null); setHistoryError(''); setLoading(false); setConnection('connecting');
    let sequence = 0;
    return subscribe({ symbol, currency, interval }, (raw) => {
      const message = raw as DetailMessage;
      if (message.sequence <= sequence && message.type !== 'snapshot') return;
      if (!matchesSelection(message.payload, { symbol, currency, interval })) return;
      sequence = message.sequence;
      setFrame((previous) => {
        if (message.type === 'trade') return previous && applyTradeUpdate(previous, message.payload);
        const candles = message.type === 'snapshot' ? message.payload.candles
          : mergeCandles(previous?.candles ?? [], message.payload.candles);
        const visible = candles[0]?.time < message.payload.cutoff
          ? candles.filter((bar) => bar.time >= message.payload.cutoff) : candles;
        return { ...message.payload, candles: visible };
      });
    }, (state) => {
      setConnection(state);
      if (state !== 'connected') setFrame((previous) => previous ? { ...previous, book: null } : null);
    });
  }, [symbol, currency, interval]);

  useEffect(() => () => { generation.current += 1; request.current?.abort(); }, []);

  const loadOlder = useCallback(async (before: number) => {
    if (request.current && !request.current.signal.aborted) return;
    const controller = new AbortController();
    request.current = controller;
    const current = generation.current;
    setLoading(true); setHistoryError('');
    try {
      const params = new URLSearchParams({ currency, interval, before: String(before), limit: '300' });
      const response = await fetch(`/api/markets/${symbol}/candles?${params}`, { signal: controller.signal });
      if (!response.ok) throw new Error('과거 캔들을 불러오지 못했습니다. 잠시 후 다시 시도해 주세요.');
      const page: CandlePage = await response.json();
      if (current === generation.current && !controller.signal.aborted) setHistory(page);
    } catch (error) {
      if (!controller.signal.aborted && current === generation.current) {
        setHistoryError(error instanceof Error ? error.message : '과거 캔들 조회 오류');
      }
    } finally {
      if (request.current === controller) request.current = undefined;
      if (current === generation.current && !controller.signal.aborted) setLoading(false);
    }
  }, [symbol, currency, interval]);

  function returnToLive() {
    request.current?.abort(); setLoading(false); setHistory(null); setHistoryError('');
  }
  return { frame, connection, history, historyError, loading, loadOlder, returnToLive };
}

export function useMarketOverview(currency: Currency) {
  const [frame, setFrame] = useState<MarketOverviewFrame | null>(null);
  const [connection, setConnection] = useState<ConnectionState>('connecting');
  useEffect(() => {
    if (!isLiveMarket) return;
    setFrame(null); setConnection('connecting');
    return subscribe({ currency }, (raw) => {
      const message = raw as { type: string; payload: MarketOverviewFrame };
      if (message.type === 'overview') setFrame(message.payload);
    }, setConnection);
  }, [currency]);
  return { frame, connection };
}
