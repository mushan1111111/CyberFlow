<template>
  <div class="crawler-page">
    <PageHeader
      eyebrow="DATA SYNC"
      title="收入参数"
      description="维护订单金额核算、人员归属与提成计算所需的参数"
    >
      <template #actions>
        <el-tag v-if="hasChanges" type="warning">有未保存修改</el-tag>
        <el-button v-if="canEditConfig" type="primary" :disabled="!hasChanges" :loading="saving" @click="handleSave">保存参数</el-button>
      </template>
    </PageHeader>

    <DataPanel class="config-section" title="订单相关">
      <el-alert
        title="提成比例采用固定业务规则，无需配置；此处维护订单金额核算参数。"
        type="info"
        :closable="false"
        show-icon
        class="config-tip"
      />
      <div class="rate-summary">
        <div><span>当前汇率</span><strong>{{ number(form.exchangeRate, 4) }}</strong></div>
        <div><span>折算系数</span><strong>{{ percent(form.rateFactor) }}</strong></div>
        <div><span>组长提成</span><strong class="fixed-rule">固定 2%</strong></div>
        <div><span>普通提成阶梯</span><strong class="fixed-rule">3% / 5% / 8%</strong><small>≤3万 / ≤8万 / &gt;8万</small></div>
        <div><span>批量站点提成</span><strong class="fixed-rule">2% / 4% / 6%</strong><small>&lt;5万 / 5–15万 / &gt;15万</small></div>
      </div>

      <el-form :model="form" label-width="150px" class="config-form">
        <el-form-item label="实时汇率">
          <el-input-number v-model="form.exchangeRate" :disabled="!canEditConfig" :precision="4" :step="0.01" />
        </el-form-item>
        <el-form-item label="折算系数">
          <el-input-number v-model="form.rateFactor" :disabled="!canEditConfig" :min="0" :max="1" :precision="4" :step="0.01" />
        </el-form-item>
      </el-form>
    </DataPanel>

    <DataPanel v-if="isAdmin" class="config-section" title="C4PartyPay 通道同步商户">
      <el-form :model="form" label-width="150px" class="config-form">
        <el-form-item label="平台商户名称">
          <el-select v-model="form.c4ChannelMerchants" :disabled="!canEditConfig" multiple filterable allow-create default-first-option placeholder="输入平台商户名称后按 Enter" class="full-width">
            <el-option v-for="merchant in form.c4ChannelMerchants" :key="merchant" :label="merchant" :value="merchant" />
          </el-select>
          <div class="help-text">按平台商户名称精确匹配，只保留名单中的订单通道。名单为空时跳过 C4PartyPay，不影响正常订单同步。</div>
        </el-form-item>
      </el-form>
    </DataPanel>

    <DataPanel class="config-section" title="特殊通道结算与组别排除">
      <el-form :model="form" label-width="150px" class="config-form">
        <el-form-item label="排除组别">
          <el-select v-model="form.excludedUserGroups" :disabled="!canEditConfig" multiple filterable allow-create default-first-option placeholder="输入组别后按回车添加" class="full-width">
            <el-option v-for="group in form.excludedUserGroups" :key="group" :label="group" :value="group" />
          </el-select>
          <div class="help-text">精确匹配组名。排除组别的订单、站点与特殊通道金额不参与列表、导出及统计；原始数据保留，移除排除项后恢复展示。AB 与 A、B 是不同组。</div>
        </el-form-item>
        <el-form-item v-if="isAdmin" label="特殊通道入账方式">
          <el-select v-model="form.specialChannelSource" :disabled="!canEditConfig" class="full-width">
            <el-option label="Excel 上传" value="EXCEL" />
            <el-option label="自动统计" value="AUTO" />
          </el-select>
          <div class="help-text">每次只使用选中的来源入账。切换后按所选来源重新计算历史报表，另一来源的数据保留。</div>
        </el-form-item>
        <el-form-item v-if="isAdmin" label="特殊通道">
          <el-select v-model="form.specialChannels" :disabled="!canEditConfig || form.specialChannelSource !== 'AUTO'" multiple filterable allow-create default-first-option placeholder="选择自动统计的通道" class="full-width">
            <el-option v-for="channel in channelOptions" :key="channel" :label="channel" :value="channel" />
          </el-select>
          <div class="help-text">自动模式按配置通道的 Visa 订单统计；Excel 模式以上传的已去重订单为准。每笔金额、结算方式和提成规则共用。</div>
        </el-form-item>
        <el-form-item label="每笔订单金额">
          <el-input-number v-model="form.specialChannelOrderAmount" :disabled="!canEditConfig" :min="0" :max="1000000" :precision="2" :step="10" />
          <div class="help-text">单位：美元 / 去重订单，默认每笔 30 美元，不再折算 50% 成功率。修改后按新金额重新核算。</div>
        </el-form-item>
        <el-form-item label="结算方式">
          <el-select v-model="form.specialChannelSettlementMode" :disabled="!canEditConfig" class="full-width">
            <el-option label="回款前计入（当前方式）" value="BEFORE_RECOVERY" />
            <el-option label="回款后计入" value="AFTER_RECOVERY" />
          </el-select>
          <div class="help-text">特殊通道成功金额 = 去重订单数 × {{ number(form.specialChannelOrderAmount) }} 美元。</div>
          <div class="help-text">{{ form.specialChannelSettlementMode === 'AFTER_RECOVERY' ? '回款后成功金额 = 普通成功金额 × 回款系数 + 特殊通道成功金额' : '回款后成功金额 =（普通成功金额 + 特殊通道成功金额）× 回款系数' }}。按回款后金额换算人民币并计算提成，实习生同步和组长提成采用同一规则。</div>
        </el-form-item>
      </el-form>
    </DataPanel>

    <DataPanel class="config-section" title="人员相关">
      <el-form :model="form" label-width="150px" class="config-form">
        <el-form-item label="组长配置">
          <el-input v-model="leaderConfigText" :disabled="!canEditConfig" type="textarea" :rows="3" placeholder='{"业务一组":"组长账号"}' />
        </el-form-item>
        <el-form-item label="导师后缀映射">
          <el-input v-model="teacherMapText" :disabled="!canEditConfig" type="textarea" :rows="7" placeholder='{"B-许晓龙":"-xxl"}' />
          <div class="help-text">导师账号作为键，实习生账号后缀作为值；导师归属会自动纳入匹配实习生金额。</div>
        </el-form-item>
        <el-form-item label="多账号合并">
          <el-input v-model="userMergeMapText" :disabled="!canEditConfig" type="textarea" :rows="5" placeholder='{"B-姓名":["B-账号1","B-账号2"]}' />
          <div class="help-text">键为主账号，数组为待合并账号；保存后执行一次站点同步，将站点、订单和用户数据权限统一归属到主账号。</div>
        </el-form-item>
        <el-form-item label="离职员工名单">
          <el-select
            v-model="departedEmployees"
            :disabled="!canEditConfig"
            multiple
            filterable
            allow-create
            default-first-option
            placeholder="输入主账号后按回车添加"
            class="full-width"
          >
            <el-option v-for="employee in departedEmployees" :key="employee" :label="employee" :value="employee" />
          </el-select>
          <div class="help-text">按合并后的主账号精确匹配，仅从个人绩效列表隐藏，不改变历史订单、月度转化、组长汇总和金额。</div>
        </el-form-item>
      </el-form>
    </DataPanel>
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { useUserStore } from '@/store/user'
import { getRevenueConfig, updateRevenueConfig, getRevenueChannels } from '@/api/crawler'

const userStore = useUserStore()
const isAdmin = computed(() => (userStore.userInfo?.roles || []).some(role => String(role).toUpperCase() === 'ROLE_ADMIN'))
const canEditConfig = computed(() => userStore.hasPermission('crawler:revenue:update'))
const saving = ref(false)
const availableChannels = ref([])
const channelOptions = computed(() => [...new Set([...availableChannels.value, ...form.specialChannels])])
const leaderConfigText = ref('{}')
const teacherMapText = ref('{}')
const userMergeMapText = ref('{}')
const departedEmployees = ref([])
const savedSnapshot = ref('')
const form = reactive({ exchangeRate: 6.73, rateFactor: 0.42, excludedUserGroups: ['AB', 'C', 'D'], specialChannelOrderAmount: 30, specialChannels: [], specialChannelSource: 'EXCEL', specialChannelSettlementMode: 'BEFORE_RECOVERY', c4ChannelMerchants: [] })
const hasChanges = computed(() => savedSnapshot.value !== snapshot())

function snapshot() {
  return JSON.stringify({
    ...form,
    leaderConfig: leaderConfigText.value,
    teacherMap: teacherMapText.value,
    userMergeMap: userMergeMapText.value,
    departedEmployees: departedEmployees.value,
  })
}

function number(value, digits = 2) {
  return Number(value || 0).toFixed(digits)
}

function percent(value) { return `${(Number(value || 0) * 100).toFixed(2)}%` }

async function loadConfig() {
  const response = await getRevenueConfig()
  form.exchangeRate = Number(response.data?.exchangeRate ?? 6.73)
  form.rateFactor = Number(response.data?.rateFactor ?? 0.42)
  form.excludedUserGroups = response.data?.excludedUserGroups || ['AB', 'C', 'D']
  form.specialChannelOrderAmount = Number(response.data?.specialChannelOrderAmount ?? 30)
  form.specialChannels = response.data?.specialChannels || []
  form.specialChannelSource = response.data?.specialChannelSource || 'EXCEL'
  form.c4ChannelMerchants = isAdmin.value ? response.data?.c4ChannelMerchants || [] : []
  try { availableChannels.value = isAdmin.value ? (await getRevenueChannels()).data || [] : [] } catch { availableChannels.value = [] }
  form.specialChannelSettlementMode = response.data?.specialChannelSettlementMode || 'BEFORE_RECOVERY'
  leaderConfigText.value = JSON.stringify(response.data?.leaderConfig || {}, null, 2)
  teacherMapText.value = JSON.stringify(response.data?.teacherMap || {}, null, 2)
  userMergeMapText.value = JSON.stringify(response.data?.userMergeMap || {}, null, 2)
  departedEmployees.value = response.data?.departedEmployees || []
  savedSnapshot.value = snapshot()
}

async function handleSave() {
  let payload
  try {
    payload = buildPayload()
  } catch (error) {
    ElMessage.error(error.message || '参数格式不正确')
    return
  }
  saving.value = true
  try {
    await updateRevenueConfig(payload)
    ElMessage.success('收入参数已保存')
    await loadConfig()
  } catch (error) {
    ElMessage.error(error?.message || '保存失败，请稍后重试')
  } finally {
    saving.value = false
  }
}

function parseObject(text, label) {
  let value
  try { value = JSON.parse(text || '{}') } catch { throw new Error(`${label} JSON 格式不正确`) }
  if (!value || typeof value !== 'object' || Array.isArray(value)) throw new Error(`${label}必须是对象`)
  return value
}

function buildPayload() {
  if (!['EXCEL', 'AUTO'].includes(form.specialChannelSource)) throw new Error('请选择有效的特殊通道入账方式')
  if (form.specialChannelOrderAmount === null || form.specialChannelOrderAmount === undefined
      || !Number.isFinite(Number(form.specialChannelOrderAmount)) || Number(form.specialChannelOrderAmount) < 0
      || Number(form.specialChannelOrderAmount) > 1000000
      || Math.abs(Number(form.specialChannelOrderAmount) * 100 - Math.round(Number(form.specialChannelOrderAmount) * 100)) > 1e-6) {
    throw new Error('特殊通道每笔成功金额须在 0 到 1000000 之间，最多两位小数')
  }
  if (!['BEFORE_RECOVERY', 'AFTER_RECOVERY'].includes(form.specialChannelSettlementMode)) throw new Error('请选择有效的特殊通道结算方式')
  const excludedUserGroups = form.excludedUserGroups.map(group => group.trim())
  if (excludedUserGroups.length > 100 || excludedUserGroups.some(group => !/^[\p{L}\p{N}_-]{1,32}$/u.test(group))
      || new Set(excludedUserGroups).size !== excludedUserGroups.length) throw new Error('排除组别不能为空、重复或包含无效字符')
  const specialChannels = form.specialChannels.map(channel => channel.trim())
  if (specialChannels.length > 100 || specialChannels.some(channel => !channel || channel.length > 100)
      || new Set(specialChannels).size !== specialChannels.length) throw new Error('特殊通道不能为空、重复或超过 100 字符')
  const c4ChannelMerchants = form.c4ChannelMerchants.map(merchant => merchant.trim())
  if (c4ChannelMerchants.length > 100 || c4ChannelMerchants.some(merchant => !merchant || merchant.length > 100 || /\p{Cc}/u.test(merchant))
      || new Set(c4ChannelMerchants).size !== c4ChannelMerchants.length) throw new Error('C4PartyPay 商户最多 100 个，名称不能为空、重复、包含控制字符或超过 100 字符')
  const numeric = [form.exchangeRate, form.rateFactor]
  if (numeric.some(value => !Number.isFinite(Number(value)) || Number(value) < 0)
      || Number(form.exchangeRate) <= 0
      || Number(form.rateFactor) > 1) {
    throw new Error('汇率必须大于 0，折算系数必须在 0% 到 100% 之间')
  }
  const normalizedDepartedEmployees = departedEmployees.value.map(employee => employee.trim())
  if (normalizedDepartedEmployees.some(employee => !employee)
      || new Set(normalizedDepartedEmployees).size !== normalizedDepartedEmployees.length) {
    throw new Error('离职员工账号不能为空或重复')
  }
  return {
    exchangeRate: Number(form.exchangeRate),
    rateFactor: Number(form.rateFactor),
    excludedUserGroups,
    ...(isAdmin.value ? { specialChannels, specialChannelSource: form.specialChannelSource, c4ChannelMerchants } : {}),
    specialChannelOrderAmount: Number(form.specialChannelOrderAmount),
    specialChannelSettlementMode: form.specialChannelSettlementMode,
    leaderConfig: parseObject(leaderConfigText.value, '组长配置'),
    teacherMap: parseObject(teacherMapText.value, '导师后缀映射'),
    userMergeMap: parseObject(userMergeMapText.value, '多账号合并'),
    departedEmployees: normalizedDepartedEmployees,
  }
}

onMounted(loadConfig)
</script>

<style scoped>
.crawler-page {
  max-width: 1100px;
  margin: 0 auto;
}

.config-section + .config-section {
  margin-top: var(--cf-space-4);
}

.config-form {
  max-width: 760px;
}

.config-tip {
  margin-bottom: var(--cf-space-4);
}

.rate-summary {
  display: grid;
  grid-template-columns: repeat(5, minmax(0, 1fr));
  gap: var(--cf-space-3);
  margin-bottom: var(--cf-space-5);
}

.rate-summary > div {
  padding: 14px 16px;
  border: 1px solid var(--cf-line);
  border-radius: var(--cf-radius);
  background: var(--cf-surface-sunken);
}

.rate-summary span {
  display: block;
  color: var(--cf-muted);
  font-size: var(--cf-text-small);
}

.rate-summary strong {
  display: block;
  margin-top: 7px;
  color: var(--cf-ink);
  font-size: 20px;
  font-weight: 600;
}

.rate-summary small {
  display: block;
  margin-top: 4px;
  color: var(--cf-subtle);
  font-size: var(--cf-text-small);
  white-space: nowrap;
}

.help-text {
  margin-top: 6px;
  color: var(--cf-muted);
  font-size: var(--cf-text-small);
  line-height: 1.6;
}

.full-width {
  width: 100%;
}

.fixed-rule {
  font-size: var(--cf-text-h3) !important;
}

@media (max-width: 1200px) {
  .rate-summary {
    grid-template-columns: repeat(3, minmax(0, 1fr));
  }
}

@media (max-width: 900px) {
  .rate-summary {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

@media (max-width: 640px) {
  .rate-summary {
    grid-template-columns: 1fr;
  }
}
</style>
