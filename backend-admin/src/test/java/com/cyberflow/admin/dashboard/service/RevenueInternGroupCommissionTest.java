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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * An intern's paid amount is now counted in BOTH the mentor's personal
 * commission and the group commission base (the leader no longer deducts
 * interns from the group base).
 */
class RevenueInternGroupCommissionTest {
    @Test
    @SuppressWarnings("unchecked")
    void internAmountStaysInGroupCommissionBaseWhilePersonalSyncIsUnchanged() {
        var mapper = mock(RevenueMapper.class);
        var config = mock(CrawlerConfigService.class);
        var scopes = mock(DataScopeService.class);
        when(scopes.current()).thenReturn(DataScope.all());
        when(config.getRevenueConfig()).thenReturn(Map.of(
                "departedEmployees", List.of(),
                "exchangeRate", 1,
                "rateFactor", 1,
                "specialChannelOrderAmount", 30,
                "teacherMap", Map.of("A-导师", "-teacher"),
                "leaderConfig", Map.of("A", "A-组长")));
        when(mapper.adminOrderStats(any(), any(), any(), any(), any())).thenReturn(List.of(
                Map.of("admin_name", "A-组长", "user_group", "A", "original_amount", 100),
                Map.of("admin_name", "A-成员", "user_group", "A", "original_amount", 50),
                Map.of("admin_name", "A-导师", "user_group", "A", "original_amount", 200)));
        // Intern has no direct order row; only a special-channel upload of $30.
        when(mapper.specialChannelStats(any(), any(), any(), any(), any())).thenReturn(List.of(
                Map.of("admin_name", "A-实习-teacher", "user_group", "A", "special_orders", 1)));
        when(mapper.groupOrderStats(any(), any(), any())).thenReturn(List.of(
                Map.of("user_group", "A", "original_amount", 350)));

        var result = new RevenueSummaryService(mapper, config, scopes, new ObjectMapper())
                .summarize("A", "2026-10-01", "2026-10-31");

        // Personal side: mentor still receives the intern's $30 via syncedAmount.
        var mentor = ((List<Map<String, Object>>) result.get("personal_performance")).stream()
                .filter(row -> "A-导师".equals(row.get("real_name"))).findFirst().orElseThrow();
        assertEquals(new BigDecimal("30.00"), mentor.get("synced_amount"));
        assertEquals(new BigDecimal("230.00"), mentor.get("successful_amount"));

        // Group side: intern's $30 remains in the group commission base.
        // Group total = 100 + 50 + 200 + 30 = 380; leader own = 100.
        // The current algorithm prices special-channel revenue separately: the
        // $30 special amount sits in the special base, so the ordinary base is
        // 380 - 30(special) - 100(leader) = 250 and the special base is 30.
        // Total leader commission is unchanged: (250 + 30) * 2% = 5.60.
        var leader = ((List<Map<String, Object>>) result.get("leader_summary")).get(0);
        assertEquals(new BigDecimal("380.00"), leader.get("original_amount"));
        assertEquals(new BigDecimal("100.00"), leader.get("leader_personal_amount"));
        assertEquals(new BigDecimal("250.00"), leader.get("commission_base_amount"));
        assertEquals(new BigDecimal("30.00"), leader.get("recovered_special_commission_base_amount"));
        assertEquals(new BigDecimal("5.60"), leader.get("leader_commission_rmb"));
        // This leader is not a mentor, so no intern amount is synchronized to them.
        assertEquals(new BigDecimal("0.00"), leader.get("synced_amount"));
        assertEquals(new BigDecimal("0.00"), leader.get("special_channel_synced_amount"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void leaderWhoIsAlsoMentorExposesInternSyncAmountsInSummary() {
        var mapper = mock(RevenueMapper.class);
        var config = mock(CrawlerConfigService.class);
        var scopes = mock(DataScopeService.class);
        when(scopes.current()).thenReturn(DataScope.all());
        when(config.getRevenueConfig()).thenReturn(Map.of(
                "departedEmployees", List.of(),
                "exchangeRate", 1,
                "rateFactor", 1,
                "specialChannelOrderAmount", 30,
                "teacherMap", Map.of("A-导师", "-teacher"),
                "leaderConfig", Map.of("A", "A-导师")));
        when(mapper.adminOrderStats(any(), any(), any(), any(), any())).thenReturn(List.of(
                Map.of("admin_name", "A-导师", "user_group", "A", "original_amount", 200)));
        // Intern has no direct order row; one special-channel upload of $30.
        when(mapper.specialChannelStats(any(), any(), any(), any(), any())).thenReturn(List.of(
                Map.of("admin_name", "A-实习-teacher", "user_group", "A", "special_orders", 1)));
        when(mapper.groupOrderStats(any(), any(), any())).thenReturn(List.of(
                Map.of("user_group", "A", "original_amount", 200)));

        var result = new RevenueSummaryService(mapper, config, scopes, new ObjectMapper())
                .summarize("A", "2026-10-01", "2026-10-31");
        var leader = ((List<Map<String, Object>>) result.get("leader_summary")).get(0);
        assertEquals(new BigDecimal("30.00"), leader.get("synced_amount"));
        assertEquals(new BigDecimal("30.00"), leader.get("special_channel_synced_amount"));
    }
}
