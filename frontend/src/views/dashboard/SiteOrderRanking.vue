<template>
  <div class="ranking-workspace">
    <PageHeader eyebrow="DATA BOARD" title="站点订单排行" description="按站点比较订单数量、成交金额与收录表现">
      <template #actions>
        <el-button :loading="loading" @click="load">刷新</el-button>
        <el-button type="primary" :loading="exporting" @click="handleExport">导出 Excel</el-button>
      </template>
    </PageHeader>

    <DataPanel>
      <el-form label-position="top" @submit.prevent="search">
        <div class="filter-grid">
          <el-form-item label="购买网站"><el-input v-model="filters.domain" clearable placeholder="输入域名关键词" /></el-form-item>
          <el-form-item label="负责人"><el-input v-model="filters.adminName" clearable placeholder="姓名或建站账号" /></el-form-item>
          <el-form-item label="组别"><el-select v-model="filters.userGroup" clearable placeholder="全部组别"><el-option v-for="option in groupOptions.slice(1)" :key="option.value" :value="option.value" :label="option.label" /></el-select></el-form-item>
          <el-form-item label="主题"><el-input v-model="filters.themeName" clearable placeholder="输入主题关键词" /></el-form-item>
          <el-form-item label="建站日期"><el-date-picker v-model="filters.siteDateRange" type="daterange" value-format="YYYY-MM-DD" start-placeholder="开始日期" end-placeholder="结束日期" /></el-form-item>
          <el-form-item label="订单日期"><el-date-picker v-model="filters.orderDateRange" type="daterange" value-format="YYYY-MM-DD" start-placeholder="开始日期" end-placeholder="结束日期" /></el-form-item>
          <el-form-item label="订单币种"><el-select v-model="filters.currency" clearable filterable allow-create default-first-option placeholder="全部币种"><el-option v-for="currency in currencies" :key="currency" :label="currency" :value="currency" /></el-select></el-form-item>
        </div>
        <div class="filter-actions"><el-button type="primary" native-type="submit" :loading="loading">查询</el-button><el-button @click="reset">重置</el-button></div>
      </el-form>
    </DataPanel>

    <DataPanel title="站点订单排名" :description="`共 ${number(total)} 个站点 · 默认按总订单从高到低排列`">
      <p class="ranking-note">总订单为原始笔数；去重订单沿用邮箱或收货地址去重口径；成功订单为已支付笔数。金额按原币汇总，多币种时建议先筛选币种。Google 收录及商品数取最新快照。</p>
      <el-alert v-if="loadFailed" title="排行加载失败，请点击刷新重试" type="error" :closable="false" show-icon class="load-error" />
      <p class="cf-table-hint">点击列标题排序，左右滑动查看更多字段</p>
      <el-table ref="tableRef" v-loading="loading" :data="rows" stripe :max-height="640" :default-sort="{ prop: 'total_orders', order: 'descending' }" empty-text="暂无匹配的站点数据" @sort-change="changeSort">
        <el-table-column label="#" width="60" :fixed="isNarrow ? false : 'left'"><template #default="{ $index }">{{ (page - 1) * size + $index + 1 }}</template></el-table-column>
        <el-table-column prop="site_domain" label="购买网站" min-width="220" sortable="custom" show-overflow-tooltip :fixed="isNarrow ? false : 'left'" />
        <el-table-column prop="admin_name" label="负责人" min-width="150" sortable="custom" show-overflow-tooltip><template #default="{ row }">{{ row.admin_name || row.builder_username || '未分配' }}</template></el-table-column>
        <el-table-column prop="user_group" label="组别" width="90" sortable="custom"><template #default="{ row }"><el-tag v-if="row.user_group" size="small" effect="plain" :style="groupTagStyle(row.user_group)">{{ row.user_group }}</el-tag><span v-else>—</span></template></el-table-column>
        <el-table-column prop="created_at" label="建站日期" width="140" sortable="custom"><template #default="{ row }">{{ dateOnly(row.created_at) }}</template></el-table-column>
        <el-table-column prop="theme_name" label="主题" min-width="150" sortable="custom" show-overflow-tooltip><template #default="{ row }">{{ row.theme_name || '—' }}</template></el-table-column>
        <el-table-column label="站点分类" min-width="180" show-overflow-tooltip><template #default="{ row }">{{ formatSiteCategories(row.cat_names, row.product_category) }}</template></el-table-column>
        <el-table-column prop="index_count" label="Google收录" width="140" align="right" sortable="custom"><template #default="{ row }">{{ number(row.index_count) }}</template></el-table-column>
        <el-table-column prop="product_count" label="商品数" width="120" align="right" sortable="custom"><template #default="{ row }">{{ number(row.product_count) }}</template></el-table-column>
        <el-table-column prop="total_orders" label="总订单" width="115" align="right" sortable="custom"><template #default="{ row }">{{ number(row.total_orders) }}</template></el-table-column>
        <el-table-column prop="total_amount" label="总订单金额" min-width="170" align="right" sortable="custom"><template #default="{ row }">{{ amount(row.total_amount, row.currencies) }}</template></el-table-column>
        <el-table-column prop="deduplicated_orders" label="去重订单" width="130" align="right" sortable="custom"><template #default="{ row }">{{ number(row.deduplicated_orders) }}</template></el-table-column>
        <el-table-column prop="successful_orders" label="成功订单" width="130" align="right" sortable="custom"><template #default="{ row }">{{ number(row.successful_orders) }}</template></el-table-column>
        <el-table-column prop="successful_amount" label="成功金额" min-width="170" align="right" sortable="custom"><template #default="{ row }">{{ amount(row.successful_amount, row.currencies) }}</template></el-table-column>
      </el-table>
      <div class="pagination"><el-pagination v-model:current-page="page" v-model:page-size="size" :total="total" :page-sizes="[10, 20, 50, 100]" :layout="isNarrow ? 'prev, pager, next' : 'total, sizes, prev, pager, next, jumper'" background @current-change="load" @size-change="changeSize" /></div>
    </DataPanel>
  </div>
</template>

<script setup>
import { onMounted, reactive, ref } from 'vue'
import { useMediaQuery } from '@vueuse/core'
import { ElMessage } from 'element-plus'
import PageHeader from '@/components/PageHeader.vue'
import DataPanel from '@/components/DataPanel.vue'
import { getSiteOrderRanking, exportSiteOrderRanking } from '@/api/dashboard'
import { useSiteGroups } from '@/composables/useSiteGroups'
import { formatSiteCategories, groupTagStyle } from '@/utils/sitePresentation'
import { rankingAmount as amount, rankingNumber as number, rankingDate as dateOnly, rankingParams } from '@/utils/siteOrderRanking'

const isNarrow = useMediaQuery('(max-width: 768px)')
const { groupOptions, loadSiteGroups } = useSiteGroups()
const currencies = ['USD', 'EUR', 'GBP', 'JPY', 'CNY', 'AUD', 'CAD']
const defaults = () => ({ domain: '', adminName: '', userGroup: '', themeName: '', siteDateRange: [], orderDateRange: [], currency: '' })
const filters = reactive(defaults())
const appliedFilters = ref(defaults())
const rows = ref([])
const total = ref(0)
const page = ref(1)
const size = ref(20)
const loading = ref(false)
const exporting = ref(false)
const loadFailed = ref(false)
const tableRef = ref()
const sortBy = ref('total_orders')
const sortOrder = ref('desc')
let requestId = 0

async function load() {
  const currentRequest = ++requestId
  loading.value = true
  loadFailed.value = false
  try {
    const response = await getSiteOrderRanking(rankingParams(appliedFilters.value, page.value, size.value, sortBy.value, sortOrder.value))
    if (currentRequest !== requestId) return
    rows.value = response.data.list || []
    total.value = Number(response.data.total || 0)
  } catch {
    if (currentRequest !== requestId) return
    rows.value = []
    total.value = 0
    loadFailed.value = true
  } finally {
    if (currentRequest === requestId) loading.value = false
  }
}

function search() {
  appliedFilters.value = { ...filters, siteDateRange: [...(filters.siteDateRange || [])], orderDateRange: [...(filters.orderDateRange || [])] }
  page.value = 1
  load()
}
async function handleExport() {
  exporting.value = true
  try {
    const params = rankingParams(appliedFilters.value, page.value, size.value, sortBy.value, sortOrder.value)
    const response = await exportSiteOrderRanking(params)
    const disposition = response.headers?.['content-disposition'] || ''
    const match = disposition.match(/filename\*=UTF-8''([^;]+)/i)
    let fileName = match ? decodeURIComponent(match[1]) : `站点排行-${new Date().toISOString().slice(0, 10)}.xlsx`
    const url = URL.createObjectURL(new Blob([response.data]))
    const link = document.createElement('a')
    link.href = url
    link.download = fileName
    document.body.appendChild(link)
    link.click()
    link.remove()
    URL.revokeObjectURL(url)
    ElMessage.success('导出成功')
  } catch {
    ElMessage.error('导出失败，请重试')
  } finally {
    exporting.value = false
  }
}
function reset() {
  Object.assign(filters, defaults())
  appliedFilters.value = defaults()
  page.value = 1
  tableRef.value?.sort('total_orders', 'descending')
}
function changeSort({ prop, order }) {
  sortBy.value = order ? prop : 'total_orders'
  sortOrder.value = order === 'ascending' ? 'asc' : 'desc'
  page.value = 1
  load()
}
function changeSize() {
  page.value = 1
  load()
}
onMounted(() => { loadSiteGroups(); load() })
</script>

<style scoped>
.ranking-workspace { display: flex; flex-direction: column; gap: 24px; min-width: 0; }
.filter-grid { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 0 20px; }
.filter-grid :deep(.el-select), .filter-grid :deep(.el-date-editor) { width: 100%; min-width: 0; }
.filter-actions { display: flex; gap: 8px; }
.filter-actions :deep(.el-button + .el-button) { margin-left: 0; }
.ranking-note { margin: 0 0 16px; color: var(--cf-muted); font-size: 13px; line-height: 1.8; }
.load-error { margin-bottom: 16px; }
.pagination { display: flex; justify-content: flex-end; margin-top: 24px; overflow-x: auto; }
@media (max-width: 1100px) { .filter-grid { grid-template-columns: repeat(2, minmax(0, 1fr)); } }
@media (max-width: 640px) { .filter-grid { grid-template-columns: minmax(0, 1fr); } }
</style>
