import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import { test } from 'node:test'
import { SourceTextModule, SyntheticModule } from 'node:vm'
import { parse, compileScript } from '@vue/compiler-sfc'
import * as vue from 'vue'
import { normalizeOrder } from '../src/utils/orderProducts.js'

const source = await readFile(new URL('../src/views/dashboard/OrderList.vue', import.meta.url), 'utf8')
const { descriptor } = parse(source)
const { content } = compileScript(descriptor, { id: 'order-platform-status-test' })
async function setup(overrides = {}, admin = true) {
  const calls = { lists: [] }
  const api = {
    async getOrders(params) { calls.lists.push(params); return { data: { list: [], total: 0 } } },
    async clearAllOrders() {},
    ...overrides,
  }
  const modules = {
    vue: { ...vue, onMounted() {} },
    'element-plus': { ElMessage: { success() {} }, ElMessageBox: {} },
    '@/api/dashboard': api,
    '@/api/crawler': { async getRevenueChannels() { return { data: ['StrangerPay'] } } },
    '@/store/user': { useUserStore: () => ({ userInfo: { roles: admin ? ['ROLE_ADMIN'] : ['ROLE_USER'] } }) },
    '@/utils/orderProducts': { normalizeOrder },
    '@/utils/sitePresentation': { formatSiteCategories() {}, groupTagStyle() {}, siteTagLabel() {}, siteTagType() {} },
    '@/composables/useSiteGroups': { useSiteGroups: () => ({ groupOptions: [], loadSiteGroups() {} }) },
  }
  const script = new SourceTextModule(content)
  await script.link(specifier => {
    const values = modules[specifier]
    assert.ok(values, `Unexpected import: ${specifier}`)
    return new SyntheticModule(Object.keys(values), function () {
      for (const [name, value] of Object.entries(values)) this.setExport(name, value)
    })
  })
  await script.evaluate()
  return { state: script.namespace.default.setup({}, { expose() {} }), calls }
}
test('platform flags use the API conventions and distinguish missing data', async () => {
  const { state } = await setup()
  assert.equal(state.platformFlagLabel(1), '是')
  assert.equal(state.platformFlagLabel(0), '否')
  assert.equal(state.platformFlagLabel('0', 0), '是')
  assert.equal(state.platformFlagLabel(1, 0), '否')
  assert.equal(state.platformFlagLabel(null), '未同步')
  assert.equal(state.platformFlagLabel(undefined), '—')
  assert.equal(state.platformFlagLabel(2), '未同步')
  assert.doesNotMatch(source, /英文名|审核操作|submitFraudReview|reviewOrderFraud/)
})

test('platform risk filter is sent to the backend and reset clears it', async () => {
  const { state, calls } = await setup()
  state.filters.riskStatus = 'RISK'
  await state.fetchData()
  assert.equal(calls.lists[0].riskStatus, 'RISK')
  assert.equal(calls.lists[0].fraudStatus, undefined)
  state.resetFilters()
  assert.equal(state.filters.riskStatus, '')
})

test('special shortcut requests deduped valid Visa orders without carrying risk filters', async () => {
  const { state, calls } = await setup()
  state.filters.specialChannelOnly = true
  state.filters.riskStatus = 'RISK'
  state.filters.isValid = 1
  state.filters.cardPlatform = 'AMEX'
  await state.fetchData()
  assert.equal(calls.lists[0].specialChannelOnly, true)
  assert.equal(calls.lists[0].isValid, 0)
  assert.equal(calls.lists[0].cardPlatform, 'VISA')
  assert.equal(calls.lists[0].riskStatus, undefined)
  state.resetFilters()
  assert.equal(state.filters.specialChannelOnly, false)
})

test('valid filter preserves zero and channel filter is restricted to administrators', async () => {
  const { state, calls } = await setup()
  state.filters.isValid = 0
  state.filters.paymentChannel = 'StrangerPay'
  state.filters.cardPlatform = 'VISA'
  await state.fetchData()
  assert.equal(calls.lists[0].isValid, 0)
  assert.equal(calls.lists[0].paymentChannel, 'StrangerPay')
  assert.equal(calls.lists[0].cardPlatform, 'VISA')
  state.resetFilters()
  assert.equal(state.filters.isValid, '')
  assert.equal(state.filters.paymentChannel, '')
  assert.equal(state.filters.cardPlatform, '')
  const member = await setup({}, false)
  member.state.filters.paymentChannel = 'StrangerPay'
  await member.state.fetchData()
  assert.equal(member.calls.lists[0].paymentChannel, undefined)
})

test('admin order response retains its concrete payment channel through row normalization', async () => {
  const { state } = await setup({
    async getOrders() { return { data: { list: [{ id: 1, user_group: 'A', payment_channel: 'fixture-channel', customer_ip: '2001:db8::1' }], total: 1 } } },
  }, true)
  await state.fetchData()
  assert.equal(state.isAdmin.value, true)
  assert.equal(state.tableData.value[0].payment_channel, 'fixture-channel')
  assert.equal(state.tableData.value[0].customer_ip, '2001:db8::1')
})

test('merchant number keeps leading zeros and long digits and is sent unchanged as the order search', async () => {
  const number = '0001234567890123456789'
  const { state, calls } = await setup()
  state.filters.orderId = ` ${number} `
  await state.fetchData()
  assert.equal(calls.lists[0].orderId, number)
  const row = normalizeOrder({ id: 808080, user_group: 'A', merchant_order_num: number })
  assert.equal(row.merchant_order_num, number)
  assert.equal(row.id, 808080)
})
