package com.cyberflow.admin.dashboard.service;

import com.cyberflow.admin.common.DataScope;
import com.cyberflow.admin.common.DataScopeService;
import com.cyberflow.admin.common.ExcludedGroupQueryInterceptor;
import com.cyberflow.admin.dashboard.mapper.SiteOrderRankingMapper;
import com.cyberflow.admin.dashboard.model.SiteOrderRankingQuery;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SiteOrderRankingServiceTest {
    private final SiteOrderRankingMapper mapper = mock(SiteOrderRankingMapper.class);
    private final DataScopeService scopes = mock(DataScopeService.class);
    private final SiteOrderRankingService service = new SiteOrderRankingService(mapper, scopes);

    @Test void rejectsSortInjectionAndInvalidDateRangesBeforeQuerying() {
        var query = new SiteOrderRankingQuery();
        query.setSortBy("total_orders; DROP TABLE orders");
        assertThrows(IllegalArgumentException.class, () -> service.list(query));
        query.setSortBy("total_orders");
        query.setSortOrder("desc; SELECT 1");
        assertThrows(IllegalArgumentException.class, () -> service.list(query));
        when(scopes.current()).thenReturn(DataScope.all());
        query.setSortOrder("desc");
        query.setStartDate("2026-11-06");
        query.setEndDate("2026-11-05");
        assertThrows(IllegalArgumentException.class, () -> service.list(query));
        query.setStartDate("2026-02-30");
        assertThrows(IllegalArgumentException.class, () -> service.list(query));
        verifyNoInteractions(mapper);
    }

    @Test void scopesBothSidesToOwnOwnerAndBoundsPagination() {
        when(scopes.current()).thenReturn(new DataScope(false, false, "甲", List.of("乙"), Set.of("order.amount")));
        when(mapper.list(anyMap(), anyString(), anyString(), anyLong(), anyInt())).thenReturn(List.of());
        var query = new SiteOrderRankingQuery();
        query.setPage(-2);
        query.setSize(10000);
        query.setCurrency("usd");
        query.setUserGroup(" C ");
        query.setSiteStartDate("2026-07-01");
        query.setEndDate("2026-11-05");
        var result = service.list(query);
        var captor = ArgumentCaptor.forClass(Map.class);
        verify(mapper).list(captor.capture(), eq("total_orders"), eq("DESC"), eq(0L), eq(100));
        assertEquals("甲", captor.getValue().get("ownerName"));
        assertEquals("C", captor.getValue().get("userGroup"));
        assertEquals("USD", captor.getValue().get("currency"));
        assertEquals("2026-07-01", captor.getValue().get("siteStartDate"));
        assertEquals("2026-11-05", captor.getValue().get("endDate"));
        assertEquals(1, result.get("page"));
        assertEquals(100, result.get("size"));
    }

    @Test void queryParsesWithExclusionsAndUsesLatestSnapshotBeforePagination() {
        var config = new Configuration();
        config.addMapper(SiteOrderRankingMapper.class);
        var filters = new HashMap<String, Object>();
        filters.put("ownerName", "甲");
        filters.put("userGroup", "C");
        filters.put("startDate", "2026-11-01");
        filters.put("endDate", "2026-11-05");
        String sql = config.getMappedStatement(SiteOrderRankingMapper.class.getName() + ".list")
                .getBoundSql(Map.of("f", filters, "sortBy", "total_orders", "sortOrder", "DESC", "offset", 20L, "size", 20)).getSql();
        assertTrue(sql.contains("i.rn = 1"));
        assertTrue(sql.contains("s.cat_names, s.product_category"));
        assertTrue(sql.contains("COALESCE(o.user_group, '') = COALESCE(s.user_group, '')"));
        assertTrue(sql.contains("FIND_IN_SET(s.admin_name"));
        assertTrue(sql.contains("FIND_IN_SET(admin_name"));
        assertTrue(sql.contains("COUNT(DISTINCT COALESCE(NULLIF(TRIM(dedupe_key)"));
        assertTrue(sql.contains("ORDER BY total_orders DESC, site_domain ASC, id ASC LIMIT"));
        String scoped = new ExcludedGroupQueryInterceptor(() -> List.of("隐藏组")).filterSql(sql, List.of("隐藏组"));
        assertTrue(scoped.contains("s.user_group NOT IN ('隐藏组')"));
        assertTrue(scoped.contains("orders.user_group NOT IN ('隐藏组')"));
    }
}
