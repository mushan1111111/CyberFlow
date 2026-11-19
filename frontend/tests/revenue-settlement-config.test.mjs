import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import { test } from 'node:test'
import { SourceTextModule, SyntheticModule } from 'node:vm'
import { parse, compileScript } from '@vue/compiler-sfc'
import * as vue from 'vue'

const source = await readFile(new URL('../src/views/crawler/RevenueConfig.vue', import.meta.url), 'utf8')
const { content } = compileScript(parse(source).descriptor, { id: 'revenue-settlement-config' })
async function setup(config = {}, roles = ['ROLE_ADMIN']) {
  const calls = { saved: [], errors: [], channelRequests: 0 }
  const modules = {
    vue: { ...vue, onMounted() {} },
    'element-plus': { ElMessage: { success() {}, error(message) { calls.errors.push(message) } } },
    '@/store/user': { useUserStore: () => ({ userInfo: { roles }, hasPermission: () => true }) },
    '@/api/crawler': {
      async getRevenueChannels() { calls.channelRequests++; return { data: ['mutiwp'] } },
      async getRevenueConfig() { return { data: config } },
      async updateRevenueConfig(payload) { calls.saved.push(structuredClone(payload)); config = payload },
    },
  }
  const script = new SourceTextModule(content)
  await script.link(name => new SyntheticModule(Object.keys(modules[name]), function () {
    for (const [key, value] of Object.entries(modules[name])) this.setExport(key, value)
  }))
  await script.evaluate()
  const state = script.namespace.default.setup({}, { expose() {} })
  await state.loadConfig()
  return { state, calls }
}

test('settlement settings round-trip and AB remains one distinct exclusion', async () => {
  const { state, calls } = await setup({ excludedUserGroups: ['AB', 'C', 'D'], specialChannelOrderAmount: 60, specialChannelSettlementMode: 'BEFORE_RECOVERY' })
  assert.equal(state.hasChanges.value, false)
  state.form.specialChannelOrderAmount = 35.5
  state.form.specialChannelSettlementMode = 'AFTER_RECOVERY'
  state.form.excludedUserGroups = [' AB ', 'C', 'D']
  assert.equal(state.hasChanges.value, true)
  await state.handleSave()
  assert.deepEqual(calls.saved[0].excludedUserGroups, ['AB', 'C', 'D'])
  assert.equal(calls.saved[0].specialChannelOrderAmount, 35.5)
  assert.equal(calls.saved[0].specialChannelSettlementMode, 'AFTER_RECOVERY')
  assert.equal(state.hasChanges.value, false)
  assert.equal(state.form.specialChannelOrderAmount, 35.5)
})

test('invalid special prices, settlement modes and exclusions never save', async () => {
  const { state, calls } = await setup()
  for (const value of [null, -1, NaN, 1.001, 1000001]) {
    state.form.specialChannelOrderAmount = value
    await state.handleSave()
  }
  state.form.specialChannelOrderAmount = 60
  state.form.specialChannelSettlementMode = 'UNKNOWN'
  await state.handleSave()
  state.form.specialChannelSettlementMode = 'AFTER_RECOVERY'
  state.form.excludedUserGroups = ['AB', ' AB ']
  await state.handleSave()
  assert.equal(calls.saved.length, 0)
  assert.equal(calls.errors.length, 7)
})

test('zero pricing and removing all exclusions are saved without restoring defaults', async () => {
  const { state, calls } = await setup()
  state.form.specialChannelOrderAmount = 0
  state.form.excludedUserGroups = []
  await state.handleSave()
  assert.equal(calls.saved[0].specialChannelOrderAmount, 0)
  assert.deepEqual(state.form.excludedUserGroups, [])
})

test('configured channel names round trip and direct per-order price defaults to 30', async () => {
  const { state, calls } = await setup()
  assert.equal(state.form.specialChannelOrderAmount, 30)
  assert.deepEqual([...state.channelOptions.value], ['mutiwp'])
  state.form.specialChannels = [' mutiwp ', 'another-channel']
  await state.handleSave()
  assert.deepEqual(calls.saved[0].specialChannels, ['mutiwp', 'another-channel'])
  state.form.specialChannels = ['mutiwp', ' mutiwp ']
  await state.handleSave()
  assert.equal(calls.saved.length, 1)
  assert.match(calls.errors[0], /特殊通道/)
})

test('member revenue editor never requests or submits concrete channel names', async () => {
  const { state, calls } = await setup({}, ['ROLE_OPERATOR'])
  assert.equal(state.isAdmin.value, false)
  assert.equal(calls.channelRequests, 0)
  state.form.rateFactor = 0.5
  await state.handleSave()
  assert.equal(calls.saved.length, 1)
  assert.equal(Object.hasOwn(calls.saved[0], 'specialChannels'), false)
  assert.equal(Object.hasOwn(calls.saved[0], 'specialChannelSource'), false)
})

test('C4PartyPay merchant allowlist is saved independently of settlement mode', async () => {
  const { state, calls } = await setup({ c4ChannelMerchants: ['Merchant One'] })
  assert.deepEqual([...state.form.c4ChannelMerchants], ['Merchant One'])
  state.form.c4ChannelMerchants.push(' Merchant Two ')
  await state.handleSave()
  assert.deepEqual(calls.saved[0].c4ChannelMerchants, ['Merchant One', 'Merchant Two'])
  assert.equal(calls.saved[0].specialChannelSource, 'EXCEL')
  state.form.c4ChannelMerchants.push('Merchant One')
  await state.handleSave()
  assert.equal(calls.saved.length, 1)
  assert.match(calls.errors[0], /C4PartyPay 商户/)
  state.form.c4ChannelMerchants = []
  await state.handleSave()
  assert.deepEqual(calls.saved[1].c4ChannelMerchants, [])
})

test('special source defaults to Excel and administrator can select automatic settlement', async () => {
  const { state, calls } = await setup()
  assert.equal(state.form.specialChannelSource, 'EXCEL')
  state.form.specialChannelSource = 'AUTO'
  await state.handleSave()
  assert.equal(calls.saved[0].specialChannelSource, 'AUTO')
  assert.equal(state.form.specialChannelSource, 'AUTO')
  state.form.specialChannelSource = 'BOTH'
  await state.handleSave()
  assert.equal(calls.saved.length, 1)
})
