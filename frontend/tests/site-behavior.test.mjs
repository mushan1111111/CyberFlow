import assert from 'node:assert/strict'
import test from 'node:test'
import {
  aggregateSites, behaviorCsv, behaviorRate, behaviorSummary, indexStatus, indexStatusKey,
  matchesComparison, matchesSiteFilters, parseUaTokens, sortSites, summarizeByServer,
} from '../src/utils/siteBehavior.js'

const rows = [
  { domain: 'example.com', machine: 'server-a', requests: 100, botRequests: 30, cartRequests: 5, checkoutRequests: 2,
    orderCompletedRequests: 2, orderCount: 3, adminName: 'Alice', builderUsername: 'yg001', userGroup: 'A',
    themeName: 'Shopty', indexCount: 120, indexedAt: '2026-11-27' },
  { domain: 'example.com', machine: 'server-b', requests: 50, botRequests: 10, cartRequests: 1, checkoutRequests: 1,
    orderCompletedRequests: 1, orderCount: 3, adminName: 'Alice', builderUsername: 'yg001', userGroup: 'A',
    themeName: 'Shopty', indexCount: 120, indexedAt: '2026-11-27' },
  { domain: 'shop.example.org', machine: 'server-a', requests: 200, botRequests: 120, cartRequests: 20, checkoutRequests: 15,
    orderCompletedRequests: 5, orderCount: 0, adminName: 'Bob', builderUsername: 'yg002', userGroup: 'B',
    themeName: null, indexCount: 0, indexedAt: '2026-11-20' },
  { domain: 'empty.example.net', machine: 'server-a', requests: 0, botRequests: 0, cartRequests: 0, checkoutRequests: 0,
    orderCompletedRequests: 0, orderCount: 0, adminName: null, builderUsername: 'Zed', userGroup: null,
    themeName: 'X', indexCount: null, indexedAt: null },
]

test('summary and rates divide request counts and tolerate zero denominators', () => {
  assert.equal(behaviorRate(5, 100), 0.05)
  assert.equal(behaviorRate(0, 0), null)
  const summary = behaviorSummary([{ requests: 100, cartRequests: 10, checkoutRequests: 4, orderCompletedRequests: 2 }])
  assert.deepEqual(summary, {
    requests: 100, botRequests: 0, cartRequests: 10, checkoutRequests: 4, orderCompletedRequests: 2,
    cartRate: 0.1, checkoutRate: 0.4, orderRate: 0.5,
  })
})

test('domain grouping merges source servers, keeps site metadata, and recomputes rates', () => {
  const merged = aggregateSites(rows, 'domain')
  const example = merged.find(row => row.domain === 'example.com')
  assert.equal(example.machineCount, 2)
  assert.equal(example.requests, 150)
  assert.equal(example.botRequests, 40)
  assert.equal(example.cartRequests, 6)
  assert.equal(example.checkoutRequests, 3)
  assert.equal(example.orderCompletedRequests, 3)
  assert.equal(example.orderCount, 3) // domain-level orders are not summed across servers
  assert.equal(example.orderDiff, 0)
  assert.equal(example.orderRate, 1)
  assert.equal(example.cartRate, 0.04)
  assert.equal(example.checkoutRate, 0.5)
  assert.equal(example.owner, 'Alice')
  assert.equal(example.userGroup, 'A')
  assert.equal(example.themeName, 'Shopty')
  assert.equal(example.indexCount, 120)
  const empty = merged.find(row => row.domain === 'empty.example.net')
  assert.equal(empty.cartRate, null)
  assert.equal(empty.owner, 'Zed')
  assert.equal(empty.indexedAt, null)
})

test('server grouping keeps one row per machine and defaults rate to null without requests', () => {
  const kept = aggregateSites(rows, 'server')
  assert.equal(kept.length, 4)
  assert.ok(kept.every(row => row.machineCount === 1))
  assert.equal(kept[0].machine, 'server-a')
  assert.equal(kept[0].owner, 'Alice')
  assert.equal(kept[3].cartRate, null)
})

test('site filters cover domain, owner, theme, machine and indexing status', () => {
  const [example, , shop, empty] = rows
  assert.equal(matchesSiteFilters(example, { domain: '  EXAMPLE.com ' }), true)
  assert.equal(matchesSiteFilters(example, { owner: 'ali' }), true)
  assert.equal(matchesSiteFilters(example, { theme: 'shop' }), true)
  assert.equal(matchesSiteFilters(example, { machine: 'server-a' }), true)
  assert.equal(matchesSiteFilters(example, { machine: 'server-b' }), false)
  assert.equal(matchesSiteFilters(example, { owner: 'zed' }), false)
  assert.equal(matchesSiteFilters(shop, { indexStatus: 'indexed' }), false)
  assert.equal(matchesSiteFilters(shop, { indexStatus: 'unindexed' }), true)
  assert.equal(matchesSiteFilters(empty, { indexStatus: 'missing' }), true)
  assert.equal(matchesSiteFilters(empty, {}), true)
})

test('comparison filters run on aggregated log completion and database order counts', () => {
  const merged = aggregateSites(rows, 'domain')
  const byDomain = Object.fromEntries(merged.map(row => [row.domain, row]))
  assert.equal(matchesComparison(byDomain['example.com'], 'completed'), true)
  assert.equal(matchesComparison(byDomain['example.com'], 'ordered'), true)
  assert.equal(matchesComparison(byDomain['example.com'], 'more'), false)
  assert.equal(matchesComparison(byDomain['shop.example.org'], 'more'), true)
  assert.equal(matchesComparison(byDomain['shop.example.org'], 'ordered'), false)
  assert.equal(matchesComparison(byDomain['empty.example.net'], 'completed'), false)
  assert.equal(matchesComparison(byDomain['example.com'], ''), true)
})

test('sorting covers numeric, rate, owner and text columns with a stable fallback', () => {
  const aggregated = aggregateSites(rows, 'domain')
  assert.deepEqual(sortSites(aggregated, 'checkoutRequests', 'descending').map(row => row.domain),
    ['shop.example.org', 'example.com', 'empty.example.net'])
  assert.deepEqual(sortSites(aggregated, 'cartRate', 'descending').map(row => row.domain),
    ['shop.example.org', 'example.com', 'empty.example.net'])
  assert.deepEqual(sortSites(aggregated, 'domain', 'ascending').map(row => row.domain),
    ['empty.example.net', 'example.com', 'shop.example.org'])
  assert.deepEqual(sortSites(aggregated, 'owner', 'ascending').map(row => row.owner), ['Alice', 'Bob', 'Zed'])
})

test('manual UA tokens split on newlines and common separators without duplicates', () => {
  assert.deepEqual(parseUaTokens('probe-image-size\naxios, ShopifyHubCollector，ccrawl；AHC/2.1'),
    ['probe-image-size', 'axios', 'ShopifyHubCollector', 'ccrawl', 'AHC/2.1'])
  assert.deepEqual(parseUaTokens('  probe-image-size  \n\n probe-image-size '), ['probe-image-size'])
  assert.deepEqual(parseUaTokens(''), [])
})

test('server summary aggregates indexing and funnel metrics and ignores rows without a server', () => {
  const summarized = summarizeByServer([
    ...rows,
    { domain: 'orders-only.example', machine: null, requests: 0, cartRequests: 0, checkoutRequests: 0,
      orderCompletedRequests: 0, orderCount: 5, indexedAt: null, indexCount: null },
  ])
  const serverA = summarized.find(row => row.machine === 'server-a')
  assert.equal(summarized.length, 2)
  assert.equal(serverA.sites, 3)
  assert.equal(serverA.indexedSites, 1)
  assert.equal(serverA.indexTotal, 120)
  assert.equal(serverA.requests, 300)
  assert.equal(serverA.cartRequests, 25)
  assert.equal(serverA.checkoutRequests, 17)
  assert.equal(serverA.orderCompletedRequests, 7)
  assert.equal(serverA.cartRate, behaviorRate(25, 300))
  assert.equal(serverA.checkoutRate, behaviorRate(17, 25))
  assert.equal(serverA.orderRate, behaviorRate(7, 17))
  assert.deepEqual(summarized.map(row => row.machine), ['server-a', 'server-b'])
})

test('indexing status distinguishes missing snapshots, zero and positive counts', () => {
  assert.equal(indexStatusKey({}), 'missing')
  assert.equal(indexStatus({}), '未采集')
  assert.equal(indexStatus({ indexedAt: '2026-11-20', indexCount: 0 }), '未收录')
  assert.equal(indexStatus({ indexedAt: '2026-11-20', indexCount: 42 }), '已收录')
})

test('CSV export adds ownership, indexing and order comparison columns with an Excel BOM', () => {
  const csv = behaviorCsv([
    { domain: 'example.com', machine: 'server, a', owner: 'Alice', userGroup: 'A', themeName: 'Shopty',
      indexCount: 120, indexedAt: '2026-11-27', requests: 10, botRequests: 1, cartRequests: 2, checkoutRequests: 2,
      orderCompletedRequests: 1, orderCount: 3, orderDiff: -2, orderRate: 0.5, cartRate: 0.2, checkoutRate: 1 },
    { domain: 'empty.example.net', machine: 'server-b', owner: 'Zed', userGroup: null, themeName: 'X',
      indexCount: null, indexedAt: null, logCovered: false, requests: 0, botRequests: 0, cartRequests: 0,
      checkoutRequests: 0, orderCompletedRequests: 0, orderCount: 0, orderDiff: 0, orderRate: null,
      cartRate: null, checkoutRate: null },
  ], 'server')
  const lines = csv.split('\r\n')
  assert.ok(csv.startsWith('\ufeff域名,'))
  assert.ok(lines[0].includes('日志覆盖') && lines[0].includes('下单完成') && lines[0].includes('实际订单'))
  assert.ok(lines[1].includes('"server, a"'))
  assert.ok(lines[1].startsWith('example.com,有,'))
  assert.ok(lines[1].includes('Alice,A组,Shopty,已收录,120'))
  assert.ok(lines[1].includes('2,2,1,3,-2,20.00%,100.00%,50.00%'))
  assert.ok(lines[2].startsWith('empty.example.net,无,'))
  assert.ok(lines[2].includes('Zed,未分组,X,未采集,'))
  assert.ok(lines[2].endsWith(',,,'))
})
