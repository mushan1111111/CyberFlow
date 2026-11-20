package com.cyberflow.admin.common;

import com.cyberflow.admin.dashboard.mapper.RevenueMapper;
import com.cyberflow.admin.dashboard.mapper.SiteIndexingHistoryMapper;
import com.cyberflow.admin.dashboard.mapper.OrderMapper;
import com.cyberflow.admin.dashboard.mapper.SiteInfoMapper;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class ExcludedGroupQueryInterceptorTest {
    @Test
    void specialShortcutWindowQueriesKeepGroupExclusionsInsideTheCandidateSelection() {
        var config = new Configuration();
        config.addMapper(OrderMapper.class);
        Map<String,Object> params = new HashMap<>();
        params.put("specialChannels", List.of("StrangerPay"));
        params.put("offset", 0); params.put("size", 20);
        params.put("startDate", "2026-10-21"); params.put("endDate", "2026-10-31");
        for (String method : List.of("listOrdersFiltered", "countOrdersFiltered", "summarizeOrdersFiltered")) {
            String sql = config.getMappedStatement(OrderMapper.class.getName()+"."+method).getBoundSql(params).getSql();
            String filtered = assertDoesNotThrow(() -> interceptor.filterSql(sql, List.of("AB", "C", "D")));
            assertTrue(filtered.contains("special_source.user_group NOT IN ('AB', 'C', 'D')"));
            assertTrue(filtered.contains("ROW_NUMBER()"));
        }
    }
    private final ExcludedGroupQueryInterceptor interceptor = new ExcludedGroupQueryInterceptor(() -> List.of("AB", "C", "D"));

    @Test
    void filtersBeforeAggregationAndPreservesOwnerConstraintsAcrossJoinsAndUnions() {
        String sql = interceptor.filterSql("SELECT o.admin_name, COUNT(*) FROM orders o LEFT JOIN site_info s "
                + "ON s.site_domain=o.product_host WHERE o.admin_name=? GROUP BY o.admin_name", List.of("AB", "C", "D"));
        assertTrue(sql.contains("o.user_group NOT IN ('AB', 'C', 'D')"));
        assertTrue(sql.contains("s.user_group NOT IN ('AB', 'C', 'D')"));
        assertTrue(sql.contains("o.admin_name = ?"));
        String union = interceptor.filterSql("SELECT site_domain FROM site_info UNION ALL SELECT site_domain FROM retired_site_info", List.of("AB"));
        assertTrue(union.contains("site_info.user_group NOT IN ('AB')"));
        assertTrue(union.contains("retired_site_info.user_group NOT IN ('AB')"));
        assertEquals("SELECT * FROM orders", interceptor.filterSql("SELECT * FROM orders", List.of()));
    }

    @Test
    void realRevenueAndIndexingQueriesRemainParseableIncludingCohortsAndJsonCategories() {
        var config = new Configuration();
        config.addMapper(RevenueMapper.class);
        config.addMapper(SiteIndexingHistoryMapper.class);
        config.addMapper(OrderMapper.class);
        config.addMapper(SiteInfoMapper.class);
        Map<String, Object> params = new HashMap<>();
        params.put("userGroup", null);
        params.put("ownerName", null);
        params.put("teacherSuffixes", List.of("-mentor"));
        params.put("channels", List.of("mutiwp"));
        params.put("specialChannels", List.of("mutiwp"));
        params.put("startDate", "2026-10-01");
        params.put("endDate", "2026-10-31");
        params.put("siteCreatedMonth", "2026-10");
        params.put("filters", new HashMap<>());
        params.put("offset", 0);
        params.put("size", 10);
        for (Class<?> mapper : List.of(RevenueMapper.class, SiteIndexingHistoryMapper.class, OrderMapper.class, SiteInfoMapper.class)) {
            for (var method : mapper.getDeclaredMethods()) {
                String id = mapper.getName() + "." + method.getName();
                if (!config.hasStatement(id)) continue;
                var statement = config.getMappedStatement(id);
                if (statement.getSqlCommandType() != org.apache.ibatis.mapping.SqlCommandType.SELECT) continue;
                String sql = statement.getBoundSql(params).getSql();
                assertDoesNotThrow(() -> interceptor.filterSql(sql, List.of("AB", "C", "D")), id);
            }
        }
    }

    @Test
    void jsonTableArgumentsArePreservedAndImportCountsAreNotFiltered() {
        String function = "JSON_TABLE(JSON_ARRAY('a)''b'), '$[*]' COLUMNS(category_name VARCHAR(100) PATH '$'))";
        String sql = interceptor.filterSql("SELECT s.site_domain, j.category_name FROM site_info s JOIN " + function + " j", List.of("C"));
        assertTrue(sql.contains(function));
        assertFalse(sql.contains("__cf_json_table_"));
        assertTrue(sql.contains("s.user_group NOT IN ('C')"));
        var config = new Configuration();
        config.addMapper(com.cyberflow.admin.dashboard.mapper.SpecialChannelOrderMapper.class);
        var ms = config.getMappedStatement(com.cyberflow.admin.dashboard.mapper.SpecialChannelOrderMapper.class.getName() + ".countImported");
        var bound = ms.getBoundSql(Map.of("token", "test"));
        String original = bound.getSql();
        new ExcludedGroupQueryInterceptor(() -> { throw new AssertionError("Import counts must use the stored rows"); })
                .beforeQuery(null, ms, Map.of("token", "test"), null, null, bound);
        assertEquals(original, bound.getSql());
    }
}
