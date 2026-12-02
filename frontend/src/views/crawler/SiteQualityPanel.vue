<template>
  <section class="quality">
    <p>本视图为首页静态信号初筛。「样本内未发现问题」不代表收录正常。</p>
    <div class="quality-summary" role="group" aria-label="首页质量状态筛选">
      <div v-for="(item, code) in statuses" :key="code" class="quality-summary-item" :class="{ 'is-selected': filters.status === code }">
        <StatCard :label="item.label" :tone="item.card" :value="statusCount(code)"
          :note="filters.status === code ? '再次点击取消筛选' : '点击筛选'" />
        <button type="button" class="quality-summary-button" :aria-label="`筛选${item.label}，${statusCount(code)} 个站点`"
          :aria-pressed="filters.status === code" @click="toggleStatus(code)" />
      </div>
    </div>
    <DataPanel>
      <FilterBar class="quality-filters">
        <el-select v-model="filters.status" aria-label="质量状态" placeholder="全部质量状态" clearable @change="search">
          <el-option v-for="(item, code) in statuses" :key="code" :label="item.label" :value="code" />
        </el-select>
        <el-select v-model="filters.ruleCode" aria-label="本次未确认规则" placeholder="全部未确认规则" clearable filterable @change="search">
          <el-option v-for="(label, code) in ruleNames" :key="code" :label="`${code} ${label}`" :value="code" />
        </el-select>
        <el-select v-model="filters.reason" aria-label="复核或跳过原因" placeholder="全部原因" clearable filterable @change="search">
          <el-option v-for="reason in overview.reasons" :key="reason" :label="labelReason(reason)" :value="reason" />
        </el-select>
        <el-select v-model="filters.userGroup" aria-label="站点分组" placeholder="全部分组" clearable @change="search">
          <el-option v-for="group in overview.userGroups" :key="group" :label="group" :value="group" />
        </el-select>
        <el-select v-model="filters.adminName" aria-label="当前负责人" placeholder="全部负责人" clearable filterable @change="search">
          <el-option v-for="name in overview.adminNames" :key="name" :label="name" :value="name" />
        </el-select>
        <el-input v-model="filters.keyword" aria-label="域名" placeholder="搜索域名" clearable @keyup.enter="search" @clear="search" />
        <template #actions>
          <el-button type="primary" @click="search">查询</el-button>
          <el-button @click="resetFilters">重置</el-button>
        </template>
      </FilterBar>
      <div class="quality-actions">
        <el-button v-if="canConfigure" @click="openSettings">质量策略</el-button>
        <el-button :loading="loading" @click="load">刷新</el-button>
        <el-button :loading="exporting === 'json'" :disabled="!canExport" @click="download('json')">导出 JSON</el-button>
        <el-button :loading="exporting === 'csv'" :disabled="!canExport" @click="download('csv')">导出 CSV</el-button>
      </div>
      <el-alert v-if="loadFailed" title="无法加载当前筛选结果，请刷新重试" type="error" :closable="false" />
      <el-table :data="overview.records" v-loading="loading" stripe empty-text="没有符合条件的站点">
        <el-table-column label="质量状态" width="168">
          <template #default="{ row }"><el-tag :type="statuses[row.status]?.tag">{{ statuses[row.status]?.label }}</el-tag></template>
        </el-table-column>
        <el-table-column prop="domain" label="域名" min-width="170">
          <template #default="{ row }"><el-button link type="primary" @click="openDetail(row.siteId)">{{ row.domain }}</el-button></template>
        </el-table-column>
        <el-table-column label="本次原因" min-width="145">
          <template #default="{ row }">{{ labelReason(row.reason) }}</template>
        </el-table-column>
        <el-table-column label="问题" width="125">
          <template #default="{ row }">{{ row.criticalCount }} 关键 · {{ row.improveCount }} 改进</template>
        </el-table-column>
        <el-table-column label="当前归属" min-width="125">
          <template #default="{ row }">{{ row.owner || '未分配' }} · {{ row.userGroup || '未分组' }}</template>
        </el-table-column>
        <el-table-column label="本次尝试" min-width="180">
          <template #default="{ row }">{{ formatBeijingDateTime(row.lastAttempt?.time, '—') }}</template>
        </el-table-column>
        <el-table-column label="规则版本" width="95">
          <template #default="{ row }">{{ row.lastAttempt?.ruleVersion || '—' }}</template>
        </el-table-column>
      </el-table>
      <el-pagination class="quality-pagination" v-model:current-page="page" v-model:page-size="size" :total="overview.total"
        :page-sizes="[20, 50, 100]" layout="total, sizes, prev, pager, next" @size-change="page = 1" />
    </DataPanel>

    <el-drawer v-model="detailVisible" :title="detail?.site.domain || '质量初筛详情'" size="min(660px, 100vw)">
      <div v-loading="detailLoading" class="quality-detail">
        <template v-if="detail">
          <el-descriptions :column="1" border>
            <el-descriptions-item label="本次状态">{{ statuses[detail.site.status]?.label }} · {{ labelReason(detail.site.reason) }}</el-descriptions-item>
            <el-descriptions-item label="本次尝试">{{ formatBeijingDateTime(detail.site.lastAttempt?.time, '—') }} · {{ detail.site.lastAttempt?.ruleVersion || '—' }}</el-descriptions-item>
            <el-descriptions-item label="最近有效结果">{{ formatBeijingDateTime(detail.site.lastValid?.time, '—') }} · {{ detail.site.lastValid?.ruleVersion || '—' }}</el-descriptions-item>
            <el-descriptions-item label="收录快照">
              <span v-if="detail.indexing">{{ detail.indexing.indexedPages }} 页 · {{ detail.indexing.source }} · {{ formatBeijingDateTime(detail.indexing.recordedAt) }}</span>
              <span v-else>暂无已有收录快照</span>
            </el-descriptions-item>
          </el-descriptions>
          <h3>规则命中与覆盖证据</h3>
          <p v-if="!detail.site.issues.length">{{ detail.site.lastValid ? '该次分析没有规则命中。' : '暂无有效分析。' }}</p>
          <div v-for="entry in detail.site.issues" :key="`${entry.taskId}:${entry.issue.code}`" class="quality-issue">
            <strong>{{ nameRule(entry.issue.code) }}</strong>
            <el-tag size="small" :type="entry.confirmed ? 'success' : 'info'">{{ issueLabel(entry) }}</el-tag>
            <p>{{ entry.issue.advice }}</p>
            <dl>
              <template v-for="(value, key) in entry.issue.evidence" :key="key">
                <dt>{{ evidenceLabels[key] || key }}</dt><dd>{{ value || '空' }}</dd>
              </template>
            </dl>
            <p v-if="entry.confirmation">
              {{ entry.confirmation.type === 'INTENTIONAL' ? '刻意设置' : '已知情' }} · 确认人 #{{ entry.confirmation.confirmedBy }} ·
              有效至 {{ formatBeijingDateTime(entry.confirmation.expiresAt) }}
              <span v-if="entry.confirmation.note"> · {{ entry.confirmation.note }}</span>
            </p>
            <template v-if="canConfirm">
              <el-button v-if="!entry.confirmed" size="small" @click="openConfirmation(entry)">确认此规则</el-button>
              <el-button v-else size="small" :loading="writingConfirmation" @click="removeConfirmation(entry)">撤销确认</el-button>
            </template>
          </div>
          <h3>最近三次有效快照</h3>
          <p v-if="!detail.snapshots.length">暂无快照</p>
          <el-collapse v-else>
            <el-collapse-item v-for="(snapshot, index) in detail.snapshots" :key="snapshot.taskId" :name="snapshot.taskId"
              :title="`${formatBeijingDateTime(snapshot.time)} · ${snapshot.ruleVersion} · ${snapshot.analysis.issues.length} 条命中`">
              <p v-if="snapshot.analysis.reviewReason">{{ labelReason(snapshot.analysis.reviewReason) }}</p>
              <p v-if="snapshotChanges(index)">{{ snapshotChanges(index) }}</p>
              <ul v-if="snapshot.analysis.issues.length">
                <li v-for="item in snapshot.analysis.issues" :key="item.code">{{ nameRule(item.code) }}</li>
              </ul>
            </el-collapse-item>
          </el-collapse>
        </template>
      </div>
    </el-drawer>

    <el-dialog v-model="settingsVisible" title="质量初筛策略" width="min(540px, 94vw)">
      <el-form label-position="top">
        <el-form-item label="在健康检查中启用质量初筛"><el-switch v-model="settings.enabled" /></el-form-item>
        <el-form-item label="检查范围">
          <el-radio-group v-model="settings.allSites"><el-radio :value="false">试点域名</el-radio><el-radio :value="true">全部健康检查目标</el-radio></el-radio-group>
        </el-form-item>
        <el-form-item v-if="!settings.allSites" label="试点域名">
          <el-input v-model="settings.domains" type="textarea" :rows="5" placeholder="每行一个域名" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="settingsVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="saveSettings">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="confirmationVisible" :title="`确认 ${nameRule(confirmationRule)}`" width="min(460px, 94vw)">
      <el-form label-position="top">
        <el-form-item label="确认类型">
          <el-radio-group v-model="confirmation.type"><el-radio value="ACKNOWLEDGED">已知情</el-radio><el-radio value="INTENTIONAL">刻意设置</el-radio></el-radio-group>
        </el-form-item>
        <el-form-item label="有效期（天）"><el-input-number v-model="confirmation.validDays" :min="1" :max="180" /></el-form-item>
        <el-form-item label="备注"><el-input v-model="confirmation.note" type="textarea" :maxlength="500" /></el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="confirmationVisible = false">取消</el-button>
        <el-button type="primary" :loading="writingConfirmation" @click="saveConfirmation">保存确认</el-button>
      </template>
    </el-dialog>
  </section>
</template>

<script setup>
import { computed, onUnmounted, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { getSiteQuality, getSiteQualityDetail, getSiteQualityConfig, updateSiteQualityConfig, exportSiteQuality,
  confirmSiteQuality, revokeSiteQuality } from '@/api/crawler'
import { useUserStore } from '@/store/user'
import { formatBeijingDateTime } from '@/utils/dateTime'

const props = defineProps({ refreshKey: Number, canConfigure: Boolean })
const user = useUserStore()
const canConfirm = computed(() => (user.userInfo?.roles || []).some(role => ['ROLE_ADMIN', 'ROLE_OPERATOR'].includes(role)))
const statuses = {
  CRITICAL: { label: '有关键问题', tag: 'danger', card: 'red' },
  REVIEW: { label: '待复核', tag: 'warning', card: 'neutral' },
  IMPROVE: { label: '有改进项', tag: 'warning', card: 'blue' },
  NOT_CHECKED: { label: '未检查', tag: 'info', card: 'neutral' },
  CLEAN: { label: '样本内未发现问题', tag: 'success', card: 'green' },
}
const reasons = {
  NEVER_CHECKED: '尚无检查记录', REQUEST_TIMEOUT: '首页请求超时', CHALLENGE: '首页验证页', RATE_LIMITED: '首页限流',
  ACCESS_RESTRICTED: '首页访问受限', NO_RESPONSE: '未取得首页响应', HTTP_STATUS: '首页 HTTP 状态异常',
  PARTIAL_RESPONSE: '首页响应不完整', CROSS_DOMAIN_REDIRECT: '跨域跳转待确认', HTML_TOO_LARGE: '首页正文超限',
  EMPTY_RESPONSE: '首页为空', NON_HTML: '首页响应非 HTML', CONTENT_ENCODING: '响应编码未覆盖', BODY_TOO_SHORT: '首页响应过短',
  HTTP_200_ERROR_PAGE: 'HTTP 200 错误模板', PARSE_TIMEOUT: '解析超时', PARSE_ERROR: '解析异常', PARSE_INTERRUPTED: '解析中断',
  PARSER_BUSY: '解析暂不可用', CLIENT_RENDERED: '客户端渲染待复核', POSSIBLE_PLACEHOLDER: '疑似占位页', RULE_REVIEW: '规则命中待复核',
}
const ruleNames = {
  'Q-001': '首页 noindex', 'Q-002': 'Title 缺失或空白', 'Q-003': 'Title 相互冲突',
  'Q-004': 'Meta Description 缺失或空白', 'Q-005': 'Meta Description 相互冲突', 'Q-006': 'Canonical 无效',
  'Q-007': 'Canonical 相互冲突', 'Q-008': 'Canonical 指向其他域名', 'Q-009': '首页占位', 'Q-010': '默认安装页',
  'Q-011': '静态首页无显式 H1', 'Q-012': '静态首页正文较短', 'Q-013': '首页跨域跳转',
  'Q-014': '首页身份标记跨域', 'Q-015': '首页标题过长',
}
const evidenceLabels = {
  first: '第一个值', second: '第二个值', count: '命中数量', title: '标题', description: '描述', reason: '原因',
  canonical: 'Canonical 目标', finalHost: '最终域名', template: '模板', visibleH1: '非空 H1 数', textLength: '正文字符数', excerpt: '正文片段',
  openGraphUrl: 'Open Graph URL', websiteUrl: 'WebSite URL', websiteId: 'WebSite 标识 URL',
  organizationUrl: '站点发布组织 URL', organizationId: '站点发布组织标识 URL', breadcrumbHome: '面包屑首页 URL', titleLength: '标题字符数',
}
const labelReason = code => reasons[code] || code || '—'
const nameRule = code => ruleNames[code] || code
const issueLabel = entry => entry.confirmed ? '已确认' : entry.issue.needsReview ? '待复核'
  : ({ CRITICAL: '关键', IMPROVE: '改进', HINT: '提示' })[entry.issue.severity]
const initialFilters = () => ({ status: '', reason: '', userGroup: '', adminName: '', keyword: '', ruleCode: '' })
const filters = reactive(initialFilters())
const appliedFilters = ref(initialFilters())
const displayedFilters = ref(null)
const page = ref(1)
const size = ref(20)
const overview = ref({ total: 0, counts: {}, records: [], reasons: [], userGroups: [], adminNames: [] })
const loading = ref(false)
const loadFailed = ref(false)
const exporting = ref('')
const canExport = computed(() => displayedFilters.value && !loading.value && !loadFailed.value && !exporting.value)
const detailVisible = ref(false)
const detailLoading = ref(false)
const detail = ref(null)
const settingsVisible = ref(false)
const saving = ref(false)
const settings = reactive({ enabled: false, allSites: false, domains: '' })
const confirmationVisible = ref(false)
const confirmationRule = ref('')
const confirmationTask = ref('')
const confirmation = reactive({ type: 'ACKNOWLEDGED', validDays: 90, note: '' })
const writingConfirmation = ref(false)
let requestId = 0
let detailRequestId = 0

async function load() {
  const id = ++requestId
  const selectedFilters = { ...appliedFilters.value }
  const selectedPage = page.value
  const selectedSize = size.value
  loading.value = true
  loadFailed.value = false
  try {
    const { data } = await getSiteQuality({ ...selectedFilters, page: selectedPage, size: selectedSize })
    if (id !== requestId) return
    const lastPage = Math.max(1, Math.ceil(data.total / selectedSize))
    if (selectedPage > lastPage) {
      page.value = lastPage
      return
    }
    overview.value = data
    displayedFilters.value = selectedFilters
  } catch {
    if (id === requestId) loadFailed.value = true
  } finally { if (id === requestId) loading.value = false }
}
function search() {
  appliedFilters.value = { ...filters }
  page.value = 1
}
function resetFilters() { Object.assign(filters, initialFilters()); search() }
function statusCount(code) { return overview.value.statusOptions?.[code] ?? overview.value.counts?.[code] ?? 0 }
function toggleStatus(code) {
  filters.status = filters.status === code ? '' : code
  search()
}

async function openDetail(siteId) {
  const id = ++detailRequestId
  if (detail.value?.site.siteId !== siteId) detail.value = null
  detailVisible.value = true
  detailLoading.value = true
  try {
    const { data } = await getSiteQualityDetail(siteId)
    if (id === detailRequestId) detail.value = data
  } finally { if (id === detailRequestId) detailLoading.value = false }
}

async function download(format) {
  if (!canExport.value) return
  exporting.value = format
  try {
    const { data } = await exportSiteQuality(format, displayedFilters.value)
    const url = URL.createObjectURL(data)
    const link = document.createElement('a')
    link.href = url
    link.download = `site-quality.${format}`
    link.click()
    setTimeout(() => URL.revokeObjectURL(url), 0)
  } finally { exporting.value = '' }
}

async function openSettings() {
  const { data } = await getSiteQualityConfig()
  Object.assign(settings, data, { domains: data.domains.join('\n') })
  settingsVisible.value = true
}
async function saveSettings() {
  saving.value = true
  try {
    const domains = settings.domains.split(/[\s,，]+/).filter(Boolean)
    await updateSiteQualityConfig({ ...settings, domains })
    settingsVisible.value = false
    ElMessage.success('质量策略已保存')
  } finally { saving.value = false }
}

function openConfirmation(entry) {
  confirmationRule.value = entry.issue.code
  confirmationTask.value = entry.taskId
  Object.assign(confirmation, { type: entry.issue.code === 'Q-013' ? 'INTENTIONAL' : 'ACKNOWLEDGED', validDays: 90, note: '' })
  confirmationVisible.value = true
}
async function saveConfirmation() {
  const { siteId } = detail.value.site
  writingConfirmation.value = true
  try {
    await confirmSiteQuality(siteId, confirmationRule.value, { ...confirmation, taskId: confirmationTask.value })
    confirmationVisible.value = false
    await Promise.all([openDetail(siteId), load()])
  } finally { writingConfirmation.value = false }
}
async function removeConfirmation(entry) {
  const { siteId } = detail.value.site
  writingConfirmation.value = true
  try {
    await revokeSiteQuality(siteId, entry.issue.code)
    await Promise.all([openDetail(siteId), load()])
  } finally { writingConfirmation.value = false }
}
function snapshotChanges(index) {
  const [current, previous] = detail.value.snapshots.slice(index, index + 2)
  if (!previous) return ''
  if (current.ruleVersion !== previous.ruleVersion) return '规则版本不同，按各次命中查看。'
  const newCodes = current.analysis.issues.map(issue => issue.code)
  const oldCodes = previous.analysis.issues.map(issue => issue.code)
  const added = newCodes.filter(code => !oldCodes.includes(code)).map(nameRule)
  const removed = oldCodes.filter(code => !newCodes.includes(code)).map(nameRule)
  if (!added.length && !removed.length) return '规则命中与前次相同。'
  return [added.length && `新增 ${added.join('、')}`, removed.length && `移除 ${removed.join('、')}`].filter(Boolean).join(' · ')
}

watch([appliedFilters, page, size, () => props.refreshKey], load, { immediate: true })
onUnmounted(() => { requestId++; detailRequestId++ })
</script>

<style scoped>
.quality-summary { display: grid; grid-template-columns: repeat(5, minmax(0, 1fr)); gap: var(--cf-space-4); margin-bottom: var(--cf-space-4); }
.quality-summary-item { position: relative; min-width: 0; display: grid; }
.quality-summary-button { position: absolute; inset: 0; border: 0; border-radius: var(--cf-radius); background: transparent; cursor: pointer; }
.quality-summary-button:focus-visible, .quality-summary-item.is-selected .quality-summary-button { outline: 2px solid var(--cf-primary); outline-offset: -2px; }
.quality-filters :deep(.el-select), .quality-filters :deep(.el-input) { width: 155px; }
.quality-actions { display: flex; flex-wrap: wrap; gap: 8px; margin-block: 12px; }
.quality-actions :deep(.el-button) { margin-left: 0; }
.quality-pagination { justify-content: flex-end; flex-wrap: wrap; margin-top: var(--cf-space-4); }
.quality-detail { min-height: 6rem; }
.quality-detail h3 { margin-top: 1.5rem; }
.quality-issue { padding: 12px 0; border-bottom: 1px solid var(--el-border-color-light); }
.quality-issue .el-tag { margin-left: 8px; }
.quality-issue dl { display: grid; grid-template-columns: minmax(95px, max-content) minmax(0, 1fr); gap: 4px 12px; }
.quality-issue dd { margin: 0; overflow-wrap: anywhere; }
@media (max-width: 900px) { .quality-summary { grid-template-columns: repeat(2, minmax(0, 1fr)); } }
@media (max-width: 540px) { .quality-summary { grid-template-columns: 1fr; } .quality-filters :deep(.el-select), .quality-filters :deep(.el-input) { width: 100%; } }
</style>
