<template>
  <div class="behavior-workspace">
    <PageHeader eyebrow="DATA BOARD" title="加购与结算分析" description="根据已下载的 LogPilot 日报统计站点加购、结算与爬虫流量">
      <template #actions>
        <el-button v-if="canConfigure" @click="openRules">UA 规则</el-button>
        <el-button :loading="loading" :disabled="submitting" @click="refresh">刷新</el-button>
      </template>
    </PageHeader>

    <DataPanel>
      <el-form inline label-position="top" class="run-form" @submit.prevent="run">
        <el-form-item label="日报日期（含首尾）">
          <el-date-picker v-model="dates" type="daterange" value-format="YYYY-MM-DD"
            start-placeholder="开始日期" end-placeholder="结束日期" />
        </el-form-item>
        <el-form-item class="run-action">
          <el-button type="primary" native-type="submit" :loading="submitting" :disabled="!fileSourceReady || !dates?.length || active || loading">
            读取日报并分析
          </el-button>
        </el-form-item>
      </el-form>

      <div v-if="active" role="status" class="run-status">
        <span>{{ period(current) }} · {{ current.progressMessage || '正在分析' }}</span>
        <el-progress :percentage="current.progress" :stroke-width="6" />
      </div>
      <el-alert v-else-if="current?.status === 'FAILED'" :title="`${period(current)} · ${current.error || '分析失败'}`"
        type="error" :closable="false" show-icon />
      <el-alert v-if="!fileSourceReady && !loading && !loadFailed"
        title="已导入的日报可查看。按日期读取日报目录需要更新后端和消费者。" type="info" :closable="false" show-icon />
      <el-alert v-if="loadFailed" title="读取分析状态失败，请点击刷新重试" type="error" :closable="false" show-icon />
      <el-empty v-if="!report && !active && !loading && !loadFailed && current?.status !== 'FAILED'"
        description="暂无日报分析结果" :image-size="74" />
    </DataPanel>

    <template v-if="report">
      <DataPanel title="站点明细" :description="`${period(report)}（日报时区 ${report.data.timezone}） · ${number(report.data.files)} 份日报 · ${number(report.data.machines)} 台服务器`">
        <el-form inline class="behavior-filter" @submit.prevent="applyFilters">
          <el-form-item label="站点域名">
            <el-input v-model="filters.domain" clearable placeholder="输入域名关键词" @keyup.enter="applyFilters" />
          </el-form-item>
          <el-form-item label="归属">
            <el-input v-model="filters.owner" clearable placeholder="负责人或建站账号" @keyup.enter="applyFilters" />
          </el-form-item>
          <el-form-item label="主题">
            <el-input v-model="filters.theme" clearable placeholder="输入主题关键词" @keyup.enter="applyFilters" />
          </el-form-item>
          <el-form-item label="收录状态">
            <el-select v-model="filters.indexStatus" clearable placeholder="全部状态" @change="applyIndexStatus">
              <el-option label="已收录" value="indexed" />
              <el-option label="未收录" value="unindexed" />
              <el-option label="未采集" value="missing" />
            </el-select>
          </el-form-item>
          <el-form-item label="完成比对">
            <el-select v-model="filters.comparison" clearable placeholder="全部" @change="applyComparison">
              <el-option label="有完成页访问" value="completed" />
              <el-option label="有实际订单" value="ordered" />
              <el-option label="完成页多于订单" value="more" />
              <el-option label="完成页少于订单" value="less" />
            </el-select>
          </el-form-item>
          <el-form-item label="来源服务器">
            <el-select v-model="filters.machine" clearable placeholder="全部服务器" @change="applyMachine">
              <el-option v-for="machine in machineOptions" :key="machine" :label="machine" :value="machine" />
            </el-select>
          </el-form-item>
          <el-form-item label="统计方式">
            <el-segmented v-model="filters.groupBy" :options="groupOptions" @change="applyGroup" />
          </el-form-item>
          <el-form-item class="filter-actions">
            <el-button native-type="submit" type="primary">查询</el-button>
            <el-button @click="resetFilters">重置</el-button>
            <el-button :disabled="!sortedSites.length" @click="exportCsv">导出 CSV</el-button>
            <el-popover placement="bottom-end" :width="320" trigger="click">
              <template #reference><el-button>显示设置</el-button></template>
              <div class="column-settings">
                <div class="column-block">
                  <p class="column-group-label">汇总指标</p>
                  <el-checkbox-group v-model="visibleCards">
                    <el-checkbox v-for="card in CARD_DEFS" :key="card.key" :value="card.key">{{ card.label }}</el-checkbox>
                  </el-checkbox-group>
                  <div class="column-presets">
                    <el-button size="small" @click="visibleCards = [...DEFAULT_CARDS]">关键指标</el-button>
                    <el-button size="small" @click="visibleCards = [...ALL_CARDS]">全部指标</el-button>
                  </div>
                </div>
                <div class="settings-divider" />
                <div class="column-presets">
                  <el-button size="small" @click="visibleColumns = [...DEFAULT_COLUMNS]">分析列</el-button>
                  <el-button size="small" @click="visibleColumns = [...ALL_COLUMNS]">全部列</el-button>
                </div>
                <el-checkbox-group v-model="visibleColumns">
                  <div v-for="group in COLUMN_GROUPS" :key="group.label" class="column-block">
                    <p class="column-group-label">{{ group.label }}</p>
                    <el-checkbox v-for="column in group.columns" :key="column.key" :value="column.key">
                      {{ column.label }}
                    </el-checkbox>
                  </div>
                </el-checkbox-group>
                <p class="behavior-note">导出 CSV 始终包含全部列。</p>
              </div>
            </el-popover>
          </el-form-item>
        </el-form>

        <section class="behavior-summary" aria-label="加购与结算统计">
          <StatCard v-for="item in visibleSummaryItems" :key="item.key" :label="item.label" :value="item.value"
            :note="item.note" :tone="item.tone" :icon="item.icon" />
        </section>

        <p class="cf-table-hint">点击列标题排序，左右滑动查看更多字段；加购率＝加购请求 ÷ 日志请求量，加购后结算率＝结算页访问 ÷ 加购请求，结算→完成率＝下单完成 ÷ 结算页访问。下单完成取 LogPilot 完成页访问；实际订单为报表日期范围内 orders 表按域名统计的订单数，不随来源服务器拆分；有订单但日报没有日志记录的站点会标注「日志无记录」。</p>
        <el-table ref="tableRef" :data="pageRows" stripe :row-key="siteKey" :default-sort="defaultSort"
          empty-text="没有匹配的站点" @sort-change="changeSort">
          <el-table-column prop="domain" label="域名" min-width="250" show-overflow-tooltip sortable="custom">
            <template #default="{ row }">
              <span>{{ row.domain }}</span>
              <el-tag v-if="row.logCovered === false" size="small" type="info" effect="plain" class="log-missing">日志无记录</el-tag>
            </template>
          </el-table-column>
          <el-table-column v-if="hasColumn('machine') && applied.groupBy === 'server'" prop="machine" label="来源服务器" min-width="170" show-overflow-tooltip sortable="custom">
            <template #default="{ row }">{{ row.machine || '—' }}</template>
          </el-table-column>
          <el-table-column v-else-if="hasColumn('machine')" prop="machineCount" label="服务器数" width="108" align="right" sortable="custom" />
          <el-table-column v-if="hasColumn('owner')" prop="owner" label="归属" min-width="160" show-overflow-tooltip sortable="custom">
            <template #default="{ row }">
              <div class="owner-cell">
                <strong>{{ row.owner || '未分配' }}</strong>
                <small>{{ row.userGroup ? `${row.userGroup}组` : '未分组' }}</small>
              </div>
            </template>
          </el-table-column>
          <el-table-column v-if="hasColumn('theme')" prop="themeName" label="主题" min-width="150" show-overflow-tooltip sortable="custom">
            <template #default="{ row }">{{ row.themeName || '—' }}</template>
          </el-table-column>
          <el-table-column v-if="hasColumn('index')" prop="indexCount" label="收录状态" width="140" align="right" sortable="custom">
            <template #default="{ row }">
              <el-tag v-if="row.indexedAt != null" size="small" effect="plain"
                :type="Number(row.indexCount) > 0 ? 'success' : 'warning'">
                {{ Number(row.indexCount) > 0 ? `已收录 ${number(row.indexCount)}` : '未收录' }}
              </el-tag>
              <span v-else class="behavior-muted">未采集</span>
            </template>
          </el-table-column>
          <el-table-column v-if="hasColumn('requests')" prop="requests" label="日志请求量" width="130" align="right" sortable="custom" />
          <el-table-column v-if="hasColumn('bots')" prop="botRequests" label="爬虫与自动化（200）" width="180" align="right" sortable="custom" />
          <el-table-column v-if="hasColumn('cart')" prop="cartRequests" label="加购请求" width="110" align="right" sortable="custom" />
          <el-table-column v-if="hasColumn('checkout')" prop="checkoutRequests" label="结算页访问" width="125" align="right" sortable="custom" />
          <el-table-column v-if="hasColumn('completed')" prop="orderCompletedRequests" label="下单完成（完成页）" width="145" align="right" sortable="custom" />
          <el-table-column v-if="hasColumn('orders')" prop="orderCount" label="实际订单" width="110" align="right" sortable="custom" />
          <el-table-column v-if="hasColumn('diff')" prop="orderDiff" label="完成-订单差" width="125" align="right" sortable="custom">
            <template #default="{ row }">
              <span class="order-diff" :class="diffTone(row.orderDiff)">{{ signed(row.orderDiff) }}</span>
            </template>
          </el-table-column>
          <el-table-column v-if="hasColumn('cartRate')" prop="cartRate" label="加购率" width="105" align="right" sortable="custom">
            <template #default="{ row }">{{ rateText(row.cartRate) }}</template>
          </el-table-column>
          <el-table-column v-if="hasColumn('checkoutRate')" prop="checkoutRate" label="加购后结算率" width="125" align="right" sortable="custom">
            <template #default="{ row }">{{ rateText(row.checkoutRate) }}</template>
          </el-table-column>
          <el-table-column v-if="hasColumn('orderRate')" prop="orderRate" label="结算→完成率" width="120" align="right" sortable="custom">
            <template #default="{ row }">{{ rateText(row.orderRate) }}</template>
          </el-table-column>
        </el-table>
        <el-pagination v-model:current-page="page" v-model:page-size="size" class="behavior-pagination"
          :page-sizes="[10, 20, 50, 100]" :total="filteredSites.length"
          layout="total, sizes, prev, pager, next, jumper" background @size-change="page = 1" />
      </DataPanel>

      <DataPanel v-if="dailyRows.length > 1" title="按日趋势" :description="`共 ${number(dailyRows.length)} 天，点击列标题排序`">
        <el-table :data="dailyRows" stripe size="small">
          <el-table-column prop="date" label="日报日期" width="120" sortable />
          <el-table-column prop="siteDays" label="站点日期记录" width="130" align="right" sortable />
          <el-table-column prop="requests" label="日志请求量" min-width="130" align="right" sortable />
          <el-table-column prop="botRequests" label="爬虫与自动化（200）" min-width="160" align="right" sortable />
          <el-table-column prop="cartRequests" label="加购请求" width="110" align="right" sortable />
          <el-table-column prop="checkoutRequests" label="结算页访问" width="120" align="right" sortable />
          <el-table-column prop="orderCompletedRequests" label="下单完成" width="110" align="right" sortable />
          <el-table-column label="加购率" width="110" align="right">
            <template #default="{ row }">{{ rateText(behaviorRate(row.cartRequests, row.requests)) }}</template>
          </el-table-column>
          <el-table-column label="加购后结算率" width="130" align="right">
            <template #default="{ row }">{{ rateText(behaviorRate(row.checkoutRequests, row.cartRequests)) }}</template>
          </el-table-column>
          <el-table-column label="结算→完成率" width="130" align="right">
            <template #default="{ row }">{{ rateText(behaviorRate(row.orderCompletedRequests, row.checkoutRequests)) }}</template>
          </el-table-column>
        </el-table>
      </DataPanel>

      <DataPanel title="服务器汇总" description="按来源服务器汇总当前筛选的日志指标与站点收录；订单比对筛选生效时只统计命中的域名。">
        <el-table :data="serverRows" stripe class="server-summary" show-summary :summary-method="serverSummaryRow"
          empty-text="当前筛选没有服务器数据">
          <el-table-column prop="machine" label="服务器" min-width="180" show-overflow-tooltip sortable />
          <el-table-column prop="indexTotal" label="收录" width="170" align="right" sortable>
            <template #default="{ row }">
              <div class="server-index">
                <strong>{{ row.indexTotal > 0 ? number(row.indexTotal) : '—' }}</strong>
                <small>已收录 {{ number(row.indexedSites) }}/{{ number(row.sites) }} 站</small>
              </div>
            </template>
          </el-table-column>
          <el-table-column prop="cartRequests" label="加购" width="110" align="right" sortable />
          <el-table-column prop="checkoutRequests" label="结算" width="110" align="right" sortable />
          <el-table-column prop="orderCompletedRequests" label="完成" width="110" align="right" sortable />
          <el-table-column prop="cartRate" label="加购率" width="110" align="right" sortable>
            <template #default="{ row }">{{ rateText(row.cartRate) }}</template>
          </el-table-column>
          <el-table-column prop="checkoutRate" label="加购→结算率" width="130" align="right" sortable>
            <template #default="{ row }">{{ rateText(row.checkoutRate) }}</template>
          </el-table-column>
          <el-table-column prop="orderRate" label="结算→完成率" width="130" align="right" sortable>
            <template #default="{ row }">{{ rateText(row.orderRate) }}</template>
          </el-table-column>
        </el-table>
        <p class="behavior-note">收录为站点最新快照的收录量合计；「已收录」按收录量大于 0 的站点统计。加购率＝加购 ÷ 请求量，加购→结算率＝结算 ÷ 加购，结算→完成率＝完成 ÷ 结算。</p>
      </DataPanel>
    </template>

    <el-dialog v-model="rulesVisible" title="手动 UA 规则" width="min(820px, 94vw)" destroy-on-close>
      <p class="behavior-note rules-hint">手动规则追加到内置规则库，只影响下一次「读取日报并分析」，历史报告不变。当前启用 {{ enabledRuleCount }} 条。</p>
      <el-table v-loading="rulesLoading" :data="ruleEntries" stripe size="small" empty-text="还没有手动规则">
        <el-table-column prop="name" label="规则名称" min-width="140" show-overflow-tooltip />
        <el-table-column label="类型" width="112">
          <template #default="{ row }">
            <el-tag size="small" effect="plain" :type="row.category === 'tool' ? 'warning' : 'success'">
              {{ row.category === 'tool' ? '自动化工具' : '爬虫' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="UA 特征" min-width="240">
          <template #default="{ row }">
            <el-tag v-for="token in row.ua_tokens" :key="token" size="small" class="rule-token">{{ token }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="启用" width="76" align="center">
          <template #default="{ row }"><el-switch v-model="row.enabled" /></template>
        </el-table-column>
        <el-table-column label="操作" width="76" align="right">
          <template #default="{ $index }"><el-button link type="danger" @click="ruleEntries.splice($index, 1)">删除</el-button></template>
        </el-table-column>
      </el-table>
      <el-form label-position="top" class="rule-form" @submit.prevent="addRule">
        <div class="rule-form-grid">
          <el-form-item label="规则名称">
            <el-input v-model="ruleForm.name" maxlength="128" placeholder="例如：probe-image-size" />
          </el-form-item>
          <el-form-item label="类型">
            <el-select v-model="ruleForm.category">
              <el-option label="爬虫" value="crawler" />
              <el-option label="自动化工具" value="tool" />
            </el-select>
          </el-form-item>
        </div>
        <el-form-item label="UA 特征（每行一个，或用逗号分隔）">
          <el-input v-model="ruleForm.tokens" type="textarea" :rows="2" placeholder="probe-image-size" />
        </el-form-item>
        <el-button native-type="submit">添加到列表</el-button>
      </el-form>
      <p class="behavior-note">特征按大小写不敏感的字面子串匹配，每条最多 32 个；保存后不会改写历史报告。</p>
      <template #footer>
        <el-button @click="rulesVisible=false">关闭</el-button>
        <el-button type="primary" :loading="rulesSaving" @click="saveRules">保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { computed, onMounted, onUnmounted, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { getSiteBehaviorReport, getSiteBehaviorRules, getSiteBehaviorState, runSiteBehavior, updateSiteBehaviorRules } from '@/api/dashboard'
import DataPanel from '@/components/DataPanel.vue'
import PageHeader from '@/components/PageHeader.vue'
import { useUserStore } from '@/store/user'
import { aggregateSites, behaviorCsv, behaviorRate, behaviorSummary, matchesComparison, matchesSiteFilters, parseUaTokens, sortSites, summarizeByServer } from '@/utils/siteBehavior'

const dates = ref([])
const current = ref(null)
const report = ref(null)
const fileSourceReady = ref(false)
const loading = ref(false)
const loadFailed = ref(false)
const submitting = ref(false)
const page = ref(1)
const size = ref(10)
const defaultSort = { prop: 'checkoutRequests', order: 'descending' }
const sort = ref({ ...defaultSort })
const tableRef = ref()
const defaultFilters = () => ({ domain: '', owner: '', theme: '', indexStatus: '', comparison: '', machine: '', groupBy: 'server' })
const filters = reactive(defaultFilters())
const applied = ref(defaultFilters())
const groupOptions = [
  { label: '按服务器', value: 'server' },
  { label: '按域名', value: 'domain' },
]
const COLUMN_GROUPS = [
  { label: '站点', columns: [
    { key: 'machine', label: '来源服务器' },
    { key: 'owner', label: '归属' },
    { key: 'theme', label: '主题' },
    { key: 'index', label: '收录状态' },
  ] },
  { label: '流量', columns: [
    { key: 'requests', label: '日志请求量' },
    { key: 'bots', label: '爬虫与自动化' },
  ] },
  { label: '漏斗', columns: [
    { key: 'cart', label: '加购请求' },
    { key: 'checkout', label: '结算页访问' },
    { key: 'completed', label: '下单完成' },
  ] },
  { label: '订单对比', columns: [
    { key: 'orders', label: '实际订单' },
    { key: 'diff', label: '完成-订单差' },
  ] },
  { label: '转化率', columns: [
    { key: 'cartRate', label: '加购率' },
    { key: 'checkoutRate', label: '加购后结算率' },
    { key: 'orderRate', label: '结算→完成率' },
  ] },
]
const ALL_COLUMNS = COLUMN_GROUPS.flatMap(group => group.columns.map(column => column.key))
// Compact default: funnel and order comparison first; site context and extra rates stay one click away.
const DEFAULT_COLUMNS = ['machine', 'owner', 'requests', 'cart', 'checkout', 'completed', 'orders', 'diff',
  'cartRate', 'checkoutRate', 'orderRate']
const COLUMN_STORAGE = 'cyberflow.site-behavior.columns'

function storedColumns() {
  try {
    const raw = localStorage.getItem(COLUMN_STORAGE)
    if (!raw) return [...DEFAULT_COLUMNS]
    const saved = JSON.parse(raw)
    return Array.isArray(saved) ? saved.filter(key => ALL_COLUMNS.includes(key)) : [...DEFAULT_COLUMNS]
  } catch {
    return [...DEFAULT_COLUMNS]
  }
}

const visibleColumns = ref(storedColumns())
const hasColumn = key => visibleColumns.value.includes(key)

const CARD_DEFS = [
  { key: 'requests', label: '日志请求量' },
  { key: 'bots', label: '爬虫与自动化请求' },
  { key: 'cart', label: '加购请求' },
  { key: 'checkout', label: '结算页访问' },
  { key: 'completed', label: '下单完成' },
  { key: 'orders', label: '实际订单' },
  { key: 'cartRate', label: '加购率' },
  { key: 'checkoutRate', label: '加购后结算率' },
  { key: 'orderRate', label: '结算→完成率' },
]
const ALL_CARDS = CARD_DEFS.map(card => card.key)
// Traffic volumes are context, not funnel KPIs; keep them one click away by default.
const DEFAULT_CARDS = ['cart', 'checkout', 'completed', 'orders', 'cartRate', 'checkoutRate', 'orderRate']
const CARD_STORAGE = 'cyberflow.site-behavior.cards'

function storedCards() {
  try {
    const raw = localStorage.getItem(CARD_STORAGE)
    if (!raw) return [...DEFAULT_CARDS]
    const saved = JSON.parse(raw)
    return Array.isArray(saved) ? saved.filter(key => ALL_CARDS.includes(key)) : [...DEFAULT_CARDS]
  } catch {
    return [...DEFAULT_CARDS]
  }
}

const visibleCards = ref(storedCards())
const hasCard = key => visibleCards.value.includes(key)
const userStore = useUserStore()
const rulesVisible = ref(false)
const rulesLoading = ref(false)
const rulesSaving = ref(false)
const ruleEntries = ref([])
const ruleForm = ref({ name: '', tokens: '', category: 'crawler' })
let pollTimer
let unmounted = false

const canConfigure = computed(() => userStore.hasPermission('dashboard:behavior:config'))
const enabledRuleCount = computed(() => ruleEntries.value.filter(entry => entry.enabled).length)

const active = computed(() => ['PENDING', 'RUNNING'].includes(current.value?.status))
const sites = computed(() => report.value?.data.sites || [])
const dailyRows = computed(() => report.value?.data.daily || [])
const machineOptions = computed(() => [...new Set(sites.value.map(row => row.machine).filter(Boolean))]
  .sort((left, right) => left.localeCompare(right, 'zh-CN')))
const filteredSites = computed(() => {
  const aggregated = aggregateSites(
    sites.value.filter(row => matchesSiteFilters(row, applied.value)),
    applied.value.groupBy,
  )
  return applied.value.comparison
    ? aggregated.filter(row => matchesComparison(row, applied.value.comparison))
    : aggregated
})
const serverRows = computed(() => {
  const rows = sites.value.filter(row => matchesSiteFilters(row, applied.value))
  if (!applied.value.comparison) return summarizeByServer(rows)
  const allowed = new Set(filteredSites.value.map(row => row.domain))
  return summarizeByServer(rows.filter(row => allowed.has(row.domain)))
})
const serverTotals = computed(() => {
  const total = serverRows.value.reduce((acc, row) => {
    acc.sites += row.sites
    acc.indexedSites += row.indexedSites
    acc.indexTotal += row.indexTotal
    acc.requests += row.requests
    acc.cartRequests += row.cartRequests
    acc.checkoutRequests += row.checkoutRequests
    acc.orderCompletedRequests += row.orderCompletedRequests
    return acc
  }, { sites: 0, indexedSites: 0, indexTotal: 0, requests: 0, cartRequests: 0, checkoutRequests: 0, orderCompletedRequests: 0 })
  return {
    ...total,
    cartRate: behaviorRate(total.cartRequests, total.requests),
    checkoutRate: behaviorRate(total.checkoutRequests, total.cartRequests),
    orderRate: behaviorRate(total.orderCompletedRequests, total.checkoutRequests),
  }
})
const sortedSites = computed(() => sortSites(filteredSites.value, sort.value.prop, sort.value.order))
const pageRows = computed(() => sortedSites.value.slice((page.value - 1) * size.value, page.value * size.value))
const summary = computed(() => behaviorSummary(filteredSites.value))
const number = new Intl.NumberFormat('zh-CN').format
const percent = new Intl.NumberFormat('zh-CN', { style: 'percent', maximumFractionDigits: 2 }).format
const rateText = value => value == null ? '—' : percent(value)
// Orders are per domain; when grouping by server the same domain repeats, so count it once.
const actualOrderTotal = computed(() => {
  const byDomain = new Map()
  for (const row of filteredSites.value) byDomain.set(row.domain, Number(row.orderCount || 0))
  return [...byDomain.values()].reduce((total, value) => total + value, 0)
})
const signed = value => {
  const current = Number(value || 0)
  return current > 0 ? `+${number(current)}` : number(current)
}
const diffTone = value => Number(value) > 0 ? 'is-up' : Number(value) < 0 ? 'is-down' : 'is-flat'
const summaryItems = computed(() => [
  { key: 'requests', label: '日志请求量', value: number(summary.value.requests), note: '当前筛选全部结果', tone: 'blue', icon: 'DataLine' },
  { key: 'bots', label: '爬虫与自动化请求', value: number(summary.value.botRequests), note: 'HTTP 200 · 当前筛选', tone: 'amber', icon: 'Warning' },
  { key: 'cart', label: '加购请求', value: number(summary.value.cartRequests), note: '当前筛选全部结果', tone: 'violet', icon: 'ShoppingCart' },
  { key: 'checkout', label: '结算页访问', value: number(summary.value.checkoutRequests), note: '当前筛选全部结果', tone: 'green', icon: 'Money' },
  { key: 'completed', label: '下单完成', value: number(summary.value.orderCompletedRequests), note: '完成页访问 · 当前筛选', tone: 'violet', icon: 'CircleCheck' },
  { key: 'orders', label: '实际订单', value: number(actualOrderTotal.value), note: 'orders 表 · 按域名去重', tone: 'amber', icon: 'Tickets' },
  { key: 'cartRate', label: '加购率', value: rateText(summary.value.cartRate), note: '加购请求 ÷ 日志请求量', tone: 'blue', icon: 'TrendCharts' },
  { key: 'checkoutRate', label: '加购后结算率', value: rateText(summary.value.checkoutRate), note: '结算页访问 ÷ 加购请求', tone: 'violet', icon: 'DataAnalysis' },
  { key: 'orderRate', label: '结算→完成率', value: rateText(summary.value.orderRate), note: '下单完成 ÷ 结算页访问', tone: 'green', icon: 'Aim' },
])
const visibleSummaryItems = computed(() => summaryItems.value.filter(item => hasCard(item.key)))
const period = ({ startDate, endDate }) => startDate === endDate ? startDate : `${startDate} 至 ${endDate}`
const siteKey = row => applied.value.groupBy === 'domain' || !row.machine ? row.domain : `${row.machine}/${row.domain}`

watch(report, () => resetFilters())
watch(visibleColumns, value => {
  try { localStorage.setItem(COLUMN_STORAGE, JSON.stringify(value)) } catch { /* storage may be unavailable */ }
}, { deep: true })
watch(visibleCards, value => {
  try { localStorage.setItem(CARD_STORAGE, JSON.stringify(value)) } catch { /* storage may be unavailable */ }
}, { deep: true })

function applyFilters() {
  applied.value = {
    domain: filters.domain.trim(), owner: filters.owner.trim(), theme: filters.theme.trim(),
    indexStatus: filters.indexStatus, comparison: filters.comparison,
    machine: filters.machine, groupBy: filters.groupBy,
  }
  page.value = 1
}

// Order-list style: selects and grouping apply immediately, free-text fields wait for 查询.
function applyMachine() {
  applied.value = { ...applied.value, machine: filters.machine }
  page.value = 1
}

function applyIndexStatus() {
  applied.value = { ...applied.value, indexStatus: filters.indexStatus }
  page.value = 1
}

function applyComparison() {
  applied.value = { ...applied.value, comparison: filters.comparison }
  page.value = 1
}

function applyGroup() {
  applied.value = { ...applied.value, groupBy: filters.groupBy }
  page.value = 1
  if (sort.value.prop === 'machine' || sort.value.prop === 'machineCount') resetSort()
}

function resetFilters() {
  Object.assign(filters, defaultFilters())
  applied.value = defaultFilters()
  page.value = 1
  resetSort()
}

function resetSort() {
  sort.value = { ...defaultSort }
  tableRef.value?.sort?.('checkoutRequests', 'descending')
}

function changeSort({ prop, order }) {
  sort.value = order ? { prop, order } : { ...defaultSort }
  page.value = 1
}

function serverSummaryRow() {
  const totals = serverTotals.value
  return [
    '合计',
    `${number(totals.indexTotal)} · 已收录 ${number(totals.indexedSites)}/${number(totals.sites)} 站`,
    number(totals.cartRequests),
    number(totals.checkoutRequests),
    number(totals.orderCompletedRequests),
    rateText(totals.cartRate),
    rateText(totals.checkoutRate),
    rateText(totals.orderRate),
  ]
}

function exportCsv() {
  const data = report.value
  if (!data || !sortedSites.value.length) return
  const blob = new Blob([behaviorCsv(sortedSites.value, applied.value.groupBy)], { type: 'text/csv;charset=utf-8' })
  const url = URL.createObjectURL(blob)
  const link = document.createElement('a')
  link.href = url
  link.download = `加购结算分析-${data.startDate}-${data.endDate}.csv`
  document.body.appendChild(link)
  link.click()
  link.remove()
  setTimeout(() => URL.revokeObjectURL(url), 1000)
}

function ruleCategory(entry) {
  return entry.category === 'tool' ? 'tool' : 'crawler'
}

async function openRules() {
  rulesVisible.value = true
  rulesLoading.value = true
  try {
    const { data } = await getSiteBehaviorRules()
    ruleEntries.value = (data || []).map(entry => ({
      id: entry.id,
      name: entry.name,
      category: ruleCategory(entry),
      ua_tokens: [...(entry.ua_tokens || [])],
      enabled: entry.enabled !== false,
    }))
  } catch {
    ruleEntries.value = []
  } finally {
    rulesLoading.value = false
  }
}

function addRule() {
  const name = ruleForm.value.name.trim()
  const tokens = parseUaTokens(ruleForm.value.tokens)
  if (!name) return ElMessage.warning('请填写规则名称')
  if (!tokens.length) return ElMessage.warning('请填写至少一个 UA 特征')
  if (tokens.length > 32) return ElMessage.warning('每条规则最多 32 个 UA 特征')
  ruleEntries.value.push({ id: '', name, category: ruleForm.value.category, ua_tokens: tokens, enabled: true })
  ruleForm.value = { name: '', tokens: '', category: 'crawler' }
}

async function saveRules() {
  if (rulesSaving.value) return
  if (ruleEntries.value.some(entry => !entry.name.trim() || !entry.ua_tokens.length)) {
    return ElMessage.warning('规则名称和 UA 特征不能为空')
  }
  rulesSaving.value = true
  try {
    const { data } = await updateSiteBehaviorRules({
      entries: ruleEntries.value.map(entry => ({
        id: entry.id || undefined,
        name: entry.name.trim(),
        ua_tokens: entry.ua_tokens,
        category: ruleCategory(entry),
        enabled: entry.enabled,
      })),
    })
    ruleEntries.value = (data || []).map(entry => ({
      ...entry,
      category: ruleCategory(entry),
      ua_tokens: [...(entry.ua_tokens || [])],
      enabled: entry.enabled !== false,
    }))
    ElMessage.success('UA 规则已保存，重新读取日报后生效')
    rulesVisible.value = false
  } catch {
    // The shared request handler displays the save error.
  } finally {
    rulesSaving.value = false
  }
}

async function refresh() {
  if (loading.value || unmounted) return
  clearTimeout(pollTimer)
  loading.value = true
  loadFailed.value = false
  try {
    const { data } = await getSiteBehaviorState()
    if (unmounted) return
    current.value = data.current
    fileSourceReady.value = data.source === 'logpilot'
    if (!dates.value?.length && current.value) dates.value = [current.value.startDate, current.value.endDate]
    if (data.completed && data.completed.taskId !== report.value?.taskId) {
      const response = await getSiteBehaviorReport(data.completed.taskId)
      if (!unmounted) report.value = response.data
    }
    if (active.value && !unmounted) pollTimer = setTimeout(refresh, 3000)
  } catch {
    loadFailed.value = true
  } finally {
    loading.value = false
  }
}

async function run() {
  if (!fileSourceReady.value || !dates.value?.length || active.value || submitting.value || loading.value) return
  submitting.value = true
  try {
    const [startDate, endDate] = dates.value
    await runSiteBehavior({ startDate, endDate })
  } catch {
    // The shared request handler displays the submission error.
  } finally {
    await refresh()
    submitting.value = false
  }
}

onMounted(refresh)
onUnmounted(() => {
  unmounted = true
  clearTimeout(pollTimer)
})
</script>

<style scoped>
.behavior-workspace { display: grid; grid-template-columns: minmax(0, 1fr); gap: var(--cf-space-4); }
.behavior-workspace :deep(.cf-page-header) { margin-bottom: 0; }
.run-action { padding-top: 28px; }
.run-status { display: grid; gap: var(--cf-space-2); }
.behavior-filter { margin-bottom: var(--cf-space-4); }
.behavior-filter :deep(.el-input), .behavior-filter :deep(.el-select) { width: 170px; }
.behavior-filter .filter-actions { margin-bottom: 0; }
.behavior-summary { display: grid; grid-template-columns: repeat(auto-fit, minmax(160px, 1fr)); gap: 16px; margin: 4px 0 20px; }
.behavior-pagination { margin-top: 16px; justify-content: flex-end; }
.behavior-note { color: var(--cf-muted); margin: 8px 0 0; }
.owner-cell { display: grid; gap: 2px; }
.owner-cell strong { color: var(--cf-ink); font-weight: 600; }
.owner-cell small { color: var(--cf-muted); font-size: var(--cf-text-small); }
.behavior-muted { color: var(--cf-subtle); }
.log-missing { margin-left: 6px; }
.server-index { display: grid; gap: 2px; }
.server-index strong { color: var(--cf-ink); font-weight: 600; }
.server-index small { color: var(--cf-muted); font-size: var(--cf-text-small); }
.server-summary :deep(.el-table__footer .cell) { font-weight: 600; }
.server-summary :deep(.el-table__footer td:nth-child(n+2) .cell) { text-align: right; }
.column-settings { max-height: 62vh; overflow-y: auto; }
.column-presets { display: flex; gap: var(--cf-space-2); margin-bottom: 10px; }
.column-block { margin-bottom: 8px; }
.column-group-label { margin: 0 0 4px; color: var(--cf-muted); font-size: var(--cf-text-small); }
.column-settings :deep(.el-checkbox) { margin-right: 10px; }
.settings-divider { margin: 10px 0; border-top: 1px solid var(--cf-line-soft); }
.order-diff { font-variant-numeric: tabular-nums; }
.order-diff.is-up { color: var(--cf-warning-text); }
.order-diff.is-down { color: var(--cf-danger-text); }
.order-diff.is-flat { color: var(--cf-muted); }
.rules-hint { margin: 0 0 var(--cf-space-3); }
.rule-token { margin: 0 4px 4px 0; }
.rule-form { margin-top: var(--cf-space-3); }
.rule-form-grid { display: grid; grid-template-columns: minmax(0, 1fr) 180px; gap: var(--cf-space-3); }
@media (max-width: 980px) {
  .behavior-summary { grid-template-columns: repeat(2, minmax(0, 1fr)); }
}
@media (max-width: 720px) {
  .run-action { padding-top: 0; }
  .behavior-filter :deep(.el-input), .behavior-filter :deep(.el-select) { width: 100%; }
  .behavior-filter :deep(.el-form-item) { width: 100%; }
  .behavior-workspace :deep(.el-date-editor) { max-width: 100%; }
  .rule-form-grid { grid-template-columns: minmax(0, 1fr); }
}
@media (max-width: 640px) {
  .behavior-summary { grid-template-columns: 1fr; gap: 10px; }
}
</style>
