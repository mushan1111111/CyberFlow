import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { parse } from '@vue/compiler-sfc'
import { computed, effectScope, nextTick, reactive, ref, watch } from 'vue'

const page = readFileSync(new URL('../src/views/crawler/SiteHealth.vue', import.meta.url), 'utf8')
const routes = readFileSync(new URL('../src/router/index.js', import.meta.url), 'utf8')
const api = readFileSync(new URL('../src/api/crawler.js', import.meta.url), 'utf8')
const schedules = readFileSync(new URL('../src/views/crawler/ScheduleTask.vue', import.meta.url), 'utf8')
const login = readFileSync(new URL('../src/views/login/index.vue', import.meta.url), 'utf8')
const notificationConfig = readFileSync(new URL('../src/views/system/NotificationConfig.vue', import.meta.url), 'utf8')
const layout = readFileSync(new URL('../src/views/layout/index.vue', import.meta.url), 'utf8')
const quality = readFileSync(new URL('../src/views/crawler/SiteQualityPanel.vue', import.meta.url), 'utf8')

test('review results have a separate filter, count and status label', () => {
  assert.match(page, /label="待复核" value="REVIEW"/)
  assert.match(page, /label="待复核" :value="summary\.review \|\| 0"/)
  assert.match(page, /REVIEW: '待复核'/)
})

test('site health is visible and only administrators can start it manually', () => {
  assert.match(routes, /path: 'dashboard\/site-health'.*section: '数据看板'.*perm: 'crawler:health:view'/)
  assert.match(routes, /path: 'crawler\/site-health', redirect: '\/dashboard\/site-health'/)
  assert.match(layout, /menuName: '站点健康检查', path: '\/dashboard\/site-health'/)
  assert.match(api, /\/admin\/crawler\/site-health\/trigger/)
  assert.match(page, /站点健康状态/)
  assert.match(page, /consecutiveFailures/)
  assert.match(page, /normalizeRow/)
  assert.match(page, /filters\.adminName/)
  assert.match(page, /filters\.reason/)
  assert.match(page, /filterOptions\.reasons/)
  assert.match(page, /getSiteHealthFilters/)
  assert.match(page, /getSiteHealthSummary\(\{ \.\.\.filters \}\)/)
  assert.match(page, /resetFilters/)
  assert.match(page, /canTrigger = computed\(\(\) => \(userStore\.userInfo\?\.roles \|\| \[\]\)\.includes\('ROLE_ADMIN'\)\)/)
  assert.match(page, /无异常也发汇总/)
  assert.doesNotMatch(schedules, /site_health: '站点健康'/)
  assert.match(login, /siteHealthAlert/)
  assert.match(login, /个人站点异常提醒/)
  assert.match(login, /if \(\(response\.data\.userInfo\?\.roles \|\| \[\]\)\.includes\('ROLE_ADMIN'\) && response\.data\.siteHealthAlert\)/)
  assert.match(notificationConfig, /站点健康总体汇总只发送到已启用的飞书机器人/)
})

test('quality triage combines page and rule changes and exports only a loaded selection', async () => {
  const script = parse(quality).descriptor.scriptSetup.content.replace(/^import\b[\s\S]*? from ['"][^'"]+['"]\r?\n/gm, '')
  const create = new Function('ref', 'reactive', 'computed', 'watch', 'onUnmounted', 'defineProps', 'useUserStore',
    'getSiteQuality', 'exportSiteQuality', 'document', 'URL', 'setTimeout',
    `${script}\nreturn { filters, page, search, toggleStatus, download, loadFailed }`)
  const listCalls = []
  const exportCalls = []
  const scope = effectScope()
  try {
    const panel = scope.run(() => create(ref, reactive, computed, watch, () => {}, () => ({}), () => ({}),
      async params => {
        listCalls.push(params)
        if (params.keyword === 'failed-request') throw new Error('query failed')
        return { data: { total: 120, records: [] } }
      },
      async (format, filters) => { exportCalls.push({ format, filters }); return { data: {} } },
      { createElement: () => ({ click() {} }) }, { createObjectURL: () => 'blob:test', revokeObjectURL() {} }, callback => callback()))

    await nextTick()
    panel.page.value = 3
    await nextTick()
    listCalls.length = 0
    panel.filters.ruleCode = 'Q-008'
    panel.toggleStatus('IMPROVE')
    await nextTick()
    assert.equal(listCalls.length, 1)
    assert.equal(listCalls[0].page, 1)
    assert.equal(listCalls[0].ruleCode, 'Q-008')
    assert.equal(listCalls[0].status, 'IMPROVE')

    panel.filters.keyword = 'draft-keyword'
    await panel.download('csv')
    assert.equal(exportCalls[0].filters.keyword, '')
    assert.equal(exportCalls[0].filters.ruleCode, 'Q-008')

    panel.filters.keyword = 'failed-request'
    panel.search()
    await nextTick()
    assert.equal(panel.loadFailed.value, true)
    await panel.download('json')
    assert.equal(exportCalls.length, 1)
  } finally {
    scope.stop()
  }
})
