package com.cyberflow.admin.dashboard.service;

import com.cyberflow.admin.dashboard.mapper.SpecialChannelOrderMapper;
import com.cyberflow.admin.dashboard.mapper.SpecialChannelOrderMapper.ImportedOrder;
import com.cyberflow.admin.crawler.config.service.CrawlerConfigService;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockMultipartFile;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class SpecialChannelImportServiceTest {
    @Test
    void automaticModeStoresUploadsWithoutReportingSettlementAmount() throws Exception {
        var mapper = mock(SpecialChannelOrderMapper.class);
        var config = mock(CrawlerConfigService.class);
        when(config.getRevenueConfig()).thenReturn(Map.of("specialChannelSource", "AUTO"));
        when(mapper.countImported(anyString())).thenReturn(1);
        var result = new SpecialChannelImportService(mapper, config).importFile(workbook(List.of(
                List.of("stored", "A-成员", "2026-11-03", "A", ""))));
        assertEquals(1, result.get("imported_orders"));
        assertEquals(false, result.get("included_in_settlement"));
        assertEquals(new BigDecimal("0.00"), result.get("successful_amount"));
        verify(mapper).insertOrders(anyList(), anyString());
    }
    @Test
    void uploadedOrdersStillCountWhenPlatformNumbersAreAlreadySynced() throws Exception {
        var mapper = mock(SpecialChannelOrderMapper.class);
        when(mapper.countImported(anyString())).thenReturn(2);
        when(mapper.countAlreadySynced(anyString(),anyList())).thenReturn(1);
        var result = service(mapper).importFile(workbook(List.of(
                List.of("synced", "A-成员", "2026-11-03", "A", ""),
                List.of("manual", "A-成员", "2026-11-03", "A", ""))));
        assertEquals(0,result.get("already_synced_orders"));
        assertEquals(new BigDecimal("2"),result.get("successful_orders"));
        assertEquals(new BigDecimal("60.00"),result.get("successful_amount"));
    }
    @Test
    void importFeedbackPricesOnlyNonExcludedOrdersAtTheConfiguredAmount() throws Exception {
        var mapper = mock(SpecialChannelOrderMapper.class);
        var config = mock(CrawlerConfigService.class);
        when(config.getRevenueConfig()).thenReturn(Map.of("specialChannelOrderAmount", 25, "excludedUserGroups", List.of("C")));
        when(mapper.countImported(anyString())).thenReturn(3);
        when(mapper.countExcluded(anyString(), anyList())).thenReturn(1);
        var result = new SpecialChannelImportService(mapper, config).importFile(workbook(List.of(
                List.of("one", "A-成员", "2026-10-29", "A", ""),
                List.of("two", "A-成员", "2026-10-29", "A", ""),
                List.of("three", "C-成员", "2026-10-29", "C", ""))));
        assertEquals(3, result.get("imported_orders"));
        assertEquals(1, result.get("excluded_orders"));
        assertEquals(0, result.get("duplicate_orders"));
        assertEquals(new BigDecimal("50.00"), result.get("successful_amount"));
    }

    private SpecialChannelImportService service(SpecialChannelOrderMapper mapper) {
        return new SpecialChannelImportService(mapper, mock(CrawlerConfigService.class));
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void ignoresUploadedSitesAndDomainDifferencesDoNotCreateExtraOrders() throws Exception {
        var mapper = mock(SpecialChannelOrderMapper.class);
        when(mapper.countImported(anyString())).thenReturn(1);
        var result = service(mapper).importFile(workbook(List.of(
                List.of("same-order", "A-成员", "2026-10-29", "A", "already-listed.example"),
                List.of("same-order", "A-成员", "2026-10-29", "A", "x".repeat(300)))));
        assertEquals(1, result.get("imported_orders"));
        assertEquals(1, result.get("duplicate_orders"));
        ArgumentCaptor<List<ImportedOrder>> capture = ArgumentCaptor.forClass((Class) List.class);
        verify(mapper).insertOrders(capture.capture(), anyString());
        assertEquals(List.of(new ImportedOrder("same-order", "A-成员", "A",
                LocalDateTime.of(2026, 10, 29, 0, 0))), capture.getValue());
    }
    private MockMultipartFile workbook(List<List<String>> rows) throws Exception {
        try (var book = new XSSFWorkbook(); var out = new ByteArrayOutputStream()) {
            var sheet = book.createSheet("订单");
            var header = sheet.createRow(0);
            var columns = List.of("平台订单号", "建站人", "提交时间", "组", "域名");
            for (int i = 0; i < columns.size(); i++) header.createCell(i).setCellValue(columns.get(i));
            int index = 1;
            for (var values : rows) {
                var row = sheet.createRow(index++);
                for (int i = 0; i < values.size(); i++) row.createCell(i).setCellValue(values.get(i));
            }
            // Formatting-only trailing rows in the supplied workbook must not become orders.
            sheet.createRow(100).createCell(0).setBlank();
            book.write(out);
            return new MockMultipartFile("file", "特殊通道.xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", out.toByteArray());
        }
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void deduplicatesBothExistingAndWorkbookOrdersAndReportsUnassigned() throws Exception {
        var mapper = mock(SpecialChannelOrderMapper.class);
        when(mapper.countImported(anyString())).thenReturn(1);
        var first = List.of("202610290000000001", "A-成员", "2026-10-29 12:30:00", "A", "example.com");
        var result = service(mapper).importFile(workbook(List.of(first, first,
                List.of("202610290000000002", "A-成员", "2026-10-29", "A", "example.com"),
                List.of("202610290000000003", "", "2026-10-29", "无", ""))));
        assertEquals(4, result.get("total_orders"));
        assertEquals(1, result.get("imported_orders"));
        assertEquals(2, result.get("duplicate_orders"));
        assertEquals(1, result.get("unassigned_orders"));
        assertEquals(BigDecimal.ONE, result.get("successful_orders"));
        assertEquals(new BigDecimal("30.00"), result.get("successful_amount"));
        ArgumentCaptor<List<ImportedOrder>> capture = ArgumentCaptor.forClass((Class) List.class);
        verify(mapper).insertOrders(capture.capture(), anyString());
        assertEquals("202610290000000001", capture.getValue().get(0).orderKey());
        assertEquals(LocalDateTime.of(2026, 10, 29, 12, 30), capture.getValue().get(0).submittedAt());
    }

    @Test
    void invalidDateRejectsWholeFileBeforeAnyWrites() throws Exception {
        var mapper = mock(SpecialChannelOrderMapper.class);
        var file = workbook(List.of(
                List.of("one", "A-成员", "2026-10-29", "A", ""),
                List.of("two", "A-成员", "2026-02-30", "A", "")));
        assertThrows(IllegalArgumentException.class, () -> service(mapper).importFile(file));
        verifyNoInteractions(mapper);
    }

    @Test
    void repeatUploadAddsNoAmountAndConflictingDuplicatesAreRejected() throws Exception {
        var mapper = mock(SpecialChannelOrderMapper.class);
        var service = service(mapper);
        var result = service.importFile(workbook(List.of(List.of("one", "A-成员", "2026-10-29", "A", ""))));
        assertEquals(0, result.get("imported_orders"));
        assertEquals(new BigDecimal("0.00"), result.get("successful_amount"));
        verify(mapper).insertOrders(anyList(), anyString());
        var conflict = workbook(List.of(List.of("one", "A-成员", "2026-10-29", "A", ""),
                List.of("one", "B-成员", "2026-10-29", "B", "")));
        assertThrows(IllegalArgumentException.class, () -> service.importFile(conflict));
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "CYBERFLOW_SPECIAL_CHANNEL_SAMPLE", matches = ".+")
    void suppliedWorkbookUsesNumericExcelDatesAndSkipsOnlyUnassignedOrders() throws Exception {
        var mapper = mock(SpecialChannelOrderMapper.class);
        when(mapper.countImported(anyString())).thenReturn(1161);
        var file = new MockMultipartFile("file", "特殊通道.xlsx", "application/octet-stream",
                Files.readAllBytes(Path.of(System.getenv("CYBERFLOW_SPECIAL_CHANNEL_SAMPLE"))));
        var result = service(mapper).importFile(file);
        assertEquals(1164, result.get("total_orders"));
        assertEquals(1161, result.get("imported_orders"));
        assertEquals(3, result.get("unassigned_orders"));
        assertEquals(new BigDecimal("1161"), result.get("successful_orders"));
        assertEquals(new BigDecimal("34830.00"), result.get("successful_amount"));
        verify(mapper, times(3)).insertOrders(anyList(), anyString());
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void configuredAliasesUseTheSameCanonicalOwnerAndGroupAsCrawledOrders() throws Exception {
        var mapper = mock(SpecialChannelOrderMapper.class);
        var config = mock(CrawlerConfigService.class);
        when(config.getUserMergeMap()).thenReturn(Map.of("A-成员", List.of("C-成员")));
        when(mapper.countImported(anyString())).thenReturn(1);
        new SpecialChannelImportService(mapper, config).importFile(workbook(List.of(
                List.of("one", "C-成员", "2026-10-29", "C", ""))));
        ArgumentCaptor<List<ImportedOrder>> capture = ArgumentCaptor.forClass((Class) List.class);
        verify(mapper).insertOrders(capture.capture(), anyString());
        assertEquals("A-成员", capture.getValue().get(0).adminName());
        assertEquals("A", capture.getValue().get(0).userGroup());
    }
}
