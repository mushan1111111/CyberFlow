package com.cyberflow.admin.common;

import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.cyberflow.admin.dashboard.mapper.RevenueMapper;
import com.cyberflow.admin.dashboard.mapper.SiteIndexingHistoryMapper;
import com.cyberflow.admin.dashboard.mapper.OrderMapper;
import org.apache.ibatis.datasource.unpooled.UnpooledDataSource;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.*;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

/** Explicit opt-in. Uses read-only transactions against the configured database. */
@EnabledIfEnvironmentVariable(named = "CYBERFLOW_READONLY_DB_TEST", matches = "1")
class ExcludedGroupQueriesDatabaseTest {
    @Test
    void orderListProjectionReturnsStoredChannelForAdministrator() throws Exception {
        try (var session = session(List.of())) {
            Object id;
            String group;
            String channel;
            String merchant;
            String domain;
            try (var sql = session.getConnection().createStatement();
                 var rows = sql.executeQuery("SELECT id,user_group,payment_channel,merchant_order_num,product_host FROM orders "
                         + "WHERE payment_channel<>'' AND merchant_order_num<>'' ORDER BY create_time DESC LIMIT 1")) {
                org.junit.jupiter.api.Assumptions.assumeTrue(rows.next(), "No enriched order available");
                id = rows.getObject(1); group = rows.getString(2); channel = rows.getString(3);
                merchant = rows.getString(4); domain = rows.getString(5);
            }
            var rows = session.getMapper(OrderMapper.class).listOrdersFiltered(
                    merchant,null,group,domain,null,null,null,null,null,null,0,100,null,null, null, null, null, null);
            var row = rows.stream().filter(item -> String.valueOf(id).equals(String.valueOf(item.get("id"))))
                    .findFirst().orElseThrow();
            assertTrue(row.containsKey("payment_channel"), "Order list SQL must select the stored payment channel");
            assertTrue(java.util.Objects.equals(channel,row.get("payment_channel")), "Returned channel must match stored value");
            assertEquals(merchant,row.get("merchant_order_num"));
            session.rollback();
        }
    }

    @Test
    void configuredChannelQueriesExecuteOnCurrentBusinessSchemaWithoutMutatingRows() throws Exception {
        try (var session = session(List.of("AB", "C", "D", "陈"))) {
            var mapper = session.getMapper(RevenueMapper.class);
            var channels = mapper.paymentChannels().stream().limit(3).toList();
            if (channels.isEmpty()) channels = List.of("fixture-channel");
            assertNotNull(mapper.adminChannelOrderStats(null,null,List.of(),"2026-11-01","2026-11-03",channels));
            assertNotNull(mapper.groupChannelOrderStats(null,null,List.of(),"2026-11-01","2026-11-03",channels));
            assertNotNull(mapper.domainChannelOrderStats(null,null,List.of(),"2026-11-01","2026-11-03",channels));
            session.rollback();
        }
    }

    @Test
    void personalSiteCountMatchesCurrentSiteListWithoutRetiredRows() throws Exception {
        try (var session = session(List.of())) {
            long reported = session.getMapper(RevenueMapper.class)
                    .adminSiteStats(null, null, List.of(), "2026-10-01", "2026-10-31").stream()
                    .mapToLong(row -> ((Number) row.get("site_count")).longValue()).sum();
            try (var statement = session.getConnection().createStatement();
                 var rows = statement.executeQuery("SELECT COUNT(*) FROM site_info "
                         + "WHERE TRIM(COALESCE(admin_name, '')) <> '' "
                         + "AND TRIM(COALESCE(user_group, '')) <> ''")) {
                assertTrue(rows.next());
                assertEquals(rows.getLong(1), reported);
            }
            session.rollback();
        }
    }

    private SqlSession session(List<String> groups) throws Exception {
        var datasource = new UnpooledDataSource("com.mysql.cj.jdbc.Driver", System.getenv("CYBERFLOW_TEST_DB_URL"),
                "root", System.getenv("CYBERFLOW_TEST_DB_PASSWORD"));
        var configuration = new Configuration(new Environment("read-only", new JdbcTransactionFactory(), datasource));
        configuration.addMapper(RevenueMapper.class);
        configuration.addMapper(SiteIndexingHistoryMapper.class);
        configuration.addMapper(OrderMapper.class);
        var plugins = new MybatisPlusInterceptor();
        plugins.addInnerInterceptor(new ExcludedGroupQueryInterceptor(() -> groups));
        configuration.addInterceptor(plugins);
        var session = new SqlSessionFactoryBuilder().build(configuration).openSession();
        try (var statement = session.getConnection().createStatement()) {
            statement.execute("SET TRANSACTION READ ONLY");
        }
        return session;
    }

    @Test
    void liveQueriesExecuteWithUtf8CohortsJsonCategoriesAndExactGroupExclusion() throws Exception {
        try (var raw = session(List.of()); var filtered = session(List.of("AB", "C", "D"))) {
            var mapper = filtered.getMapper(RevenueMapper.class);
            var special = mapper.specialChannelStats(null, null, List.of(), "2026-10-01", "2026-10-31");
            assertTrue(special.stream().noneMatch(row -> List.of("AB", "C", "D").contains(row.get("user_group"))));
            assertEquals(raw.getMapper(RevenueMapper.class).specialChannelStats("A", null, List.of(), "2026-10-01", "2026-10-31"),
                    mapper.specialChannelStats("A", null, List.of(), "2026-10-01", "2026-10-31"));
            assertDoesNotThrow(() -> mapper.adminSiteStats(null, null, List.of(), "2026-10-01", "2026-10-31"));
            assertDoesNotThrow(() -> mapper.revenueSites(null, null, List.of(), "2026-10"));
            assertDoesNotThrow(() -> mapper.adminOrderCategoryStats(null, null, List.of(), "2026-10-01", "2026-10-31"));
            assertDoesNotThrow(() -> mapper.groupOrderCategoryStats(null, "2026-10-01", "2026-10-31"));
            assertDoesNotThrow(() -> filtered.getMapper(SiteIndexingHistoryMapper.class).countLatestSites(Map.of()));
        }
    }
}
