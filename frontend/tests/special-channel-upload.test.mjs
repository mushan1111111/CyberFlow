import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import { test } from 'node:test'
import { SourceTextModule, SyntheticModule } from 'node:vm'
import { parse, compileScript } from '@vue/compiler-sfc'
import * as vue from 'vue'

const source = await readFile(new URL('../src/views/dashboard/Overview.vue', import.meta.url), 'utf8')
const { descriptor } = parse(source)
const { content } = compileScript(descriptor, { id: 'special-channel-upload' })

async function setup(importer, roles = ['ROLE_ADMIN'], overrides = {}) {
  const calls = { uploads: [], refreshes: [], errors: [], confirmations: [], summaries: 0, clears: 0, info: [] }
  const modules = {
    vue: { ...vue, onMounted() {} },
    'element-plus': {
      ElMessage: { success() {}, warning() {}, error(message) { calls.errors.push(message) }, info(message) { calls.info.push(message) } },
      ElMessageBox: { async confirm(...args) { calls.confirmations.push(args); if (overrides.confirm) return overrides.confirm(...args) } },
    },
    '@/store/user': { useUserStore: () => ({ userInfo: { roles } }) },
    '@element-plus/icons-vue': Object.fromEntries(['Calendar', 'ArrowRight', 'Goods', 'InfoFilled', 'Money', 'ShoppingCart', 'WarningFilled'].map(key => [key, {}])),
    '@/api/dashboard': {
      async getOverview() { return { data: {} } },
      async getRevenueSummary(params) { calls.refreshes.push(params); return { data: {} } },
      async importSpecialChannelOrders(file) { calls.uploads.push(file); return importer(file) },
      async getSpecialChannelSummary() { calls.summaries++; return overrides.summary ? overrides.summary() : { data: { total_orders: 1161 } } },
      async clearSpecialChannelOrders() { calls.clears++; return overrides.clear ? overrides.clear() : { data: { deleted_orders: 1161 } } },
    },
    '@/composables/useSiteGroups': { useSiteGroups: () => ({ groupOptions: vue.ref([]), async loadSiteGroups() {} }) },
    ...Object.fromEntries(['RevenueRowDetails', 'PageHeader', 'StatCard', 'DataPanel'].map(name => [`@/components/${name}.vue`, { default: {} }])),
  }
  const script = new SourceTextModule(content)
  await script.link(name => {
    assert.ok(modules[name], `Unexpected import: ${name}`)
    return new SyntheticModule(Object.keys(modules[name]), function () {
      for (const [key, value] of Object.entries(modules[name])) this.setExport(key, value)
    })
  })
  await script.evaluate()
  return { state: script.namespace.default.setup({}, { expose() {} }), calls }
}

test('revenue sorting uses numeric values and the displayed monthly conversion fallback', async () => {
  const { state } = await setup(async () => ({}))
  const amount = state.revenueNumericSort('recovered_successful_amount_rmb')
  assert.equal(amount.sortable, true)
  assert.equal(amount.prop, 'recovered_successful_amount_rmb')
  assert.ok(amount.sortBy({ recovered_successful_amount_rmb: '9.50' }) < amount.sortBy({ recovered_successful_amount_rmb: '100.00' }))
  assert.equal(amount.sortBy({ recovered_successful_amount_rmb: null }), -Infinity)
  const rate = state.revenueNumericSort('order_conversion_rate', 'conversion_rate')
  assert.equal(rate.sortBy({ conversion_rate: '18.20' }), 18.2)
  assert.equal(rate.sortBy({ order_conversion_rate: 0, conversion_rate: '18.20' }), 0)
})

test('upload refreshes the selected period and retains the import result with unassigned warnings', async () => {
  const result = { imported_orders: 3, duplicate_orders: 2, unassigned_orders: 1, successful_orders: 1.5, successful_amount: 90, warnings: ['缺少建站人'] }
  const { state, calls } = await setup(async () => ({ data: result }))
  const file = { name: '特殊通道.xlsx' }
  state.specialChannelFiles.value = [{ raw: file }]
  state.revenueDateRange.value = ['2026-10-01', '2026-10-31']
  await state.uploadSpecialChannel()
  assert.equal(calls.uploads.length, 1)
  assert.deepEqual(calls.refreshes[0].startDate, '2026-10-01')
  assert.deepEqual(calls.refreshes[0].endDate, '2026-10-31')
  assert.equal(state.specialChannelResult.value.successful_amount, 90)
  assert.equal(state.specialChannelResult.value.unassigned_orders, 1)
  assert.equal(state.specialChannelUploading.value, false)
})

test('in-flight uploads cannot send twice and failure leaves the file available for retry', async () => {
  let reject
  const { state, calls } = await setup(() => new Promise((_, fail) => { reject = fail }))
  state.specialChannelFiles.value = [{ raw: { name: '特殊通道.xlsx' } }]
  const pending = state.uploadSpecialChannel()
  await state.uploadSpecialChannel()
  assert.equal(calls.uploads.length, 1)
  reject(new Error('invalid date'))
  await pending
  assert.equal(state.specialChannelUploading.value, false)
  assert.equal(state.specialChannelFiles.value.length, 1)
  assert.equal(state.specialChannelResult.value, null)
  assert.equal(calls.refreshes.length, 0)
})

test('invalid files are cleared and personal details show the special-channel contribution', async () => {
  const { state, calls } = await setup(async () => ({}), ['ROLE_OPERATOR'])
  assert.equal(state.isAdmin.value, false)
  for (const file of [{ name: 'orders.csv', size: 1 }, { name: 'orders.xlsx', size: 11 * 1024 * 1024 }]) {
    state.specialChannelFiles.value = [file]
    state.onSpecialChannelFileChange(file)
    assert.equal(state.specialChannelFiles.value.length, 0)
  }
  assert.equal(calls.errors.length, 2)
  const details = state.personalDetails({ special_channel_orders: 3, special_channel_successful_orders: 1.5, special_channel_amount: 90 })
  assert.equal(details.find(item => item.label === '特殊通道计价订单').value, '1.5')
  assert.equal(details.find(item => item.label === '特殊通道成功金额').value, '$90.00')
})

test('clearing confirms all groups and dates, resets import state and refreshes settlement', async () => {
  const { state, calls } = await setup(async () => ({}))
  state.specialChannelFiles.value = [{ raw: { name: '错误文件.xlsx' } }]
  state.specialChannelResult.value = { imported_orders: 1161 }
  await state.clearSpecialChannel()
  assert.equal(calls.summaries, 1)
  assert.equal(calls.clears, 1)
  assert.match(calls.confirmations[0][0], /1,161/)
  assert.match(calls.confirmations[0][0], /所有日期、组别及被排除统计的记录/)
  assert.match(calls.confirmations[0][0], /普通采集订单、站点和收入参数会保留/)
  assert.equal(state.specialChannelFiles.value.length, 0)
  assert.equal(state.specialChannelResult.value, null)
  assert.equal(calls.refreshes.length, 1)
  assert.equal(state.specialChannelClearing.value, false)
})

test('cancelled confirmation and failed clear preserve import state', async () => {
  for (const overrides of [
    { confirm: async () => { throw 'cancel' } },
    { clear: async () => { throw new Error('server failed') } },
  ]) {
    const { state, calls } = await setup(async () => ({}), ['ROLE_ADMIN'], overrides)
    state.specialChannelFiles.value = [{ raw: { name: '特殊通道.xlsx' } }]
    state.specialChannelResult.value = { imported_orders: 3 }
    await state.clearSpecialChannel()
    assert.equal(state.specialChannelFiles.value.length, 1)
    assert.equal(state.specialChannelResult.value.imported_orders, 3)
    assert.equal(calls.refreshes.length, 0)
    assert.equal(calls.clears, overrides.confirm ? 0 : 1)
    assert.equal(state.specialChannelClearing.value, false)
  }
})

test('non-admin and empty data cannot trigger deletion; invalid counts cannot be confirmed', async () => {
  const denied = await setup(async () => ({}), ['ROLE_OPERATOR'])
  await denied.state.clearSpecialChannel()
  assert.equal(denied.calls.summaries, 0)
  for (const count of [0, undefined, -1]) {
    const { state, calls } = await setup(async () => ({}), ['ROLE_ADMIN'], { summary: async () => ({ data: { total_orders: count } }) })
    await state.clearSpecialChannel()
    assert.equal(calls.clears, 0)
    assert.equal(calls.confirmations.length, 0)
    assert.equal(state.specialChannelClearing.value, false)
  }
})

test('clear and upload are mutually exclusive, including while confirmation is pending', async () => {
  let confirm
  const { state, calls } = await setup(async () => ({}), ['ROLE_ADMIN'], { confirm: () => new Promise(resolve => { confirm = resolve }) })
  state.specialChannelFiles.value = [{ raw: { name: '特殊通道.xlsx' } }]
  const clearing = state.clearSpecialChannel()
  await Promise.resolve(); await Promise.resolve()
  await state.clearSpecialChannel()
  await state.uploadSpecialChannel()
  assert.equal(calls.summaries, 1)
  assert.equal(calls.uploads.length, 0)
  confirm()
  await clearing
  assert.equal(calls.clears, 1)
})
