/**
 * @fileoverview 仪表盘数据 API 接口
 * @description 封装数据看板相关的接口，包括概览统计、图表数据、站点/订单/商品列表、
 *              站点收录历史、按域名查询订单等。
 */

import request from '@/utils/request'

/**
 * 获取仪表盘概览统计数据
 * @returns {Promise<Object>} 返回 total_sites, total_orders, total_products, today_orders 等概览指标
 */
export function getOverview(params) {
  return request.get('/admin/dashboard/overview', { params })
}

/** 获取当前数据库 site_info 中实际存在的站点分组。 */
export function getSiteGroups() {
  return request.get('/admin/dashboard/site-groups')
}

/**
 * 获取图表趋势数据
 * @returns {Promise<Object>} 返回 order_trend, index_trend 等图表数据
 */
export function getCharts(params) {
  return request.get('/admin/dashboard/charts', { params })
}

/** 导出站点订单排行为 XLSX。 */
export function exportSiteOrderRanking(params) {
  return request.get('/admin/dashboard/site-order-ranking/export', { params, responseType: 'blob', timeout: 120000 })
}

/** 获取个人绩效、组长提成和建站月度转化率。 */
export function getRevenueSummary(params) {
  return request.get('/admin/dashboard/revenue-summary', { params })
}

/** 导入特殊通道订单，按平台订单号去重。 */
export function importSpecialChannelOrders(file) {
  const data = new FormData()
  data.append('file', file)
  return request.post('/admin/dashboard/special-channel/import', data, { timeout: 120000 })
}

/** 查询全部特殊通道上传记录数量，包含排除组别及所有日期。 */
export function getSpecialChannelSummary() {
  return request.get('/admin/dashboard/special-channel/summary')
}

/** 管理员清空全部特殊通道上传记录。 */
export function clearSpecialChannelOrders() {
  return request.delete('/admin/dashboard/special-channel/clear', { timeout: 120000 })
}

/**
 * 获取站点列表（分页）
 * @param {Object} params - 查询参数 { page, size, adminName, domain, startDate, endDate }
 * @returns {Promise<Object>} 返回 { total, list } 分页结果
 */
export function getSites(params) {
  return request.get('/admin/dashboard/sites', { params })
}

/** 按站点聚合订单，支持全量结果排序与分页。 */
export function getSiteOrderRanking(params) {
  return request.get('/admin/dashboard/site-order-ranking', { params })
}

export function getSiteBehaviorState() {
  return request.get('/admin/dashboard/site-behavior')
}

export function getSiteBehaviorReport(taskId) {
  return request.get(`/admin/dashboard/site-behavior/${taskId}`)
}

export function runSiteBehavior(dateRange) {
  return request.post('/admin/dashboard/site-behavior', dateRange)
}

/** 读取手动 UA 规则（追加到内置 LogPilot UA 规则库）。 */
export function getSiteBehaviorRules() {
  return request.get('/admin/dashboard/site-behavior/rules')
}

/** 保存手动 UA 规则，下一次读取日报时生效。 */
export function updateSiteBehaviorRules(payload) {
  return request.put('/admin/dashboard/site-behavior/rules', payload)
}

/** 管理员清空全部站点资料及收录历史，保留订单与商品。 */
export function clearAllSites() {
  return request.delete('/admin/dashboard/sites/clear')
}

/**
 * 获取订单列表（分页）
 * @param {Object} params - 查询参数 { page, size, orderId, domain, adminName, siteTag, payStatus, currency, country, startDate, endDate }
 * @returns {Promise<Object>} 返回 { total, list } 分页结果
 */
export function getOrders(params) {
  return request.get('/admin/dashboard/orders', { params })
}

/** 管理员清空全部订单（包含当前数据库中的全部站点分组）。 */
export function clearAllOrders() {
  return request.delete('/admin/dashboard/orders/clear')
}

/**
 * 获取商品列表（分页）
 * @param {Object} params - 查询参数 { page, size, domain[], category[], productCategory[], name }
 * @returns {Promise<Object>} 返回 { total, list } 分页结果
 */


/** Cursor-based workspace APIs; list/count/export share one filter contract. */








/** Delete selected products and their crawl fingerprints. */


/** Delete up to 500 newest products in the applied workspace filter and snapshot. */


/** Delete all products matching the current list filters. */


/** Download products in a destination engine's native import CSV layout. */


/** Download normalized crawler fields as an XLSX workbook. */


/**
 * 获取指定站点的 Google 收录指数历史
 * @param {Object} params - 查询参数 { domain }
 * @returns {Promise<Object>} 返回收录数据数组 [{ date, index_count, product_count }, ...]
 */
export function getSiteIndexHistory(params) {
  return request.get('/admin/dashboard/site-index-history', { params })
}

/** 获取按站点、建站者或服务器聚合的最新收录数据。 */
export function getSiteIndexes(params) {
  return request.get('/admin/dashboard/site-indexes', { params })
}

/** 导出当前筛选范围内的全部收录数据。 */
export function exportSiteIndexes(params) {
  return request.get('/admin/dashboard/site-indexes/export', { params, responseType: 'blob', timeout: 120000 })
}

/**
 * 根据域名查询关联订单列表
 * @param {Object} params - 查询参数 { domain, page, size, startDate, endDate }
 * @returns {Promise<Object>} 返回 { total, list } 分页结果
 */
export function getOrdersByDomain(params) {
  return request.get('/admin/dashboard/orders-by-domain', { params })
}
