package com.cyberflow.admin.dashboard.service;

import com.cyberflow.admin.common.DataScopeService;
import com.cyberflow.admin.dashboard.mapper.SiteOrderRankingMapper;
import com.cyberflow.admin.dashboard.model.SiteOrderRankingQuery;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.IndexedColors;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;

@Service
@RequiredArgsConstructor
public class SiteOrderRankingService {
    private static final Set<String> SORT_COLUMNS = Set.of("site_domain", "admin_name", "user_group", "created_at",
            "theme_name", "index_count", "product_count", "total_orders", "total_amount", "deduplicated_orders",
            "successful_orders", "successful_amount");
    private final SiteOrderRankingMapper mapper;
    private final DataScopeService dataScopeService;

    /** Columns emitted by the ranking workbook, mirroring the list columns. */
    private static final List<Column> RANKING_COLUMNS = List.of(
            new Column("站点域名", "site_domain", 28),
            new Column("负责人", "admin_name", 16),
            new Column("建站账号", "builder_username", 16),
            new Column("组别", "user_group", 10),
            new Column("建站日期", "created_at", 14),
            new Column("主题", "theme_name", 20),
            new Column("站点分类", "product_category", 20),
            new Column("Google收录", "index_count", 12),
            new Column("商品数", "product_count", 12),
            new Column("总订单", "total_orders", 12),
            new Column("去重订单", "deduplicated_orders", 12),
            new Column("成功订单", "successful_orders", 12),
            new Column("总订单金额", "total_amount", 14),
            new Column("成功金额", "successful_amount", 14)
    );

    public Map<String, Object> list(SiteOrderRankingQuery query) {
        String sortBy = query.getSortBy();
        if (!SORT_COLUMNS.contains(sortBy == null ? "" : sortBy)) {
            throw new IllegalArgumentException("不支持的排序字段");
        }
        String direction = query.getSortOrder();
        if (!"asc".equalsIgnoreCase(direction) && !"desc".equalsIgnoreCase(direction)) {
            throw new IllegalArgumentException("排序方向必须为 asc 或 desc");
        }
        Map<String, Object> filters = buildFilters(query);
        int page = Math.max(1, query.getPage());
        int size = Math.max(1, Math.min(100, query.getSize()));
        var result = new LinkedHashMap<String, Object>();
        result.put("total", mapper.count(filters));
        result.put("list", mapper.list(filters, sortBy, direction.toUpperCase(java.util.Locale.ROOT), (long) (page - 1) * size, size));
        result.put("page", page);
        result.put("size", size);
        return result;
    }

    /** Export every matching ranking row (no pagination) as an XLSX workbook. */
    public void exportExcel(SiteOrderRankingQuery query, OutputStream outputStream) throws IOException {
        String sortBy = query.getSortBy();
        if (!SORT_COLUMNS.contains(sortBy == null ? "" : sortBy)) sortBy = "total_orders";
        String direction = query.getSortOrder();
        if (!"asc".equalsIgnoreCase(direction) && !"desc".equalsIgnoreCase(direction)) direction = "desc";
        Map<String, Object> filters = buildFilters(query);
        List<Map<String, Object>> rows = mapper.listAll(filters, sortBy, direction.toUpperCase(java.util.Locale.ROOT));
        List<Map<String, Object>> items = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("site_domain", Objects.toString(row.get("site_domain"), ""));
            item.put("admin_name", Objects.toString(row.get("admin_name"), ""));
            item.put("builder_username", Objects.toString(row.get("builder_username"), ""));
            item.put("user_group", Objects.toString(row.get("user_group"), ""));
            item.put("created_at", Objects.toString(row.get("created_at"), ""));
            item.put("theme_name", Objects.toString(row.get("theme_name"), ""));
            item.put("product_category", categoryOf(row.get("cat_names"), row.get("product_category")));
            item.put("index_count", number(row.get("index_count")).longValue());
            item.put("product_count", number(row.get("product_count")).longValue());
            item.put("total_orders", number(row.get("total_orders")).longValue());
            item.put("deduplicated_orders", number(row.get("deduplicated_orders")).longValue());
            item.put("successful_orders", number(row.get("successful_orders")).longValue());
            item.put("total_amount", money(number(row.get("total_amount"))));
            item.put("successful_amount", money(number(row.get("successful_amount"))));
            items.add(item);
        }
        writeWorkbook(items, outputStream);
    }

    private Map<String, Object> buildFilters(SiteOrderRankingQuery query) {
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
        return filters;
    }

    private void writeWorkbook(List<Map<String, Object>> items, OutputStream outputStream) throws IOException {
        SXSSFWorkbook workbook = new SXSSFWorkbook(200);
        try (workbook) {
            workbook.setCompressTempFiles(true);
            CellStyle headerStyle = workbook.createCellStyle();
            Font font = workbook.createFont();
            font.setBold(true);
            headerStyle.setFont(font);
            headerStyle.setFillForegroundColor(IndexedColors.LIGHT_CORNFLOWER_BLUE.getIndex());
            headerStyle.setFillPattern(FillPatternType.SOLID_FOREGROUND);

            Sheet sheet = workbook.createSheet("站点排行");
            Row header = sheet.createRow(0);
            for (int i = 0; i < RANKING_COLUMNS.size(); i++) {
                Cell cell = header.createCell(i);
                cell.setCellValue(RANKING_COLUMNS.get(i).header);
                cell.setCellStyle(headerStyle);
                sheet.setColumnWidth(i, RANKING_COLUMNS.get(i).width * 256);
            }
            sheet.createFreezePane(0, 1);
            int rowIndex = 1;
            for (Map<String, Object> item : items) {
                Row row = sheet.createRow(rowIndex++);
                for (int i = 0; i < RANKING_COLUMNS.size(); i++) {
                    Object value = item.get(RANKING_COLUMNS.get(i).key);
                    if (value == null) continue;
                    Cell cell = row.createCell(i);
                    if (value instanceof Number n) {
                        cell.setCellValue(n.doubleValue());
                    } else {
                        cell.setCellValue(String.valueOf(value));
                    }
                }
            }
            sheet.setAutoFilter(new CellRangeAddress(0, Math.max(0, items.size()), 0, RANKING_COLUMNS.size() - 1));
            workbook.write(outputStream);
        } finally {
            workbook.dispose();
        }
    }

    private static String categoryOf(Object catNames, Object productCategory) {
        String raw = Objects.toString(catNames, "").trim();
        if (!raw.isEmpty() && !"[]".equals(raw) && !"null".equalsIgnoreCase(raw)) {
            return raw.replace("[", "").replace("]", "").replace("\"", "").trim();
        }
        return Objects.toString(productCategory, "").trim();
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

    private static BigDecimal number(Object value) {
        try { return new BigDecimal(Objects.toString(value, "0")); }
        catch (NumberFormatException ignored) { return BigDecimal.ZERO; }
    }

    private static BigDecimal money(BigDecimal value) { return value.setScale(2, RoundingMode.HALF_UP); }

    private record Column(String header, String key, int width) {}
}
