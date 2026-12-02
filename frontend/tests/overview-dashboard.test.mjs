import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import { test } from 'node:test'
import { monthOrderComparison } from '../src/utils/overviewComparison.js'

test('month-to-date orders compare against the same period in the previous month', () => {
  assert.deepEqual(monthOrderComparison(120, 100), {
    current: 120,
    previous: 100,
    change: 20,
    growth: 20,
  })
  assert.deepEqual(monthOrderComparison(75, 100), {
    current: 75,
    previous: 100,
    change: -25,
    growth: -25,
  })
})

test('a zero previous period is reported without a misleading percentage', () => {
  assert.deepEqual(monthOrderComparison(8, 0), {
    current: 8,
    previous: 0,
    change: 8,
    growth: null,
  })
})

test('overview keeps daily metrics without forecasts, order trend or admin ranking', async () => {
  const overview = await readFile(new URL('../src/views/dashboard/Overview.vue', import.meta.url), 'utf8')
  assert.doesNotMatch(overview, /站点收录趋势|快捷任务/)
  assert.match(overview, /今日风控订单/)
  assert.match(overview, /overview\.value\.today_risk_orders/)
  assert.doesNotMatch(overview, /今日新增站点/)
  assert.match(overview, /今日去重订单/)
  assert.match(overview, /今日有效去重/)
  assert.match(overview, /昨日去重订单/)
  assert.match(overview, /昨日有效去重/)
  assert.doesNotMatch(overview, /本月趋势预测|本月去重订单预测|本月成交金额预测/)
  assert.doesNotMatch(overview, /去重订单与交易趋势|管理员订单贡献/)
  assert.doesNotMatch(overview, /getCharts|orderTrendOption|adminRanking/)
  assert.doesNotMatch(overview, /来源、支付卡、订单站点/)
})

test('overview surfaces commission totals and explains their composition', async () => {
  const overview = await readFile(new URL('../src/views/dashboard/Overview.vue', import.meta.url), 'utf8')
  const details = await readFile(new URL('../src/components/RevenueRowDetails.vue', import.meta.url), 'utf8')
  assert.match(overview, /组员总提成/)
  assert.match(overview, /组长总提成/)
  assert.match(overview, /leader_personal_commission_rmb/)
  assert.doesNotMatch(overview, /revenue-summary-grid|revenueSummaryCards/)
  assert.match(overview, /RevenueRowDetails/)
  assert.match(overview, /classification_breakdown/)
  assert.match(overview, /category_breakdown/)
  assert.doesNotMatch(overview, /customer_country_breakdown/)
  assert.match(overview, /普通 \{\{ formatCommission\(row\.regular_commission_rmb\) \}\}/)
  assert.match(overview, /批量 \{\{ formatCommission\(row\.batch_site_commission_rmb\) \}\}/)
  assert.match(overview, /特殊通道 \{\{ formatCommission\(row\.special_channel_commission_rmb\) \}\}/)
  assert.match(overview, /小组特殊通道提成', value: formatCommission\(row\.leader_special_channel_commission_rmb\)/)
  assert.match(overview, /小组 \{\{ formatCommission\(row\.leader_commission_rmb\) \}\}/)
  assert.match(overview, /个人 \{\{ formatCommission\(row\.leader_personal_commission_rmb\) \}\}/)
  assert.match(overview, /personalDetails/)
  assert.match(overview, /leaderDetails/)
  assert.match(overview, /monthlyDetails/)
  assert.match(details, /订单站点归属/)
  assert.match(details, /按去重订单分类占比/)
  assert.match(details, /站点商品分类明细/)
  assert.match(details, /按当前筛选范围内的去重订单占比/)
  assert.match(details, /item\.order_count/)
  assert.doesNotMatch(details, /按站点分类标签占比/)
  assert.match(details, /PieChart/)
  assert.match(details, /categoryChartOption/)
  assert.doesNotMatch(details, /客户国家占比|countryChartOption|countryBreakdown/)
})

test('personal and leader performance use all-site conversion metrics and admin-only leader visibility', async () => {
  const overview = await readFile(new URL('../src/views/dashboard/Overview.vue', import.meta.url), 'utf8')
  assert.match(overview, /label="所有站点"/)
  assert.match(overview, /row\.order_conversion_rate/)
  assert.match(overview, /row\.site_conversion_rate/)
  assert.match(overview, /row\.hundred_site_conversion_rate/)
  assert.match(overview, /const canViewLeaderSummary = computed\(\(\) => isAdmin\.value\)/)
  assert.doesNotMatch(overview, /canViewLeaderSummary[\s\S]{0,120}ROLE_OPERATOR/)
})

test('overview shows RMB, separate batch rates, synced order counts and an admin server summary', async () => {
  const overview = await readFile(new URL('../src/views/dashboard/Overview.vue', import.meta.url), 'utf8')
  assert.equal((overview.match(/回款后成功金额（RMB）.*row\.recovered_successful_amount_rmb/g) || []).length, 3)
  assert.match(overview, /批量百站转化率.*row\.batch_hundred_site_conversion_rate/)
  assert.match(overview, /特殊通道有效去重订单', value: formatNumber\(row\.synced_special_channel_orders\)/)
  assert.match(overview, /特殊通道入账订单', value: formatNumber\(row\.special_channel_orders\)/)
  assert.match(overview, /v-if="isAdmin" label="服务器订单" name="servers"/)
  assert.match(overview, /server_order_summary/)
  assert.doesNotMatch(overview, /server_btkey|bt_password|ssh_config/)
})

test('personal and monthly columns enable local sorting without changing the default order', async () => {
  const overview = await readFile(new URL('../src/views/dashboard/Overview.vue', import.meta.url), 'utf8')
  for (const [tab, textFields, numericFields] of [
    ['personal', ['user_group', 'real_name'], [
      'site_count', 'valid_deduplicated_orders', 'order_conversion_rate', 'site_conversion_rate',
      'hundred_site_conversion_rate', 'batch_hundred_site_conversion_rate', 'successful_amount',
      'recovered_successful_amount', 'recovered_successful_amount_rmb', 'total_member_commission_rmb',
    ]],
    ['monthly', ['site_month', 'user_group', 'real_name'], [
      'site_count', 'valid_deduplicated_orders', 'order_conversion_rate', 'successful_amount', 'recovered_successful_amount_rmb',
    ]],
  ]) {
    const pane = overview.split(`name="${tab}">`)[1].split('</el-tab-pane>')[0]
    for (const field of textFields) assert.match(pane, new RegExp(`prop="${field}"[^>]* sortable`))
    for (const field of numericFields) assert.ok(pane.includes(`revenueNumericSort('${field}'`))
    assert.doesNotMatch(pane, /default-sort|sortable="custom"/)
  }
})
