package com.cyberflow.admin.dashboard.service;

import com.cyberflow.admin.dashboard.mapper.RevenueMapper;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RevenueSiteConversionQueryTest {
    @Test
    @SuppressWarnings("unchecked")
    void personalAndLeaderHundredSiteRatesUseSeparateBuildTypesAndServerRatesUseTheirSiteCount() {
        var mapper = mock(RevenueMapper.class);
        var config = mock(com.cyberflow.admin.crawler.config.service.CrawlerConfigService.class);
        var scopes = mock(com.cyberflow.admin.common.DataScopeService.class);
        when(scopes.current()).thenReturn(com.cyberflow.admin.common.DataScope.all());
        when(config.getRevenueConfig()).thenReturn(Map.of("departedEmployees", List.of()));
        var orderCounts = Map.<String, Object>of("admin_name", "alice", "user_group", "A", "valid_orders", 22,
                "regular_valid_orders", 16, "batch_valid_orders", 6);
        when(mapper.adminOrderStats(any(), any(), any(), any(), any())).thenReturn(List.of(orderCounts));
        when(mapper.groupOrderStats(any(), any(), any())).thenReturn(List.of(orderCounts));
        when(mapper.adminSiteStats(any(), any(), any(), any(), any())).thenReturn(List.of(
                Map.of("admin_name", "alice", "user_group", "A", "site_count", 100, "batch_site_count", 20)));
        when(mapper.serverOrderStats(any(), any(), any(), any(), any())).thenReturn(List.of(
                Map.of("server_name", "fixture", "total_site", 20, "total_order_count", 10,
                        "last_two_month_order_count", 3, "last_month_order_count", 2, "current_month_order_count", 4)));
        var service = new RevenueSummaryService(mapper, config, scopes, new com.fasterxml.jackson.databind.ObjectMapper());
        var report = service.summarize("A", "2026-11-01", "2026-11-10");
        for (String key : List.of("personal_performance", "leader_summary")) {
            var row = ((List<Map<String, Object>>) report.get(key)).get(0);
            assertEquals(new java.math.BigDecimal("2.00"), row.get("hundred_site_conversion_rate"));
            assertEquals(new java.math.BigDecimal("3.00"), row.get("batch_hundred_site_conversion_rate"));
            assertEquals(new java.math.BigDecimal("22.00"), row.get("order_conversion_rate"));
        }
        var server = ((List<Map<String, Object>>) report.get("server_order_summary")).get(0);
        assertEquals(new java.math.BigDecimal("50.00"), server.get("total_order_rate"));
        assertEquals(new java.math.BigDecimal("15.00"), server.get("last_two_month_rate"));
        assertEquals(new java.math.BigDecimal("10.00"), server.get("last_month_rate"));
        assertEquals(new java.math.BigDecimal("20.00"), server.get("current_month_rate"));
        when(scopes.current()).thenReturn(new com.cyberflow.admin.common.DataScope(false, false, "alice", List.of(), java.util.Set.of()));
        assertFalse(service.summarize("A", "2026-11-01", "2026-11-10").containsKey("server_order_summary"));
    }

    @Test
    void personalSiteStatsUseCurrentSiteListAndDateFilteredValidOrderSites() {
        Configuration configuration = new Configuration();
        configuration.addMapper(RevenueMapper.class);
        Map<String, Object> parameters = new HashMap<>();
        parameters.put("userGroup", null);
        parameters.put("ownerName", null);
        parameters.put("teacherSuffixes", List.of());
        parameters.put("startDate", "2026-09-01");
        parameters.put("endDate", "2026-09-23");

        String sql = configuration.getMappedStatement(
                RevenueMapper.class.getName() + ".adminSiteStats"
        ).getBoundSql(parameters).getSql();

        assertTrue(sql.contains("COUNT(*) AS site_count"));
        assertTrue(sql.contains("COUNT(valid_sites.product_host) AS valid_ordered_site_count"));
        assertTrue(sql.contains("FROM site_info s LEFT JOIN"));
        assertFalse(sql.contains("retired_site_info"));
        assertFalse(sql.contains("special_channel_orders"));
        assertTrue(sql.contains("WHERE " + com.cyberflow.admin.dashboard.mapper.OrderStatusSql.VALID_SQL));
        assertTrue(sql.contains("create_time >= CONCAT(?, ' 00:00:00')"));
        assertTrue(sql.contains("create_time < DATE_ADD(?, INTERVAL 1 DAY)"));
        assertFalse(sql.contains("site_created_before"));
        assertFalse(sql.contains("siteCreatedBefore"));

        parameters.put("siteCreatedMonth", "2026-09");
        String cohortSql = configuration.getMappedStatement(
                RevenueMapper.class.getName() + ".revenueSites"
        ).getBoundSql(parameters).getSql();
        assertTrue(cohortSql.contains("FROM retired_site_info r"));
        assertTrue(cohortSql.contains("DATE_FORMAT(s.domain_applied_at, '%Y-%m') AS site_month"));
        assertTrue(cohortSql.contains("AND s.domain_applied_at IS NOT NULL"));
        assertFalse(cohortSql.contains("OR s.domain_applied_at IS NULL"));
        assertFalse(cohortSql.contains("COALESCE(s.domain_applied_at, s.created_at)"));
    }
}
