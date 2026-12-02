package com.cyberflow.admin.dashboard.service;

import com.cyberflow.admin.common.DataScope;
import com.cyberflow.admin.common.DataScopeService;
import com.cyberflow.admin.dashboard.mapper.OrderMapper;
import com.cyberflow.admin.dashboard.mapper.SiteIndexingHistoryMapper;
import com.cyberflow.admin.dashboard.mapper.SiteInfoMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OrderSharedFieldScopeTest {
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void cardFilteringIncludesSharedOwnersOnlyWithExplicitCardPermission(boolean granted) {
        var orders = mock(OrderMapper.class);
        var scopes = mock(DataScopeService.class);
        when(scopes.current()).thenReturn(new DataScope(false,false,"owner",List.of("shared"),
                granted ? Set.of("order.amount","order.card_number") : Set.of("order.amount")));
        var service = new DashboardService(mock(SiteInfoMapper.class),orders,mock(SiteIndexingHistoryMapper.class),scopes);
        service.getOrders(1,20,null,null,null,null,null,null,null,null,null,null,null,null,null,"visa");
        verify(orders).countOrdersFiltered(any(),any(),any(),any(),any(),any(),any(),
                eq(granted ? "owner,shared" : "owner"),any(),any(),any(),any(),any(),any(),eq("VISA"), any());
    }
    @Test
    void channelFiltersCannotExposeConcreteChannelsToMembers() {
        var orders = mock(OrderMapper.class);
        var scopes = mock(DataScopeService.class);
        when(scopes.current()).thenReturn(new DataScope(false,false,"A-member",List.of(),Set.of()));
        var service = new DashboardService(mock(SiteInfoMapper.class), orders, mock(SiteIndexingHistoryMapper.class), scopes);
        org.junit.jupiter.api.Assertions.assertThrows(org.springframework.security.access.AccessDeniedException.class,
                () -> service.getOrders(1,20,null,null,null,null,null,null,null,null,null,null,null,0,"StrangerPay"));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> service.getOrders(1,20,null,null,null,null,null,null,null,null,null,null,null,2,null));
    }
    @Test
    @SuppressWarnings("unchecked")
    void domainOrderDetailsAlsoHideChannelsForMembersWithAndWithoutDateFilter() {
        for (boolean admin : List.of(false,true)) {
            var orders = mock(OrderMapper.class);
            var scopes = mock(DataScopeService.class);
            when(scopes.current()).thenReturn(admin ? DataScope.all()
                    : new DataScope(false,false,"A-member",List.of(),Set.of()));
            var row = Map.<String,Object>of("id",1,"payment_channel","private-channel","amount",30);
            when(orders.listOrdersByDomain(any(),any(),anyInt(),anyInt())).thenReturn(List.of(row));
            when(orders.listOrdersByDomainAndDateRange(any(),any(),any(),any(),anyInt(),anyInt())).thenReturn(List.of(row));
            var service = new DashboardService(mock(SiteInfoMapper.class), orders, mock(SiteIndexingHistoryMapper.class), scopes);
            for (boolean dated : List.of(false,true)) {
                var result = service.getOrdersByDomain(1,20,"shop.example",dated?"2026-11-01":null,dated?"2026-11-03":null);
                var visible = ((List<Map<String,Object>>)result.get("list")).get(0);
                assertEquals(admin,visible.containsKey("payment_channel"));
                assertEquals(30,visible.get("amount"));
            }
        }
    }
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    @SuppressWarnings("unchecked")
    void concreteChannelsAreAdminOnlyIncludingOwnAndSharedOrders(boolean administrator) {
        var orders = mock(OrderMapper.class);
        var scopes = mock(DataScopeService.class);
        when(scopes.current()).thenReturn(administrator ? DataScope.all()
                : new DataScope(false, false, "A-本人", List.of("A-成员"), Set.of("order.amount", "order.payment_channel")));
        var own = Map.<String,Object>of("id", 1, "admin_name", "A-本人", "payment_channel", "private-channel", "amount", 30);
        var shared = Map.<String,Object>of("id", 2, "admin_name", "A-成员", "payment_channel", "private-channel", "amount", 60);
        when(orders.listOrdersFiltered(any(),any(),any(),any(),any(),any(),any(),any(),any(),any(),anyInt(),anyInt(),any(),any(), any(), any(), any(), any()))
                .thenReturn(List.of(own, shared));
        var service = new DashboardService(mock(SiteInfoMapper.class), orders, mock(SiteIndexingHistoryMapper.class), scopes);
        var result = service.getOrders(1,20,null,null,null,null,null,null,null,null,null,null,null);
        var rows = (List<Map<String,Object>>)result.get("list");
        for (var row : rows) assertEquals(administrator, row.containsKey("payment_channel"));
        assertEquals(30, rows.get(0).get("amount"));
        assertEquals("private-channel", own.get("payment_channel"));
    }
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void buildTypeFilteringIncludesSharedOwnersOnlyWhenTheFieldIsGranted(boolean typeGranted) {
        OrderMapper orders = mock(OrderMapper.class);
        DataScopeService scopes = mock(DataScopeService.class);
        Set<String> fields = typeGranted ? Set.of("order.amount", "order.site_tag") : Set.of("order.amount");
        when(scopes.current()).thenReturn(new DataScope(false, false, "A-本人", List.of("A-成员"), fields));
        DashboardService service = new DashboardService(mock(SiteInfoMapper.class), orders, mock(SiteIndexingHistoryMapper.class), scopes);

        service.getOrders(1, 20, null, null, null, null, null, null, null, null, null, 1, null);

        String expectedOwner = typeGranted ? "A-本人,A-成员" : "A-本人";
        verify(orders).countOrdersFiltered(any(), any(), any(), any(), any(), any(), any(),
                eq(expectedOwner), any(), any(), eq(1), org.mockito.ArgumentMatchers.isNull(), any(), any(), any(), any());
        verify(orders).listOrdersFiltered(any(), any(), any(), any(), any(), any(), any(),
                eq(expectedOwner), any(), any(), eq(0), eq(20), eq(1), org.mockito.ArgumentMatchers.isNull(), any(), any(), any(), any());
        verify(orders).summarizeOrdersFiltered(any(), any(), any(), any(), any(), any(), any(),
                eq(expectedOwner), any(), any(), eq(1), org.mockito.ArgumentMatchers.isNull(), any(), any(), any(), any());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void riskFilteringCannotInferSharedRowsWithoutThePlatformStatusGrant(boolean granted) {
        OrderMapper orders = mock(OrderMapper.class);
        DataScopeService scopes = mock(DataScopeService.class);
        Set<String> fields = granted ? Set.of("order.amount", "order.fraud_status") : Set.of("order.amount");
        when(scopes.current()).thenReturn(new DataScope(false, false, "A-本人", List.of("A-成员"), fields));
        DashboardService service = new DashboardService(mock(SiteInfoMapper.class), orders, mock(SiteIndexingHistoryMapper.class), scopes);
        service.getOrders(1, 20, null, null, null, null, null, null, null, null, null, null, "RISK");
        verify(orders).countOrdersFiltered(any(), any(), any(), any(), any(), any(), any(),
                eq(granted ? "A-本人,A-成员" : "A-本人"), any(), any(), any(), eq("RISK"), any(), any(), any(), any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void sharedRowsAndSummaryAreTrimmedByTheBackendWhitelist() {
        OrderMapper orders = mock(OrderMapper.class);
        DataScopeService scopes = mock(DataScopeService.class);
        when(scopes.current()).thenReturn(new DataScope(false, false, "A-本人", List.of("A-成员"),
                Set.of("order.amount", "order.currency")));
        when(orders.countOrdersFiltered(any(), any(), any(), any(), any(), any(), any(),
                eq("A-本人,A-成员"), any(), any(), any(), org.mockito.ArgumentMatchers.isNull(), any(), any(), any(), any())).thenReturn(1L);
        Map<String, Object> sharedRow = new LinkedHashMap<>();
        sharedRow.put("id", 99L);
        sharedRow.put("amount", 12.34);
        sharedRow.put("currency", "USD");
        sharedRow.put("shipping_email", "secret@example.com");
        sharedRow.put("admin_name", "A-成员");
        when(orders.listOrdersFiltered(any(), any(), any(), any(), any(), any(), any(),
                eq("A-本人,A-成员"), any(), any(), anyInt(), anyInt(), any(), org.mockito.ArgumentMatchers.isNull(), any(), any(), any(), any())).thenReturn(List.of(sharedRow));
        when(orders.summarizeOrdersFiltered(any(), any(), any(), any(), any(), any(), any(),
                eq("A-本人,A-成员"), any(), any(), any(), org.mockito.ArgumentMatchers.isNull(), any(), any(), any(), any())).thenReturn(new LinkedHashMap<>(Map.of(
                        "total_count", 1L, "total_amount", 12.34,
                        "paid_count", 1L, "paid_amount", 12.34)));
        DashboardService service = new DashboardService(mock(SiteInfoMapper.class), orders, mock(SiteIndexingHistoryMapper.class), scopes);

        Map<String, Object> result = service.getOrders(
                1, 20, null, null, null, null, null, null, null, null, null, null, null);

        Map<?, ?> row = ((List<Map<String, Object>>) result.get("list")).get(0);
        assertEquals(Set.of("amount", "currency"), row.keySet());
        Map<?, ?> summary = (Map<?, ?>) result.get("summary");
        assertEquals(12.34, summary.get("total_amount"));
        assertFalse(summary.containsKey("paid_count"));
        assertFalse(summary.containsKey("paid_amount"));
    }
}
