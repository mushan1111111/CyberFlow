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
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SpecialChannelRevenueTest {
    @Test
    @SuppressWarnings("unchecked")
    void uploadingSpecialOrdersDoesNotMoveExistingSitesBetweenGroups() {
        var mapper = mock(RevenueMapper.class);
        var config = mock(CrawlerConfigService.class);
        var scopes = mock(DataScopeService.class);
        when(scopes.current()).thenReturn(DataScope.all());
        when(config.getRevenueConfig()).thenReturn(Map.of("departedEmployees", List.of()));
        when(mapper.groupOrderStats(any(), any(), any())).thenReturn(List.of(
                Map.of("user_group", "A"), Map.of("user_group", "B")));
        when(mapper.adminSiteStats(any(), any(), any(), any(), any())).thenReturn(List.of(
                Map.of("admin_name", "成员", "user_group", "A", "site_count", 12,
                        "batch_site_count", 3, "valid_ordered_site_count", 2)));
        var service = new RevenueSummaryService(mapper, config, scopes, new ObjectMapper());
        var before = service.summarize(null, "2026-10-01", "2026-10-31");
        when(mapper.specialChannelStats(any(), any(), any(), any(), any())).thenReturn(List.of(
                Map.of("admin_name", "成员", "user_group", "B", "special_orders", 4)));
        var after = service.summarize(null, "2026-10-01", "2026-10-31");
        var beforeLeader = ((List<Map<String, Object>>) before.get("leader_summary")).stream()
                .filter(row -> "A".equals(row.get("user_group"))).findFirst().orElseThrow();
        var leaders = (List<Map<String, Object>>) after.get("leader_summary");
        var groupA = leaders.stream().filter(row -> "A".equals(row.get("user_group"))).findFirst().orElseThrow();
        var groupB = leaders.stream().filter(row -> "B".equals(row.get("user_group"))).findFirst().orElseThrow();
        assertEquals(beforeLeader.get("site_count"), groupA.get("site_count"));
        assertEquals(12L, groupA.get("site_count"));
        assertEquals(0L, groupB.get("site_count"));
        assertEquals(new BigDecimal("0.00"), groupA.get("original_amount"));
        assertEquals(new BigDecimal("120.00"), groupB.get("original_amount"));
        assertEquals(4L, groupB.get("special_channel_orders"));
        assertEquals(0L, groupA.get("special_channel_orders"));
        var person = ((List<Map<String, Object>>) after.get("personal_performance")).get(0);
        assertEquals(12L, person.get("site_count"));
        assertEquals(3L, person.get("batch_site_count"));
        assertEquals(2L, person.get("valid_ordered_site_count"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void sameOwnerInMultipleGroupsKeepsEachGroupsSitesAndOrders() {
        var mapper = mock(RevenueMapper.class);
        var config = mock(CrawlerConfigService.class);
        var scopes = mock(DataScopeService.class);
        when(scopes.current()).thenReturn(DataScope.all());
        when(config.getRevenueConfig()).thenReturn(Map.of("departedEmployees", List.of()));
        when(mapper.adminSiteStats(any(), any(), any(), any(), any())).thenReturn(List.of(
                Map.of("admin_name", "成员", "user_group", "A", "site_count", 12),
                Map.of("admin_name", "成员", "user_group", "B", "site_count", 8)));
        when(mapper.adminOrderStats(any(), any(), any(), any(), any())).thenReturn(List.of(
                Map.of("admin_name", "成员", "user_group", "A", "total_orders", 3),
                Map.of("admin_name", "成员", "user_group", "B", "total_orders", 2)));
        var service = new RevenueSummaryService(mapper, config, scopes, new ObjectMapper());
        var before = service.summarize(null, "2026-10-01", "2026-10-31");
        when(mapper.specialChannelStats(any(), any(), any(), any(), any())).thenReturn(List.of(
                Map.of("admin_name", "成员", "user_group", "B", "special_orders", 5)));
        var after = service.summarize(null, "2026-10-01", "2026-10-31");
        for (var report : List.of(before, after)) {
            var person = ((List<Map<String, Object>>) report.get("personal_performance")).get(0);
            assertEquals(20L, person.get("site_count"));
            assertEquals(5L, person.get("deduplicated_orders"));
            var leaders = (List<Map<String, Object>>) report.get("leader_summary");
            assertEquals(12L, leaders.stream().filter(row -> "A".equals(row.get("user_group")))
                    .findFirst().orElseThrow().get("site_count"));
            assertEquals(8L, leaders.stream().filter(row -> "B".equals(row.get("user_group")))
                    .findFirst().orElseThrow().get("site_count"));
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void afterRecoveryChangesPersonalAndLeaderCommissionWithoutDiscountingSpecialAmount() {
        var mapper = mock(RevenueMapper.class);
        var config = mock(CrawlerConfigService.class);
        var scopes = mock(DataScopeService.class);
        when(scopes.current()).thenReturn(DataScope.all());
        when(config.getRevenueConfig()).thenReturn(Map.of("departedEmployees", List.of(), "exchangeRate", 2,
                "rateFactor", 0.5, "specialChannelOrderAmount", 20, "specialChannelSettlementMode", "AFTER_RECOVERY",
                "leaderConfig", Map.of("A", "A-组长")));
        when(mapper.adminOrderStats(any(), any(), any(), any(), any())).thenReturn(List.of(
                Map.of("admin_name", "A-成员", "user_group", "A", "original_amount", 100, "batch_site_amount", 40)));
        when(mapper.groupOrderStats(any(), any(), any())).thenReturn(List.of(Map.of("user_group", "A", "original_amount", 100)));
        when(mapper.specialChannelStats(any(), any(), any(), any(), any())).thenReturn(List.of(
                Map.of("admin_name", "A-成员", "user_group", "A", "special_orders", 3)));
        var result = new RevenueSummaryService(mapper, config, scopes, new ObjectMapper()).summarize("A", "2026-10-01", "2026-10-31");
        var person = ((List<Map<String, Object>>) result.get("personal_performance")).get(0);
        assertEquals(new BigDecimal("60.00"), person.get("special_channel_amount"));
        assertEquals(new BigDecimal("160.00"), person.get("successful_amount"));
        assertEquals(new BigDecimal("110.00"), person.get("recovered_successful_amount"));
        assertEquals(new BigDecimal("60.00"), person.get("regular_commission_base_rmb"));
        assertEquals(new BigDecimal("1.80"), person.get("regular_commission_rmb"));
        assertEquals(new BigDecimal("0.80"), person.get("batch_site_commission_rmb"));
        assertEquals(new BigDecimal("120.00"), person.get("special_channel_commission_base_rmb"));
        assertEquals(new BigDecimal("3.60"), person.get("special_channel_commission_rmb"));
        assertEquals(new BigDecimal("6.20"), person.get("total_member_commission_rmb"));
        var leader = ((List<Map<String, Object>>) result.get("leader_summary")).get(0);
        assertEquals(new BigDecimal("50.00"), leader.get("recovered_commission_base_amount"));
        assertEquals(new BigDecimal("60.00"), leader.get("recovered_special_commission_base_amount"));
        assertEquals(new BigDecimal("2.00"), leader.get("leader_normal_commission_rmb"));
        assertEquals(new BigDecimal("2.40"), leader.get("leader_special_channel_commission_rmb"));
        assertEquals(new BigDecimal("4.40"), leader.get("leader_commission_rmb"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void specialAmountFlowsIntoPersonMentorAndLeaderWhileKeepingFractions() {
        var mapper = mock(RevenueMapper.class);
        var config = mock(CrawlerConfigService.class);
        var scopes = mock(DataScopeService.class);
        when(scopes.current()).thenReturn(DataScope.all());
        when(config.getRevenueConfig()).thenReturn(Map.of("teacherMap", Map.of("A-导师", "-teacher"),
                "leaderConfig", Map.of("A", "A-导师"), "exchangeRate", 1, "rateFactor", 1,
                "departedEmployees", List.of()));
        when(mapper.adminOrderStats(any(), any(), any(), any(), any())).thenReturn(List.of(Map.of(
                "admin_name", "A-导师", "user_group", "A", "original_amount", 100, "successful_orders", 2)));
        when(mapper.groupOrderStats(any(), any(), any())).thenReturn(List.of(Map.of("user_group", "A", "original_amount", 100)));
        when(mapper.specialChannelStats(any(), any(), any(), any(), any())).thenReturn(List.of(
                Map.of("admin_name", "A-导师", "user_group", "A", "special_orders", 3),
                Map.of("admin_name", "A-实习-teacher", "user_group", "A", "special_orders", 1),
                Map.of("admin_name", "A-只有特殊通道", "user_group", "A", "special_orders", 2)));
        var result = new RevenueSummaryService(mapper, config, scopes, new ObjectMapper())
                .summarize("A", "2026-10-01", "2026-10-31");
        var people = (List<Map<String, Object>>) result.get("personal_performance");
        var mentor = people.stream().filter(p -> p.get("real_name").equals("A-导师")).findFirst().orElseThrow();
        assertEquals(new BigDecimal("100.00"), mentor.get("original_amount"));
        assertEquals(new BigDecimal("90.00"), mentor.get("special_channel_amount"));
        assertEquals(new BigDecimal("30.00"), mentor.get("synced_amount"));
        assertEquals(new BigDecimal("220.00"), mentor.get("successful_amount"));
        assertEquals(new BigDecimal("5"), mentor.get("successful_orders"));
        assertEquals(new BigDecimal("3.00"), mentor.get("regular_commission_rmb"));
        assertEquals(new BigDecimal("3.60"), mentor.get("special_channel_commission_rmb"));
        var specialOnly = people.stream().filter(p -> p.get("real_name").equals("A-只有特殊通道")).findFirst().orElseThrow();
        assertEquals(new BigDecimal("60.00"), specialOnly.get("successful_amount"));
        assertEquals(new BigDecimal("0.00"), specialOnly.get("regular_commission_rmb"));
        var leader = ((List<Map<String, Object>>) result.get("leader_summary")).get(0);
        assertEquals(new BigDecimal("280.00"), leader.get("original_amount"));
        assertEquals(new BigDecimal("220.00"), leader.get("leader_personal_amount"));
        assertEquals(new BigDecimal("0.00"), leader.get("commission_base_amount"));
        assertEquals(new BigDecimal("60.00"), leader.get("recovered_special_commission_base_amount"));
        assertEquals(new BigDecimal("1.20"), leader.get("leader_special_channel_commission_rmb"));
        verify(mapper).specialChannelStats(eq("A"), isNull(), eq(List.of()), eq("2026-10-01"), eq("2026-10-31"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void sharedRowsDoNotLeakSpecialChannelAmountWithoutAmountPermission() {
        var mapper = mock(RevenueMapper.class);
        var config = mock(CrawlerConfigService.class);
        var scopes = mock(DataScopeService.class);
        when(config.getRevenueConfig()).thenReturn(Map.of("departedEmployees", List.of()));
        when(scopes.current()).thenReturn(new DataScope(false, false, "A-本人", List.of("A-共享"), Set.of("performance.real_name")));
        when(mapper.specialChannelStats(any(), any(), any(), any(), any())).thenReturn(List.of(
                Map.of("admin_name", "A-共享", "user_group", "A", "special_orders", 3)));
        var result = new RevenueSummaryService(mapper, config, scopes, new ObjectMapper())
                .summarize("A", "2026-10-01", "2026-10-31");
        var shared = ((List<Map<String, Object>>) result.get("personal_performance")).stream()
                .filter(p -> "A-共享".equals(p.get("real_name"))).findFirst().orElseThrow();
        assertFalse(shared.containsKey("successful_amount"));
        assertFalse(shared.containsKey("special_channel_amount"));
        assertFalse(shared.containsKey("special_channel_orders"));
        assertFalse(shared.containsKey("special_channel_commission_base_rmb"));
        assertFalse(shared.containsKey("special_channel_commission_rate"));
        assertFalse(shared.containsKey("special_channel_commission_rmb"));
        verify(mapper).specialChannelStats(eq("A"), eq("A-本人,A-共享"), eq(List.of()), eq("2026-10-01"), eq("2026-10-31"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void specialChannelDoesNotPushNormalOrdersIntoHigherCommissionTier() {
        var mapper = mock(RevenueMapper.class);
        var config = mock(CrawlerConfigService.class);
        var scopes = mock(DataScopeService.class);
        when(scopes.current()).thenReturn(DataScope.all());
        when(config.getRevenueConfig()).thenReturn(Map.of("departedEmployees", List.of(), "exchangeRate", 2,
                "rateFactor", 0.5, "specialChannelOrderAmount", 1000));
        when(mapper.adminOrderStats(any(), any(), any(), any(), any())).thenReturn(List.of(
                Map.of("admin_name", "member", "user_group", "A", "original_amount", 29000)));
        when(mapper.specialChannelStats(any(), any(), any(), any(), any())).thenReturn(List.of(
                Map.of("admin_name", "member", "user_group", "A", "special_orders", 32)));
        var result = new RevenueSummaryService(mapper, config, scopes, new ObjectMapper()).summarize("A", "2026-11-01", "2026-11-20");
        var person = ((List<Map<String, Object>>) result.get("personal_performance")).get(0);
        assertEquals(new BigDecimal("29000.00"), person.get("regular_commission_base_rmb"));
        assertEquals(new BigDecimal("32000.00"), person.get("special_channel_commission_base_rmb"));
        assertEquals(new BigDecimal("870.00"), person.get("regular_commission_rmb"));
        assertEquals(new BigDecimal("1600.00"), person.get("special_channel_commission_rmb"));
        assertEquals(new BigDecimal("2470.00"), person.get("total_member_commission_rmb"));
    }
}
