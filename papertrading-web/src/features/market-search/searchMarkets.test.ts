import test from 'node:test';
import assert from 'node:assert/strict';
import { marketAsset } from '../market/market.ts';
import { marketNames } from './marketNames.ts';
import { searchMarkets } from './searchMarkets.ts';

const assets = ['WBTC', 'BCH', 'BTC', 'AI', 'AIGENSYN', 'USDC', '币安人生'].map(marketAsset);
const symbolsFor = (query: string) => searchMarkets(assets, query, 'USDT').map(asset => asset.symbol);

test('Korean names and aliases rank exact, prefix, then substring matches', () => {
  assert.deepEqual(symbolsFor('비트코인'), ['BTC', 'BCH', 'WBTC']);
  assert.equal(symbolsFor('비트')[0], 'BTC');
  assert.equal(symbolsFor(' 비트 코인 '.normalize('NFD'))[0], 'BTC');
  assert.equal(symbolsFor('젠신')[0], 'AIGENSYN');
  assert.equal(symbolsFor('슬리플리스')[0], 'AI');
  assert.equal(symbolsFor('바이낸스 인생')[0], '币安人生');
});

test('base symbols, trading pairs and English names work without matching every quote currency', () => {
  for (const term of ['btc', 'Bitcoin', ' bTc / uSdT ', 'btcusdt']) assert.equal(symbolsFor(term)[0], 'BTC');
  assert.deepEqual(symbolsFor('usd'), ['USDC']);
  assert.deepEqual(searchMarkets(assets, 'btc/krw', 'KRW').map(asset => asset.symbol), ['BTC']);
});

test('the supplied catalog decides membership, including listings without a name or quote', () => {
  assert.deepEqual(symbolsFor('솔라나'), []);
  assert.deepEqual(symbolsFor(''), assets.map(asset => asset.symbol));
  const added = marketAsset('NEWLISTING');
  assert.equal(added.name, added.symbol);
  assert.deepEqual(searchMarkets([added], 'newlistingusdt', 'USDT'), [added]);
});

test('every catalog entry can be found by its Korean display name', () => {
  const catalog = Array.from(marketNames.keys(), marketAsset);
  for (const asset of catalog) {
    assert.match(asset.name, /[가-힣]/u, asset.symbol);
    const matches = searchMarkets(catalog, asset.name, 'USDT');
    assert.ok(matches.slice(0, 5).some(result => result.symbol === asset.symbol), asset.symbol);
  }
});
