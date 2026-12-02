/** Derived metrics and table helpers for the LogPilot add-to-cart and checkout report. */

export const BEHAVIOR_METRICS = ['requests', 'botRequests', 'cartRequests', 'checkoutRequests', 'orderCompletedRequests']

// Request-count ratios, not visitor conversion: reports aggregate requests per site and UA.
export function behaviorRate(part, whole) {
  const denominator = Number(whole || 0)
  return denominator > 0 ? Number(part || 0) / denominator : null
}

export function behaviorSummary(sites = []) {
  const total = { requests: 0, botRequests: 0, cartRequests: 0, checkoutRequests: 0, orderCompletedRequests: 0 }
  for (const site of sites) {
    for (const metric of BEHAVIOR_METRICS) total[metric] += Number(site[metric] || 0)
  }
  return {
    ...total,
    cartRate: behaviorRate(total.cartRequests, total.requests),
    checkoutRate: behaviorRate(total.checkoutRequests, total.cartRequests),
    orderRate: behaviorRate(total.orderCompletedRequests, total.checkoutRequests),
  }
}

function withRates(row) {
  return {
    ...row,
    owner: row.adminName || row.builderUsername || null,
    cartRate: behaviorRate(row.cartRequests, row.requests),
    checkoutRate: behaviorRate(row.checkoutRequests, row.cartRequests),
    orderRate: behaviorRate(row.orderCompletedRequests, row.checkoutRequests),
    orderDiff: Number(row.orderCompletedRequests || 0) - Number(row.orderCount || 0),
  }
}

function mergeDomains(sites) {
  const merged = new Map()
  for (const site of sites) {
    const domain = site.domain || ''
    let row = merged.get(domain)
    if (!row) {
      // Site metadata is per domain, so the first server row carries the shared fields.
      row = { ...site, machines: new Set() }
      for (const metric of BEHAVIOR_METRICS) row[metric] = 0
      delete row.machine
      merged.set(domain, row)
    }
    for (const metric of BEHAVIOR_METRICS) row[metric] += Number(site[metric] || 0)
    if (site.machine) row.machines.add(site.machine)
  }
  return [...merged.values()].map(({ machines, ...row }) => ({ ...row, machineCount: machines.size }))
}

/** Merge the same domain across source servers when grouping by domain; keep server rows otherwise. */
export function aggregateSites(sites = [], groupBy = 'server') {
  const rows = groupBy === 'domain' ? mergeDomains(sites) : sites.map(site => ({ ...site, machineCount: 1 }))
  return rows.map(withRates)
}

/** Group log metrics and the latest indexing snapshot by source server. */
export function summarizeByServer(sites = []) {
  const servers = new Map()
  for (const site of sites) {
    const machine = String(site.machine || '').trim()
    if (!machine) continue
    let row = servers.get(machine)
    if (!row) {
      row = {
        machine, sites: 0, indexedSites: 0, indexTotal: 0,
        requests: 0, cartRequests: 0, checkoutRequests: 0, orderCompletedRequests: 0,
      }
      servers.set(machine, row)
    }
    row.sites += 1
    if (site.indexedAt != null) {
      const indexCount = Number(site.indexCount || 0)
      row.indexTotal += indexCount
      if (indexCount > 0) row.indexedSites += 1
    }
    row.requests += Number(site.requests || 0)
    row.cartRequests += Number(site.cartRequests || 0)
    row.checkoutRequests += Number(site.checkoutRequests || 0)
    row.orderCompletedRequests += Number(site.orderCompletedRequests || 0)
  }
  return [...servers.values()]
    .map(row => ({
      ...row,
      cartRate: behaviorRate(row.cartRequests, row.requests),
      checkoutRate: behaviorRate(row.checkoutRequests, row.cartRequests),
      orderRate: behaviorRate(row.orderCompletedRequests, row.checkoutRequests),
    }))
    .sort((left, right) => right.checkoutRequests - left.checkoutRequests
      || left.machine.localeCompare(right.machine, 'zh-CN'))
}

export function indexStatusKey(row = {}) {
  if (row.indexedAt == null) return 'missing'
  return Number(row.indexCount || 0) > 0 ? 'indexed' : 'unindexed'
}

/** Raw report rows do not carry the computed owner field, so fall back to the site owner columns. */
export function matchesSiteFilters(row = {}, filters = {}) {
  const domain = String(filters.domain || '').trim().toLowerCase()
  const owner = String(filters.owner || '').trim().toLowerCase()
  const theme = String(filters.theme || '').trim().toLowerCase()
  if (filters.machine && String(row.machine || '') !== filters.machine) return false
  if (domain && !String(row.domain || '').toLowerCase().includes(domain)) return false
  if (owner && !String(row.owner || row.adminName || row.builderUsername || '').toLowerCase().includes(owner)) return false
  if (theme && !String(row.themeName || '').toLowerCase().includes(theme)) return false
  if (filters.indexStatus && indexStatusKey(row) !== filters.indexStatus) return false
  return true
}

/** Compare log completion-page hits with database orders on one displayed row. */
export function matchesComparison(row = {}, comparison = '') {
  const completed = Number(row.orderCompletedRequests || 0)
  const orders = Number(row.orderCount || 0)
  if (comparison === 'completed') return completed > 0
  if (comparison === 'ordered') return orders > 0
  if (comparison === 'more') return completed > orders
  if (comparison === 'less') return completed < orders
  return true
}

const TEXT_COLUMNS = new Set(['domain', 'machine', 'owner', 'themeName'])

export function sortSites(rows = [], prop = 'checkoutRequests', order = 'descending') {
  const key = prop || 'checkoutRequests'
  const direction = order === 'ascending' ? 1 : -1
  return [...rows].sort((left, right) => {
    if (TEXT_COLUMNS.has(key)) {
      return direction * String(left[key] || '').localeCompare(String(right[key] || ''), 'en')
    }
    const leftValue = Number(left[key] ?? 0)
    const rightValue = Number(right[key] ?? 0)
    if (leftValue !== rightValue) return direction * (leftValue - rightValue)
    return String(left.domain || '').localeCompare(String(right.domain || ''), 'en')
  })
}

function percentText(rate) {
  return rate == null ? '' : `${(rate * 100).toFixed(2)}%`
}

function csvCell(value) {
  const text = value == null ? '' : String(value)
  return /[",\r\n]/.test(text) ? `"${text.replace(/"/g, '""')}"` : text
}

/** Split a pasted UA token list on newlines or common separators and drop duplicates. */
export function parseUaTokens(value = '') {
  const tokens = String(value).split(/[\n\r,，;；]+/).map(token => token.trim()).filter(Boolean)
  return [...new Set(tokens)]
}

const INDEX_LABELS = { indexed: '已收录', unindexed: '未收录', missing: '未采集' }

export function indexStatus(row = {}) {
  return INDEX_LABELS[indexStatusKey(row)]
}

/** UTF-8 BOM keeps Excel from misreading the Chinese headers. */
export function behaviorCsv(rows = [], groupBy = 'server') {
  const byServer = groupBy !== 'domain'
  const header = ['域名', '日志覆盖', byServer ? '来源服务器' : '服务器数', '归属', '组别', '主题', '收录状态', '收录数',
    '日志请求量', '爬虫与自动化请求（200）', '加购请求', '结算页访问', '下单完成', '实际订单', '完成-订单差',
    '加购率', '加购后结算率', '结算→完成率']
  const body = rows.map(row => [
    row.domain,
    row.logCovered === false ? '无' : '有',
    byServer ? row.machine : row.machineCount,
    row.owner || '未分配',
    row.userGroup ? `${row.userGroup}组` : '未分组',
    row.themeName || '',
    indexStatus(row),
    row.indexedAt == null ? '' : Number(row.indexCount || 0),
    row.requests,
    row.botRequests,
    row.cartRequests,
    row.checkoutRequests,
    Number(row.orderCompletedRequests || 0),
    Number(row.orderCount || 0),
    Number(row.orderDiff || 0),
    percentText(row.cartRate),
    percentText(row.checkoutRate),
    percentText(row.orderRate),
  ])
  return `\ufeff${[header, ...body].map(cells => cells.map(csvCell).join(',')).join('\r\n')}`
}
