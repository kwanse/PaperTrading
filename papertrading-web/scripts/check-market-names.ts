import { readFile } from 'node:fs/promises';
import { marketNames } from '../src/features/market-search/marketNames.ts';

async function readPairs(): Promise<unknown> {
  const file = process.argv[2];
  if (file) return JSON.parse(await readFile(file, 'utf8'));
  const response = await fetch('http://127.0.0.1:8080/api/markets/symbols');
  if (!response.ok) throw new Error(`수집 목록 조회 실패 (HTTP ${response.status})`);
  return response.json();
}

const pairs = await readPairs();
if (!Array.isArray(pairs) || !pairs.length) throw new Error('수집 종목 목록이 비어 있거나 형식이 올바르지 않습니다.');
const missing: string[] = [];
for (const pair of pairs) {
  if (typeof pair !== 'string' || !pair.endsWith('USDT') || pair.length <= 4) {
    throw new Error(`예상하지 못한 거래쌍: ${pair}`);
  }
  const name = marketNames.get(pair.slice(0, -4))?.[0] ?? '';
  if (!/[가-힣]/u.test(name)) missing.push(pair);
}
if (missing.length) throw new Error(`한글명이 없는 거래쌍: ${missing.join(', ')}`);
console.log(`수집 종목 ${pairs.length}개의 한글명을 확인했습니다.`);
