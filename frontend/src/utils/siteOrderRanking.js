export const rankingNumber = value => Number(value || 0).toLocaleString('en-US')

export function rankingAmount(value, currencies) {
  const formatted = Number(value || 0).toLocaleString('en-US', { minimumFractionDigits: 2, maximumFractionDigits: 2 })
  if (!currencies) return formatted
  if (currencies.includes(',')) return `${formatted}（多币种）`
  return currencies === 'USD' ? `$${formatted}` : `${currencies} ${formatted}`
}

// Site timestamps are upstream business wall time, not task UTC timestamps.
export const rankingDate = value => value ? String(value).slice(0, 10) : '—'

export function rankingParams(filters, page, size, sortBy, sortOrder) {
  return {
    page, size, sortBy, sortOrder,
    domain: filters.domain.trim() || undefined,
    adminName: filters.adminName.trim() || undefined,
    userGroup: filters.userGroup || undefined,
    themeName: filters.themeName.trim() || undefined,
    currency: filters.currency.trim().toUpperCase() || undefined,
    siteStartDate: filters.siteDateRange?.[0] || undefined,
    siteEndDate: filters.siteDateRange?.[1] || undefined,
    startDate: filters.orderDateRange?.[0] || undefined,
    endDate: filters.orderDateRange?.[1] || undefined,
  }
}
