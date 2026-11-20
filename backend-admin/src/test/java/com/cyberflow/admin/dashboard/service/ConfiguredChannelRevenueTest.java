package com.cyberflow.admin.dashboard.service;

import com.cyberflow.admin.common.DataScope;
import com.cyberflow.admin.common.DataScopeService;
import com.cyberflow.admin.crawler.config.service.CrawlerConfigService;
import com.cyberflow.admin.dashboard.mapper.RevenueMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ConfiguredChannelRevenueTest {
    @Test
    @SuppressWarnings("unchecked")
    void memberSeesCalculatedSpecialAmountWithoutConcreteChannelNames() {
        for (boolean admin : List.of(false,true)) {
            var mapper=mock(RevenueMapper.class);
            var config=mock(CrawlerConfigService.class);
            var scope=mock(DataScopeService.class);
            when(scope.current()).thenReturn(admin?DataScope.all():new DataScope(false,false,"A-member",List.of(),java.util.Set.of()));
            when(config.getRevenueConfig()).thenReturn(Map.of("departedEmployees",List.of(),"specialChannels",List.of("private-channel")));
            when(mapper.specialChannelStats(any(),any(),any(),any(),any())).thenReturn(List.of(
                    Map.of("admin_name","A-member","user_group","A","special_orders",1)));
            var report=new RevenueSummaryService(mapper,config,scope,new ObjectMapper()).summarize("A","2026-11-01","2026-11-03");
            var parameters=(Map<String,Object>)report.get("parameters");
            assertEquals(admin,parameters.containsKey("special_channels"));
            var person=((List<Map<String,Object>>)report.get("personal_performance")).get(0);
            assertEquals(new BigDecimal("30.00"),person.get("special_channel_amount"));
        }
    }
    @Test
    @SuppressWarnings("unchecked")
    void excelModeShowsSyncedCountsWithoutUsingThemForSettlement() {
        var mapper = mock(RevenueMapper.class);
        var config = mock(CrawlerConfigService.class);
        var scope = mock(DataScopeService.class);
        when(scope.current()).thenReturn(DataScope.all());
        when(config.getRevenueConfig()).thenReturn(Map.of("specialChannels", List.of("mutiwp"),
                "specialChannelOrderAmount", 30, "rateFactor", 0.5, "exchangeRate", 6.75, "departedEmployees", List.of()));
        when(mapper.adminOrderStats(any(), any(), any(), any(), any())).thenReturn(List.of(
                Map.of("admin_name", "A-member", "user_group", "A", "original_amount", 340,
                        "batch_site_amount", 200, "successful_orders", 2, "total_orders", 3)));
        when(mapper.groupOrderStats(any(), any(), any())).thenReturn(List.of(Map.of("user_group", "A", "original_amount", 340)));
        var special = Map.<String,Object>of("admin_name", "A-member", "user_group", "A", "special_orders", 2,
                "paid_orders", 1, "paid_amount", 300, "batch_paid_amount", 200, "product_host", "shop.example");
        when(mapper.adminChannelOrderStats(any(), any(), any(), any(), any(), any())).thenReturn(List.of(special));
        when(mapper.groupChannelOrderStats(any(), any(), any(), any(), any(), any())).thenReturn(List.of(special));
        when(mapper.domainChannelOrderStats(any(), any(), any(), any(), any(), any())).thenReturn(List.of(special));
        when(mapper.syncedSpecialOrderCounts(any(), any(), any(), any(), any(), any())).thenReturn(List.of(special));
        when(mapper.revenueOrdersByDomain(any(), any(), any(), any())).thenReturn(List.of(
                Map.of("product_host", "shop.example", "successful_amount", 340, "successful_orders", 2, "total_orders", 3)));
        when(mapper.revenueSites(any(), any(), any(), any())).thenReturn(List.of(
                Map.of("site_domain", "shop.example", "admin_name", "A-member", "user_group", "A", "site_month", "2026-11")));
        var report = new RevenueSummaryService(mapper, config, scope, new ObjectMapper())
                .summarize("A", "2026-11-01", "2026-11-03", "2026-11");
        var person = ((List<Map<String,Object>>) report.get("personal_performance")).get(0);
        assertEquals(new BigDecimal("340.00"), person.get("successful_amount"));
        assertEquals(new BigDecimal("1147.50"), person.get("recovered_successful_amount_rmb"));
        assertEquals(2L, person.get("synced_special_channel_orders"));
        assertEquals(0L, person.get("special_channel_orders"));
        assertEquals(new BigDecimal("0.00"), person.get("special_channel_amount"));
        assertEquals(new BigDecimal("340.00"), person.get("original_amount"));
        assertEquals(new BigDecimal("200.00"), person.get("batch_site_amount"));
        assertEquals(2L, person.get("successful_orders"));
        var leader = ((List<Map<String,Object>>) report.get("leader_summary")).get(0);
        assertEquals(new BigDecimal("340.00"), leader.get("original_amount"));
        assertEquals(new BigDecimal("1147.50"), leader.get("recovered_successful_amount_rmb"));
        assertEquals(2L, leader.get("synced_special_channel_orders"));
        assertEquals(0L, leader.get("special_channel_orders"));
        var monthly = ((List<Map<String,Object>>) report.get("monthly_conversion")).get(0);
        assertEquals(new BigDecimal("340.00"), monthly.get("successful_amount"));
        assertEquals(new BigDecimal("1147.50"), monthly.get("recovered_successful_amount_rmb"));
        assertEquals(2L, monthly.get("successful_orders"));
        verify(mapper, never()).adminChannelOrderStats(any(), any(), any(), any(), any(), any());
        verify(mapper, never()).groupChannelOrderStats(any(), any(), any(), any(), any(), any());
        verify(mapper, never()).domainChannelOrderStats(any(), any(), any(), any(), any(), any());
    }
    @Test
    @SuppressWarnings("unchecked")
    void automaticModePricesChannelsAndIgnoresUploadedRows() {
        var mapper = mock(RevenueMapper.class);
        var config = mock(CrawlerConfigService.class);
        var scope = mock(DataScopeService.class);
        when(scope.current()).thenReturn(DataScope.all());
        when(config.getRevenueConfig()).thenReturn(Map.of("specialChannelSource", "AUTO", "specialChannels", List.of("mutiwp"),
                "specialChannelOrderAmount", 30, "rateFactor", 0.5, "exchangeRate", 6.75,
                "specialChannelSettlementMode", RevenueSettlementPolicy.AFTER, "departedEmployees", List.of()));
        when(mapper.adminOrderStats(any(), any(), any(), any(), any())).thenReturn(List.of(
                Map.of("admin_name", "A-member", "user_group", "A", "original_amount", 340,
                        "batch_site_amount", 200, "successful_orders", 2, "total_orders", 3)));
        when(mapper.groupOrderStats(any(), any(), any())).thenReturn(List.of(Map.of("user_group", "A", "original_amount", 340)));
        var special = Map.<String,Object>of("admin_name", "A-member", "user_group", "A", "special_orders", 2,
                "paid_orders", 1, "paid_amount", 300, "batch_paid_amount", 200, "product_host", "shop.example");
        when(mapper.adminChannelOrderStats(any(), any(), any(), any(), any(), any())).thenReturn(List.of(special));
        when(mapper.groupChannelOrderStats(any(), any(), any(), any(), any(), any())).thenReturn(List.of(special));
        when(mapper.domainChannelOrderStats(any(), any(), any(), any(), any(), any())).thenReturn(List.of(special));
        when(mapper.revenueOrdersByDomain(any(), any(), any(), any())).thenReturn(List.of(
                Map.of("product_host", "shop.example", "successful_amount", 340, "successful_orders", 2, "total_orders", 3)));
        when(mapper.revenueSites(any(), any(), any(), any())).thenReturn(List.of(
                Map.of("site_domain", "shop.example", "admin_name", "A-member", "user_group", "A", "site_month", "2026-11")));
        when(mapper.specialChannelStats(any(), any(), any(), any(), any())).thenReturn(List.of(Map.of("admin_name", "A-member", "user_group", "A", "special_orders", 99)));
        var report = new RevenueSummaryService(mapper, config, scope, new ObjectMapper())
                .summarize("A", "2026-11-01", "2026-11-03", "2026-11");
        var person = ((List<Map<String,Object>>) report.get("personal_performance")).get(0);
        assertEquals(new BigDecimal("100.00"), person.get("successful_amount"));
        assertEquals(new BigDecimal("540.00"), person.get("recovered_successful_amount_rmb"));
        assertEquals(new BigDecimal("135.00"), person.get("regular_commission_base_rmb"));
        assertEquals(new BigDecimal("405.00"), person.get("special_channel_commission_base_rmb"));
        assertEquals(new BigDecimal("60.00"), person.get("special_channel_amount"));
        assertEquals(new BigDecimal("40.00"), person.get("original_amount"));
        assertEquals(new BigDecimal("0.00"), person.get("batch_site_amount"));
        assertEquals(new BigDecimal("3"), person.get("successful_orders"));
        var leader = ((List<Map<String,Object>>) report.get("leader_summary")).get(0);
        assertEquals(new BigDecimal("100.00"), leader.get("original_amount"));
        assertEquals(new BigDecimal("540.00"), leader.get("recovered_successful_amount_rmb"));
        assertEquals(2L, leader.get("special_channel_orders"));
        var monthly = ((List<Map<String,Object>>) report.get("monthly_conversion")).get(0);
        assertEquals(new BigDecimal("100.00"), monthly.get("successful_amount"));
        assertEquals(new BigDecimal("540.00"), monthly.get("recovered_successful_amount_rmb"));
        assertEquals(3L, monthly.get("successful_orders"));
        verify(mapper, never()).specialChannelStats(any(), any(), any(), any(), any());
    }
}
