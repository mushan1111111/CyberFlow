package com.cyberflow.admin.dashboard.service;

import com.cyberflow.admin.dashboard.mapper.SpecialChannelOrderMapper;
import com.cyberflow.admin.dashboard.mapper.SpecialChannelOrderMapper.ImportedOrder;
import com.cyberflow.admin.crawler.config.service.CrawlerConfigService;
import lombok.RequiredArgsConstructor;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.*;

@Service
@RequiredArgsConstructor
public class SpecialChannelImportService {
    private final SpecialChannelOrderMapper mapper;
    private final CrawlerConfigService configService;
    private static final long MAX_BYTES = 10 * 1024 * 1024;
    private static final int MAX_ORDERS = 50000;
    private static final int BATCH_SIZE = 500;
    public static final BigDecimal SUCCESS_RATE = RevenueSettlementPolicy.SUCCESS_RATE;

    public Map<String, Object> getSummary() {
        return Map.of("total_orders", mapper.countAll());
    }

    /** Remove every manually uploaded special-channel row, including excluded groups and past periods. */
    @Transactional
    public Map<String, Object> clearAll() {
        return Map.of("deleted_orders", mapper.deleteAll());
    }

    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> importFile(MultipartFile file) {
        if (file == null || file.isEmpty()) throw new IllegalArgumentException("请选择特殊通道 Excel 文件");
        if (file.getSize() > MAX_BYTES) throw new IllegalArgumentException("文件不能超过 10MB");
        if (!Objects.toString(file.getOriginalFilename(), "").toLowerCase(Locale.ROOT).endsWith(".xlsx")) {
            throw new IllegalArgumentException("仅支持 .xlsx 文件");
        }
        // Validate the whole workbook before writing anything. Formatting-only rows are ignored.
        Map<String, ImportedOrder> orders = new LinkedHashMap<>();
        int total = 0;
        int unassigned = 0;
        List<String> warnings = new ArrayList<>();
        RevenueSettlementPolicy policy = RevenueSettlementPolicy.from(configService.getRevenueConfig());
        Map<String, String> canonicalOwners = new HashMap<>();
        configService.getUserMergeMap().forEach((primary, aliases) ->
                aliases.forEach(alias -> canonicalOwners.put(alias, primary)));
        try (var input = file.getInputStream(); var workbook = new XSSFWorkbook(input)) {
            var formatter = new DataFormatter(Locale.ROOT);
            if (workbook.getNumberOfSheets() == 0) throw new IllegalArgumentException("Excel 没有工作表");
            for (Sheet sheet : workbook) {
                Row header = sheet.getRow(sheet.getFirstRowNum());
                if (header == null) continue;
                Map<String, Integer> columns = new HashMap<>();
                for (Cell cell : header) columns.put(formatter.formatCellValue(cell).trim(), cell.getColumnIndex());
                for (String required : List.of("平台订单号", "建站人", "提交时间")) {
                    if (!columns.containsKey(required)) throw new IllegalArgumentException(sheet.getSheetName() + " 缺少列：" + required);
                }
                for (Row row : sheet) {
                    if (row.getRowNum() <= header.getRowNum()) continue;
                    Cell idCell = row.getCell(columns.get("平台订单号"));
                    if (idCell != null && idCell.getCellType() == CellType.NUMERIC
                            && Math.abs(idCell.getNumericCellValue()) >= 1e15) {
                        throw new IllegalArgumentException(sheet.getSheetName() + " 第 " + (row.getRowNum() + 1)
                                + " 行：长平台订单号必须使用文本格式，以免 Excel 丢失精度");
                    }
                    String id = text(row, columns.get("平台订单号"), formatter);
                    String owner = text(row, columns.get("建站人"), formatter);
                    String submitted = text(row, columns.get("提交时间"), formatter);
                    if (id.isBlank() && owner.isBlank() && submitted.isBlank()) continue;
                    String location = sheet.getSheetName() + " 第 " + (row.getRowNum() + 1) + " 行";
                    if (++total > MAX_ORDERS) throw new IllegalArgumentException("单次最多导入 50000 笔订单");
                    if (id.isBlank()) throw new IllegalArgumentException(location + "：平台订单号不能为空");
                    if (id.length() > 128) throw new IllegalArgumentException(location + "：平台订单号过长");
                    if (owner.isBlank()) {
                        unassigned++;
                        if (warnings.size() < 20) warnings.add(location + "：缺少建站人，已跳过");
                        continue;
                    }
                    String originalOwner = owner;
                    owner = canonicalOwners.getOrDefault(owner, owner);
                    String group = text(row, columns.get("组"), formatter);
                    if (!owner.equals(originalOwner) || group.isBlank() || "无".equals(group)) {
                        int separator = owner.indexOf('-');
                        if (separator > 0) group = owner.substring(0, separator);
                    }
                    // Sites already belong to the site list; uploaded domain columns are ignored.
                    if (owner.length() > 100 || group.length() > 32 || group.isBlank()
                            || "无".equals(group)) {
                        throw new IllegalArgumentException(location + "：建站人或组别无效");
                    }
                    LocalDateTime date = date(row.getCell(columns.get("提交时间")), workbook.isDate1904(), location);
                    ImportedOrder order = new ImportedOrder(id, owner, group, date);
                    ImportedOrder previous = orders.putIfAbsent(id, order);
                    if (previous != null) {
                        if (!previous.equals(order)) throw new IllegalArgumentException(location + "：相同平台订单号的归属或日期不一致");
                    }
                }
            }
        } catch (IOException | org.apache.poi.UnsupportedFileFormatException | org.apache.poi.ooxml.POIXMLException e) {
            throw new IllegalArgumentException("无法读取 Excel，请上传有效的 .xlsx 文件", e);
        }
        if (total == 0) throw new IllegalArgumentException("Excel 中没有订单数据");
        List<ImportedOrder> unique = new ArrayList<>(orders.values());
        String token = UUID.randomUUID().toString();
        for (int start = 0; start < unique.size(); start += BATCH_SIZE) {
            List<ImportedOrder> batch = unique.subList(start, Math.min(start + BATCH_SIZE, unique.size()));
            mapper.insertOrders(batch, token);
        }
        // Count this batch's actual inserts, including when another upload races on the same IDs.
        int imported = unique.isEmpty() ? 0 : mapper.countImported(token);
        int excluded = unique.isEmpty() || policy.excludedGroups().isEmpty() ? 0
                : mapper.countExcluded(token, policy.excludedGroups());
        // Synced orders do not supply special pricing while Excel is authoritative.
        int alreadySynced = 0;
        int settlementOrders = policy.automaticChannelPricingEnabled() ? 0 : imported - excluded;
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("total_orders", total);
        result.put("imported_orders", imported);
        result.put("duplicate_orders", total - unassigned - imported);
        result.put("unassigned_orders", unassigned);
        result.put("excluded_orders", excluded);
        result.put("already_synced_orders", alreadySynced);
        result.put("successful_orders", BigDecimal.valueOf(settlementOrders).multiply(SUCCESS_RATE));
        result.put("successful_amount", policy.specialAmount(settlementOrders));
        result.put("special_channel_order_amount", policy.orderAmount());
        result.put("special_channel_settlement_mode", policy.mode());
        result.put("special_channel_source", policy.source());
        result.put("included_in_settlement", !policy.automaticChannelPricingEnabled());
        result.put("warnings", warnings);
        return result;
    }

    private static String text(Row row, Integer index, DataFormatter formatter) {
        if (index == null) return "";
        Cell cell = row.getCell(index);
        if (cell == null) return "";
        if (cell.getCellType() == CellType.FORMULA) throw new IllegalArgumentException("导入列不能包含公式，请先粘贴为值");
        // Avoid scientific notation for numeric order numbers. Text IDs remain exact.
        if (cell.getCellType() == CellType.NUMERIC && !DateUtil.isCellDateFormatted(cell)) {
            return BigDecimal.valueOf(cell.getNumericCellValue()).stripTrailingZeros().toPlainString();
        }
        return formatter.formatCellValue(cell).trim();
    }

    private static LocalDateTime date(Cell cell, boolean date1904, String location) {
        if (cell != null && cell.getCellType() == CellType.NUMERIC
                && Double.isFinite(cell.getNumericCellValue())
                && cell.getNumericCellValue() >= 1 && cell.getNumericCellValue() < 2958466) {
            return DateUtil.getLocalDateTime(cell.getNumericCellValue(), date1904).withNano(0);
        }
        if (cell != null && cell.getCellType() == CellType.STRING) {
            String raw = cell.getStringCellValue().trim().replace('/', '-').replace('T', ' ');
            for (String pattern : List.of("uuuu-M-d H:mm:ss", "uuuu-M-d H:mm", "uuuu-M-d")) {
                try {
                    var parser = DateTimeFormatter.ofPattern(pattern).withResolverStyle(java.time.format.ResolverStyle.STRICT);
                    if (pattern.equals("uuuu-M-d")) return java.time.LocalDate.parse(raw, parser).atStartOfDay();
                    return LocalDateTime.parse(raw, parser);
                } catch (DateTimeParseException ignored) { }
            }
        }
        throw new IllegalArgumentException(location + "：提交时间无效");
    }
}
