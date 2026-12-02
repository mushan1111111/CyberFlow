import assert from 'node:assert/strict'
import test from 'node:test'
import { rankingAmount, rankingDate, rankingParams } from '../src/utils/siteOrderRanking.js'

test('ranking filters preserve independent site and order dates when paging or sorting', () => {
  const filters = { domain: ' example.com ', adminName: ' owner ', userGroup: 'C', themeName: ' theme ', currency: 'usd', siteDateRange: ['2026-07-01', '2026-10-31'], orderDateRange: ['2026-11-01', '2026-11-05'] }
  assert.deepEqual(rankingParams(filters, 2, 20, 'successful_amount', 'asc'), {
    page: 2, size: 20, sortBy: 'successful_amount', sortOrder: 'asc', domain: 'example.com', adminName: 'owner', userGroup: 'C', themeName: 'theme', currency: 'USD',
    siteStartDate: '2026-07-01', siteEndDate: '2026-10-31', startDate: '2026-11-01', endDate: '2026-11-05',
  })
  assert.equal(rankingParams({ ...filters, orderDateRange: null, siteDateRange: [] }, 1, 20, 'total_orders', 'desc').startDate, undefined)
})

test('amounts keep currency identity and business dates do not shift timezone', () => {
  assert.equal(rankingAmount(669.35, 'USD'), '$669.35')
  assert.equal(rankingAmount(155.6, 'EUR'), 'EUR 155.60')
  assert.equal(rankingAmount(100, 'EUR,USD'), '100.00（多币种）')
  assert.equal(rankingAmount(null, null), '0.00')
  assert.equal(rankingDate('2026-07-08T00:00:00'), '2026-07-08')
  assert.equal(rankingDate(null), '—')
})
