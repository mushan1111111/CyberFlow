package com.cyberflow.admin.dashboard.service;

import com.cyberflow.admin.common.DataScopeService;
import com.cyberflow.admin.dashboard.mapper.SiteOrderRankingMapper;
import com.cyberflow.admin.dashboard.model.SiteOrderRankingQuery;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

@Service
@RequiredArgsConstructor
public class SiteOrderRankingService {
    private static final Set<String> SORT_COLUMNS = Set.of("site_domain", "admin_name", "user_group", "created_at",
            "theme_name", "index_count", "product_count", "total_orders", "total_amount", "deduplicated_orders",
            "successful_orders", "successful_amount");
    private final SiteOrderRankingMapper mapper;
    private final DataScopeService dataScopeService;

    public Map<String, Object> list(SiteOrderRankingQuery query) {
        String sortBy = query.getSortBy();
        if (!SORT_COLUMNS.contains(sortBy == null ? "" : sortBy)) {
            throw new IllegalArgumentException("不支持的排序字段");
        }
        String direction = query.getSortOrder();
        if (!"asc".equalsIgnoreCase(direction) && !"desc".equalsIgnoreCase(direction)) {
            throw new IllegalArgumentException("排序方向必须为 asc 或 desc");
        }
        Map<String, Object> filters = new LinkedHashMap<>();
        var scope = dataScopeService.current();
        filters.put("ownerName", scope.administrator() ? null : scope.ownOwnerFilter());
        filters.put("domain", trimmed(query.getDomain()));
        filters.put("adminName", trimmed(query.getAdminName()));
        filters.put("themeName", trimmed(query.getThemeName()));
        String group = trimmed(query.getUserGroup());
        filters.put("userGroup", "ALL".equalsIgnoreCase(group) ? null : group);
        String currency = trimmed(query.getCurrency());
        if (currency != null && !currency.matches("[A-Za-z]{3}")) {
            throw new IllegalArgumentException("币种必须为三位字母代码");
        }
        filters.put("currency", currency == null ? null : currency.toUpperCase(java.util.Locale.ROOT));
        dates(filters, "siteStartDate", query.getSiteStartDate(), "siteEndDate", query.getSiteEndDate());
        dates(filters, "startDate", query.getStartDate(), "endDate", query.getEndDate());
        int page = Math.max(1, query.getPage());
        int size = Math.max(1, Math.min(100, query.getSize()));
        var result = new LinkedHashMap<String, Object>();
        result.put("total", mapper.count(filters));
        result.put("list", mapper.list(filters, sortBy, direction.toUpperCase(java.util.Locale.ROOT), (long) (page - 1) * size, size));
        result.put("page", page);
        result.put("size", size);
        return result;
    }

    private static String trimmed(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static void dates(Map<String, Object> filters, String startKey, String start, String endKey, String end) {
        try {
            LocalDate from = trimmed(start) == null ? null : LocalDate.parse(start.trim());
            LocalDate to = trimmed(end) == null ? null : LocalDate.parse(end.trim());
            if (from != null && to != null && from.isAfter(to)) throw new IllegalArgumentException("开始日期不能晚于结束日期");
            filters.put(startKey, from == null ? null : from.toString());
            filters.put(endKey, to == null ? null : to.toString());
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("日期格式必须为 YYYY-MM-DD");
        }
    }
}
