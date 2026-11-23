import type { Currency, MarketStatus, Rate } from './liveProtocol';
import type { ConnectionState } from './useMarketFeed';
import { formatPrice } from '../../shared/format';

export function CurrencySwitch({ value, onChange }: { value: Currency; onChange: (value: Currency) => void }) {
  return <div className="currency-switch" role="group" aria-label="표시 통화">
    {(['USDT', 'KRW'] as const).map((currency) => <button key={currency}
      aria-pressed={value === currency} className={value === currency ? 'active' : ''}
      onClick={() => onChange(currency)}>{currency}</button>)}
  </div>;
}

export function MarketConnection({ connection, status, rate, currency }: {
  connection: ConnectionState; status?: MarketStatus; rate?: Rate | null; currency: Currency;
}) {
  let label = '실시간 시세 연결 중';
  if (connection === 'reconnecting') label = '서버 연결이 끊겼습니다. 재연결 중';
  if (connection === 'error') label = '시세를 구독할 수 없습니다';
  if (connection === 'connected' && status) {
    if (!status.enabled) label = '시세 수집이 꺼져 있습니다';
    else if (!status.storageHealthy) label = '저장 지연 · 데이터 복구 중';
    else if (!status.binance) label = '바이낸스 재연결 중 · 마지막 수신 시세';
    else if (currency === 'KRW' && (!status.upbit || !rate)) label = '테더 원화 가격 연결 중';
    else label = '바이낸스 실시간 시세';
  }
  const ready = connection === 'connected' && status?.binance && status.storageHealthy
    && (currency === 'USDT' || (status.upbit && rate));
  return <div className={`market-connection ${ready ? 'ready' : ''}`} role="status">
    <span><i />{label}</span>
    <span>{currency === 'KRW' && rate ? `1 USDT ≈ ${formatPrice(rate.price, 'KRW')} KRW · 업비트 테더`
      : 'USDT 기준 · 바이낸스 현물'}</span>
  </div>;
}
