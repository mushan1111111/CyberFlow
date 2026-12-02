package com.cyberflow.admin.dashboard.service;

import com.cyberflow.admin.dashboard.mapper.OrderMapper;
import com.cyberflow.admin.dashboard.mapper.RevenueMapper;
import org.apache.ibatis.datasource.unpooled.UnpooledDataSource;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.*;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.math.BigDecimal;
import java.sql.Statement;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** Disposable, randomly named test schemas keep fixture writes separate from business tables. */
@EnabledIfEnvironmentVariable(named = "CYBERFLOW_REPORT_DB_TEST", matches = "1")
class RevenueOrderFiltersDatabaseTest {
    @Test
    void specialShortcutUsesOneFirstQualifyingAttemptBeforeDatesPaginationAndTotals() throws Exception {
        try (var fixture = fixture()) {
            try (var sql = fixture.session().getConnection().createStatement()) {
                sql.executeUpdate("INSERT INTO orders (id,amount,user_group,admin_name,product_host,merchant_order_num,create_time,card_number,is_valid,is_fraud,payment_channel,shipping_email) VALUES "
                        + "(900,10,'A','alice','special.test','m1','2026-10-21','511111******1111',0,0,'StrangerPay','same@test'),"
                        + "(901,10,'A','alice','special.test','m1','2026-10-22','411111******1111',0,0,'StrangerPay','same@test'),"
                        + "(902,10,'A','alice','special.test','m1','2026-10-23','411111******2222',0,0,'StrangerPay','same@test'),"
                        + "(903,20,'A','alice','special.test','m2','2026-10-22','411111******3333',0,1,'StrangerPay','same@test'),"
                        + "(904,30,'A','alice','special.test','invalid','2026-10-22','411111******1111',1,0,'StrangerPay','same@test'),"
                        + "(905,30,'A','alice','special.test','other-channel','2026-10-22','411111******1111',0,0,'regular','same@test'),"
                        + "(906,30,'A','','special.test','unassigned','2026-10-22','411111******1111',0,0,'StrangerPay','same@test'),"
                        + "(907,30,'A','alice','special.test','prior','2026-10-20','411111******1111',0,0,'StrangerPay','same@test'),"
                        + "(908,30,'A','alice','special.test','prior','2026-10-22','411111******1111',0,0,'StrangerPay','same@test'),"
                        + "(909,40,'A','alice','www.special.test','normalized','2026-10-22','411111******1111',0,0,'StrangerPay','same@test'),"
                        + "(910,40,'A','alice','special.test','normalized','2026-10-22','411111******1111',0,0,'StrangerPay','same@test')");
            }
            var mapper = fixture.getMapper(OrderMapper.class);
            var channels = List.of("StrangerPay");
            var rows = mapper.listOrdersFiltered(null,null,"A",null,null,null,null,null,"2026-10-22","2026-10-23",0,50,null,null,null,null,null,channels);
            assertEquals(Set.of(901L,903L,909L), rows.stream().map(r -> ((Number)r.get("id")).longValue()).collect(java.util.stream.Collectors.toSet()));
            assertEquals(3L, mapper.countOrdersFiltered(null,null,"A",null,null,null,null,null,"2026-10-22","2026-10-23",null,null,null,null,null,channels));
            var summary = mapper.summarizeOrdersFiltered(null,null,"A",null,null,null,null,null,"2026-10-22","2026-10-23",null,null,null,null,null,channels);
            assertEquals(3L, ((Number)summary.get("total_count")).longValue());
            assertEquals(new BigDecimal("70.00"), summary.get("total_amount"));
            assertEquals(1, mapper.listOrdersFiltered(null,null,"A",null,null,null,null,null,"2026-10-22","2026-10-23",1,1,null,null,null,null,null,channels).size());
            assertEquals(0L, mapper.countOrdersFiltered(null,null,"A",null,null,null,null,null,"2026-10-23","2026-10-23",null,null,null,null,null,channels));
            assertEquals(0L, mapper.countOrdersFiltered(null,null,"A",null,null,null,null,null,null,null,null,null,null,null,null,List.of()));
        }
    }
    @Test
    void cardPlatformsFilterRowsCountsAndSummariesAndMaskRawNumbers() throws Exception {
        try (var fixture = fixture()) {
            var samples = List.of(
                    Map.entry("4111111111111111", "VISA"),
                    Map.entry(" 411111******2222 ", "VISA"),
                    Map.entry("511111******3333", "MASTERCARD"),
                    Map.entry("222100******4444", "MASTERCARD"),
                    Map.entry("272099******5555", "MASTERCARD"),
                    Map.entry("222000******4444", "OTHER"),
                    Map.entry("272100******5555", "OTHER"),
                    Map.entry("371234*****1234", "AMEX"),
                    Map.entry("601100******1234", "DISCOVER"),
                    Map.entry("352800******1234", "JCB"),
                    Map.entry("361234******1234", "DINERS"),
                    Map.entry("621234******1234", "UNIONPAY"),
                    Map.entry("811234******1234", "UNIONPAY"),
                    Map.entry("******1234", "UNKNOWN"), Map.entry("", "UNKNOWN"));
            try (var insert = fixture.session().getConnection().prepareStatement(
                    "INSERT INTO orders(id,amount,create_time,product_host,user_group,admin_name,card_number) VALUES (?,10,'2026-10-22','card.test','A','alice',?)")) {
                for (int i=0; i<samples.size(); i++) {
                    insert.setInt(1, 500+i); insert.setString(2, samples.get(i).getKey()); insert.executeUpdate();
                }
            }
            var mapper = fixture.getMapper(OrderMapper.class);
            for (String platform : samples.stream().map(Map.Entry::getValue).distinct().toList()) {
                long expected = samples.stream().filter(s -> s.getValue().equals(platform)).count();
                var rows = mapper.listOrdersFiltered(null,null,"A","card.test",null,null,null,null,null,null,0,50,null,null,null,null,platform, null);
                assertEquals(expected, rows.size());
                assertTrue(rows.stream().allMatch(r -> platform.equals(r.get("card_platform"))));
                assertEquals(expected, mapper.countOrdersFiltered(null,null,"A","card.test",null,null,null,null,null,null,null,null,null,null,platform, null));
                var totals = mapper.summarizeOrdersFiltered(null,null,"A","card.test",null,null,null,null,null,null,null,null,null,null,platform, null);
                assertEquals(expected, ((Number)totals.get("total_count")).longValue());
                assertEquals(0, new BigDecimal(expected*10).compareTo((BigDecimal)totals.get("total_amount")));
                if (platform.equals("VISA")) {
                    assertTrue(rows.stream().anyMatch(r -> "411111******1111".equals(r.get("card_number"))));
                    assertTrue(rows.stream().noneMatch(r -> "4111111111111111".equals(r.get("card_number"))));
                }
            }
        }
    }
    @Test
    void validAndExactChannelFiltersMatchRowsCountsAndTotalsWithoutAddingRiskConditions() throws Exception {
        try (var fixture = fixture()) {
            platformFixtures(fixture);
            try (var sql = fixture.session().getConnection().createStatement()) {
                sql.executeUpdate("UPDATE orders SET payment_channel='StrangerPay' WHERE id IN (101,102,103,104)");
                sql.executeUpdate("UPDATE orders SET customer_ip='2001:db8::1' WHERE id=101 AND user_group='A'");
            }
            var mapper = fixture.getMapper(OrderMapper.class);
            var rows = mapper.listOrdersFiltered(null,null,"A",null,null,null,null,null,null,null,0,50,null,null,0,"StrangerPay", null, null);
            assertEquals(2, rows.size());
            assertTrue(rows.stream().anyMatch(r -> "2001:db8::1".equals(r.get("customer_ip"))));
            assertTrue(rows.stream().allMatch(r -> ((Number)r.get("is_valid")).intValue() == 0));
            assertTrue(rows.stream().anyMatch(r -> ((Number)r.get("is_fraud")).intValue() == 1));
            assertEquals(2L, mapper.countOrdersFiltered(null,null,"A",null,null,null,null,null,null,null,null,null,0,"StrangerPay", null, null));
            var totals = mapper.summarizeOrdersFiltered(null,null,"A",null,null,null,null,null,null,null,null,null,0,"StrangerPay", null, null);
            assertEquals(2L, ((Number)totals.get("total_count")).longValue());
            assertEquals(2L, mapper.countOrdersFiltered(null,null,"A",null,null,null,null,null,null,null,null,null,1,"StrangerPay", null, null));
            assertEquals(0L, mapper.countOrdersFiltered(null,null,"A",null,null,null,null,null,null,null,null,null,0,"strangerpay", null, null));
        }
    }
    private record Fixture(SqlSession session, String schema) implements AutoCloseable {
        <T> T getMapper(Class<T> type) { return session.getMapper(type); }
        @Override
        public void close() throws Exception {
            try (var sql = session.getConnection().createStatement()) {
                sql.execute("DROP DATABASE IF EXISTS `" + schema + "`");
            } finally {
                session.close();
            }
        }
    }

    private Fixture fixture() throws Exception {
        String url = System.getenv().getOrDefault("CYBERFLOW_TEST_DB_URL",
                "jdbc:mysql://127.0.0.1:3306/?serverTimezone=Asia/Shanghai");
        int schemaStart = url.indexOf('/', "jdbc:mysql://".length());
        int queryStart = url.indexOf('?', schemaStart);
        // Start without any database selected, even if the supplied URL names a business database.
        url = url.substring(0, schemaStart + 1) + (queryStart < 0 ? "" : url.substring(queryStart));
        var datasource = new UnpooledDataSource("com.mysql.cj.jdbc.Driver",
                url,
                System.getenv().getOrDefault("CYBERFLOW_TEST_DB_USER", "root"),
                System.getenv("CYBERFLOW_TEST_DB_PASSWORD"));
        var configuration = new Configuration(new Environment("test", new JdbcTransactionFactory(), datasource));
        configuration.addMapper(OrderMapper.class);
        configuration.addMapper(RevenueMapper.class);
        var session = new SqlSessionFactoryBuilder().build(configuration).openSession(true);
        String schema = "cyberflow_report_test_" + UUID.randomUUID().toString().replace("-", "");
        var fixture = new Fixture(session, schema);
        try {
            try (Statement create = session.getConnection().createStatement()) {
                create.execute("CREATE DATABASE `" + schema + "` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");
            }
            session.getConnection().setCatalog(schema);
            try (Statement sql = session.getConnection().createStatement()) {
                try (var current = sql.executeQuery("SELECT DATABASE()")) {
                    assertTrue(current.next());
                    assertEquals(schema, current.getString(1));
                }
                sql.execute("CREATE TABLE order_fraud_reviews (id BIGINT AUTO_INCREMENT PRIMARY KEY, user_group VARCHAR(32), " +
                        "order_id BIGINT, email VARCHAR(255), decision VARCHAR(16), reviewer VARCHAR(100), note VARCHAR(500), " +
                        "reviewed_at DATETIME DEFAULT CURRENT_TIMESTAMP) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
                sql.execute("CREATE TABLE site_info (site_domain VARCHAR(255), admin_name VARCHAR(100), " +
                        "user_group VARCHAR(32), site_tag INT, cat_names JSON, product_category VARCHAR(100), " +
                        "domain_applied_at DATETIME, created_at DATETIME) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");
                sql.execute("CREATE TABLE retired_site_info LIKE site_info");
                sql.execute("CREATE TABLE orders (id BIGINT, amount DECIMAL(10,2), currency VARCHAR(10), " +
                        "create_time DATETIME, product_host VARCHAR(255), pay_status_text VARCHAR(50), " +
                        "customer_ip VARCHAR(45), customer_ip_country VARCHAR(100), shipping_email VARCHAR(255), shipping_address JSON, " +
                        "admin_name VARCHAR(100), user_group VARCHAR(32), theme_name VARCHAR(100), " +
                        "product_category VARCHAR(100), site_tag INT, product_info JSON, is_valid INT, is_fraud INT DEFAULT 0, dedupe_key VARCHAR(64), " +
                        "payment_channel VARCHAR(100) DEFAULT '', merchant_order_num VARCHAR(128) DEFAULT '',card_number VARCHAR(100)) " +
                        "CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");
                sql.executeUpdate("INSERT INTO site_info VALUES " +
                        "('live.test','alice','A',1,JSON_ARRAY('家居','家居','户外'),NULL,'2026-09-15','2026-10-01')," +
                        "('plain.test','alice','A',0,JSON_ARRAY('家居'),NULL,'2026-10-05','2026-09-01')," +
                        "('missing.test','alice','A',0,JSON_ARRAY('玩具'),NULL,NULL,'2026-10-07')");
                sql.executeUpdate("INSERT INTO retired_site_info VALUES " +
                        "('live.test','alice','A',2,JSON_ARRAY('旧分类'),NULL,'2026-08-01','2026-08-01')," +
                        "('retired.test','alice','A',2,JSON_ARRAY('玩具'),NULL,'2026-09-20','2026-10-02')," +
                        "('missing-retired.test','alice','A',0,JSON_ARRAY('玩具'),NULL,NULL,'2026-09-07')");
                sql.executeUpdate("INSERT INTO orders (id,amount,currency,create_time,product_host,pay_status_text," +
                        "shipping_email,admin_name,user_group,site_tag,is_valid,dedupe_key) VALUES " +
                        "(1,10,'USD','2026-10-02','WWW.LIVE.TEST','已支付','1@example.test','alice','A',0,0,'one')," +
                        "(2,20,'USD','2026-10-03','retired.test','支付失败','2@example.test','alice','A',0,0,'two')," +
                        "(3,30,'USD','2026-10-04','unknown.test','已支付','3@example.test','alice','A',0,0,'three')," +
                        "(4,40,'USD','2026-10-05','plain.test','已支付','4@example.test','alice','A',1,0,'four')," +
                        "(5,50,'USD','2026-10-06','live.test','支付失败','5@example.test','alice','A',0,1,'five')," +
                        "(6,60,'USD','2026-10-06','live.test','已支付','6@example.test','','B',0,0,'six')");
            }
        } catch (Exception | AssertionError error) {
            fixture.close();
            throw error;
        }
        return fixture;
    }

    @Test
    void resettingOrderSyncAlsoRemovesMerchantTimeCursorAndPreservesChannelCacheCursor() throws Exception {
        try (var fixture = fixture()) {
            try (var sql = fixture.session().getConnection().createStatement()) {
                sql.execute("CREATE TABLE crawl_cursor (cursor_key VARCHAR(100) PRIMARY KEY,cursor_value VARCHAR(255))");
                sql.executeUpdate("INSERT INTO crawl_cursor VALUES ('order_crawler_A','999'),"
                    + "('order_merchant_time_A','2026-11-04 12:00:00'),('order_channel_api_fixture','2026-11-04 12:00:00')");
            }
            assertEquals(2,fixture.getMapper(OrderMapper.class).resetOrderCursors());
            try (var sql = fixture.session().getConnection().createStatement();var rows=sql.executeQuery("SELECT cursor_key FROM crawl_cursor")) {
                assertTrue(rows.next());
                assertEquals("order_channel_api_fixture",rows.getString(1));
                assertFalse(rows.next());
            }
        }
    }

    @Test
    void merchantNumberIsReturnedAndFiltersRowsCountsAndSummaryWithoutInternalIdFallback() throws Exception {
        try (var fixture = fixture()) {
            try (var sql = fixture.session().getConnection().createStatement()) {
                sql.executeUpdate("UPDATE orders SET id=808080,merchant_order_num='0001234567890123456789' WHERE id=1 AND user_group='A'");
            }
            var orders = fixture.getMapper(OrderMapper.class);
            String number = "0001234567890123456789";
            var rows = orders.listOrdersFiltered(number,null,"A",null,null,null,null,null,null,null,0,20,null,null, null, null, null, null);
            assertEquals(1,rows.size());
            assertEquals(number,rows.get(0).get("merchant_order_num"));
            assertEquals(808080L,((Number)rows.get(0).get("id")).longValue());
            assertEquals(1L,orders.countOrdersFiltered(number,null,"A",null,null,null,null,null,null,null,null,null, null, null, null, null));
            var summary = orders.summarizeOrdersFiltered(number,null,"A",null,null,null,null,null,null,null,null,null, null, null, null, null);
            assertEquals(1L,((Number)summary.get("total_count")).longValue());
            assertEquals(new BigDecimal("10.00"),summary.get("total_amount"));
            assertEquals(0L,orders.countOrdersFiltered("808080",null,"A",null,null,null,null,null,null,null,null,null, null, null, null, null));
        }
    }

    @Test
    void buildTypeFiltersHaveMatchingRowsTotalsAndAmountsWithActiveRetiredAndSnapshotFallbacks() throws Exception {
        try (var session = fixture()) {
            var orders = session.getMapper(OrderMapper.class);
            for (int type = 0; type <= 2; type++) {
                int expectedType = type;
                var rows = orders.listOrdersFiltered(null, null, "A", null, null, null, null,
                        null, "2026-10-01", "2026-10-16", 0, 10, type, null, null, null, null, null);
                long total = orders.countOrdersFiltered(null, null, "A", null, null, null, null,
                        null, "2026-10-01", "2026-10-16", type, null, null, null, null, null);
                var summary = orders.summarizeOrdersFiltered(null, null, "A", null, null, null, null,
                        null, "2026-10-01", "2026-10-16", type, null, null, null, null, null);
                assertEquals(total, rows.size());
                assertEquals(total, ((Number) summary.get("total_count")).longValue());
                assertTrue(rows.stream().allMatch(row -> ((Number) row.get("site_tag")).intValue() == expectedType));
                assertEquals(rows.stream().map(row -> (BigDecimal) row.get("amount"))
                        .reduce(BigDecimal.ZERO, BigDecimal::add), summary.get("total_amount"));
                assertEquals(type == 2 ? 1 : 2, total);
            }
            var paid = orders.summarizeOrdersFiltered(null, null, "A", "live.test", "已支付", "USD", null,
                    "alice", "2026-10-01", "2026-10-16", 1, null, null, null, null, null);
            assertEquals(1L, ((Number) paid.get("paid_count")).longValue());
            assertEquals(new BigDecimal("10.00"), paid.get("paid_amount"));
            assertEquals(6L, orders.countOrdersFiltered(null, null, null, null, null, null, null,
                    null, null, null, null, null, null, null, null, null));
        }
    }

    @Test
    void cohortsUseApplicationDatesAndExcludeMissingDatesDespiteHavingAnImportDate() throws Exception {
        try (var session = fixture()) {
            var mapper = session.getMapper(RevenueMapper.class);
            var september = mapper.revenueSites("A", null, List.of(), "2026-09");
            assertEquals(Set.of("live.test", "retired.test"),
                    new HashSet<>(september.stream().map(row -> row.get("site_domain")).toList()));
            var october = mapper.revenueSites("A", null, List.of(), "2026-10");
            assertEquals(Set.of("plain.test"),
                    new HashSet<>(october.stream().map(row -> row.get("site_domain")).toList()));
            var all = mapper.revenueSites("A", null, List.of(), null);
            assertEquals(Set.of("live.test", "retired.test", "plain.test"),
                    new HashSet<>(all.stream().map(row -> row.get("site_domain")).toList()));
        }
    }

    @Test
    void groupTypesCountDistinctSitesAndIncludeOrdersWithoutAnAssignedAdministrator() throws Exception {
        try (var session = fixture()) {
            var mapper = session.getMapper(RevenueMapper.class);
            var group = mapper.groupOrderCategoryStats("A", "2026-10-01", "2026-10-16");
            var home = group.stream().filter(row -> row.get("category_name").equals("家居")).findFirst().orElseThrow();
            assertEquals(3L, ((Number) home.get("order_count")).longValue());
            assertEquals(2L, ((Number) home.get("ordered_site_count")).longValue());
            assertTrue(group.stream().noneMatch(row -> row.get("category_name").equals("旧分类")));
            var unassigned = mapper.groupOrderCategoryStats("B", "2026-10-01", "2026-10-16");
            assertEquals(2, unassigned.size());
            assertTrue(unassigned.stream().allMatch(row -> ((Number) row.get("order_count")).longValue() == 1));
            var shorter = mapper.groupOrderCategoryStats("A", "2026-10-01", "2026-10-05");
            var shorterHome = shorter.stream().filter(row -> row.get("category_name").equals("家居")).findFirst().orElseThrow();
            assertEquals(2L, ((Number) shorterHome.get("order_count")).longValue());
        }
    }
    private void platformFixtures(Fixture fixture) throws Exception {
        try (var sql = fixture.session().getConnection().createStatement()) {
            sql.executeUpdate("INSERT INTO site_info VALUES ('flag.test','alice','A',1,JSON_ARRAY('平台分类'),NULL,'2026-10-01','2026-10-01')," +
                    "('unknown-flag.test','alice','A',1,JSON_ARRAY('未同步分类'),NULL,'2026-10-01','2026-10-01')");
            sql.executeUpdate("INSERT INTO orders (id,user_group,admin_name,product_host,shipping_email,is_valid,is_fraud,dedupe_key,create_time,site_tag) VALUES " +
                    "(101,'A','alice','flag.test','first.last.1@gmail.com',0,0,'platform-normal','2026-10-12',1)," +
                    "(102,'A','alice','flag.test','normal@example.com',0,1,'platform-risk','2026-10-12',1)," +
                    "(103,'A','alice','flag.test','first.last.12345@gmail.com',1,1,'platform-risk2','2026-10-12',1)," +
                    "(104,'A','alice','flag.test','invalid@example.com',1,0,'platform-invalid','2026-10-12',1)," +
                    "(105,'A','alice','unknown-flag.test','unknown@example.com',0,NULL,'platform-unknown','2026-10-12',1)," +
                    "(106,'A','alice','flag.test','first.last.1@gmail.com',0,0,'platform-normal','2026-10-12',1)," +
                    "(107,'A','alice','flag.test','unknown-valid@example.com',NULL,0,'platform-unknown-valid','2026-10-12',1)," +
                    "(108,'A','alice','flag.test',NULL,0,0,'platform-no-email','2026-10-12',1)," +
                    "(109,'A','alice','flag.test','normal@example.com',0,1,'platform-risk','2026-10-12',1)," +
                    "(101,'B','alice','flag.test','other@example.com',0,1,'platform-other-group','2026-10-12',1)");
            sql.executeUpdate("INSERT INTO order_fraud_reviews (user_group,order_id,email,decision,reviewer,note) " +
                    "VALUES ('A',102,'normal@example.com','APPROVED','old-reviewer','旧审核通过不能覆盖支付平台风控')");
        }
    }

    @Test
    void platformFlagsReplaceEmailRulesAndLocalReviewsAcrossReports() throws Exception {
        try (var fixture = fixture()) {
            var orders = fixture.getMapper(OrderMapper.class);
            var revenue = fixture.getMapper(RevenueMapper.class);
            long originalSites = ((Number) revenue.adminSiteStats("A", null, List.of(), null, null).get(0).get("valid_ordered_site_count")).longValue();
            platformFixtures(fixture);
            fixture.session().clearCache();
            var summary = orders.businessSummary();
            assertEquals(14L, ((Number) summary.get("deduplicated_orders")).longValue());
            assertEquals(7L, ((Number) summary.get("valid_deduplicated_orders")).longValue());
            // The risk card is a raw order count, including repeated risk identities.
            assertEquals(4L, ((Number) summary.get("risk_orders")).longValue());
            var scoped = orders.businessSummaryByGroup("2026-10-01", "2026-11-01", "A", "alice");
            assertEquals(12L, ((Number) scoped.get("deduplicated_orders")).longValue());
            assertEquals(6L, ((Number) scoped.get("valid_deduplicated_orders")).longValue());
            assertEquals(3L, ((Number) scoped.get("risk_orders")).longValue());
            var group = revenue.groupOrderStats("A", null, null).get(0);
            assertEquals(12L, ((Number) group.get("total_orders")).longValue());
            assertEquals(6L, ((Number) group.get("valid_orders")).longValue());
            assertEquals(12L, List.of("standalone_orders", "batch_orders", "copy_orders").stream()
                    .mapToLong(key -> ((Number) group.get(key)).longValue()).sum());
            assertEquals(6L, ((Number) revenue.adminOrderStats("A", null, List.of(), null, null).get(0).get("valid_orders")).longValue());
            var domain = revenue.revenueOrdersByDomain(null, null, null, List.of()).stream()
                    .filter(row -> row.get("product_host").equals("flag.test")).findFirst().orElseThrow();
            assertEquals(7L, ((Number) domain.get("total_orders")).longValue());
            assertEquals(2L, ((Number) domain.get("valid_orders")).longValue());
            assertEquals(originalSites + 1, ((Number) revenue.adminSiteStats("A", null, List.of(), null, null).get(0).get("valid_ordered_site_count")).longValue());
            var category = revenue.groupOrderCategoryStats("A", null, null).stream()
                    .filter(row -> row.get("category_name").equals("平台分类")).findFirst().orElseThrow();
            assertEquals(6L, ((Number) category.get("order_count")).longValue());
            assertEquals(1L, ((Number) category.get("ordered_site_count")).longValue());
            assertTrue(revenue.adminOrderCategoryStats("A", null, List.of(), null, null).stream()
                    .anyMatch(row -> row.get("category_name").equals("未同步分类")));
            assertEquals(14L, orders.orderTrend("2026-10-01", "2026-11-01").stream()
                    .mapToLong(row -> ((Number) row.get("count")).longValue()).sum());
            assertEquals(16L, orders.countOrders());
        }
    }

    @Test
    void platformRiskFiltersMatchRowsCountsAndSummariesAndRefreshChangesStatistics() throws Exception {
        try (var fixture = fixture()) {
            platformFixtures(fixture);
            var orders = fixture.getMapper(OrderMapper.class);
            for (String state : List.of("RISK", "NORMAL", "UNKNOWN")) {
                var rows = orders.listOrdersFiltered(null, null, null, null, null, null, null, null, null, null, 0, 50, null, state, null, null, null, null);
                long count = orders.countOrdersFiltered(null, null, null, null, null, null, null, null, null, null, null, state, null, null, null, null);
                var totals = orders.summarizeOrdersFiltered(null, null, null, null, null, null, null, null, null, null, null, state, null, null, null, null);
                assertEquals(count, rows.size());
                assertEquals(count, ((Number) totals.get("total_count")).longValue());
                assertTrue(rows.stream().allMatch(row -> row.get("risk_status").equals(state)));
                assertEquals(state.equals("RISK") ? 4L : state.equals("NORMAL") ? 11L : 1L, count);
                if (!state.equals("NORMAL")) assertTrue(rows.stream().allMatch(row -> ((Number) row.get("effective_valid")).intValue() == 0));
            }
            try (var sql = fixture.session().getConnection().createStatement()) {
                sql.executeUpdate("UPDATE orders SET is_fraud=1 WHERE user_group='A' AND id IN (101,106)");
            }
            fixture.session().clearCache();
            assertEquals(14L, ((Number) orders.businessSummary().get("deduplicated_orders")).longValue());
            assertEquals(6L, ((Number) orders.businessSummary().get("valid_deduplicated_orders")).longValue());
            assertEquals(6L, ((Number) orders.businessSummary().get("risk_orders")).longValue());
        }
    }
    @Test
    void groupBTodays77RawOrdersAre34Deduplicated25ValidAnd32RiskOrders() throws Exception {
        try (var fixture = fixture()) {
            try (var insert = fixture.session().getConnection().prepareStatement(
                    "INSERT INTO orders (id,user_group,admin_name,product_host,shipping_email,is_valid,is_fraud,dedupe_key,create_time,site_tag) " +
                            "VALUES (?,'B','bob','b-today.test',?,?,?,?,'2026-10-27 10:00:00',0)")) {
                for (int index = 0; index < 77; index++) {
                    boolean risk = index < 32;
                    boolean valid = index >= 32 && index < 73;
                    int identity = risk ? index % 9 : valid ? 8 + (index - 32) % 25 : new int[]{8, 9, 10, 33}[index - 73];
                    insert.setInt(1, 1000 + index);
                    insert.setString(2, "customer" + identity + "@example.test");
                    insert.setInt(3, valid ? 0 : 1);
                    insert.setInt(4, risk ? 1 : 0);
                    insert.setString(5, "b-today-" + identity);
                    insert.executeUpdate();
                }
            }
            var orders = fixture.getMapper(OrderMapper.class);
            var revenue = fixture.getMapper(RevenueMapper.class);
            var summary = orders.businessSummaryByGroup("2026-10-27", "2026-10-28", "B", null);
            assertEquals(34L, ((Number) summary.get("deduplicated_orders")).longValue());
            assertEquals(25L, ((Number) summary.get("valid_deduplicated_orders")).longValue());
            assertEquals(32L, ((Number) summary.get("risk_orders")).longValue());
            assertEquals(77L, orders.countOrdersFiltered(null, null, "B", null, null, null, null,
                    null, "2026-10-27", "2026-10-27", null, null, null, null, null, null));
            var group = revenue.groupOrderStats("B", "2026-10-27", "2026-10-27").get(0);
            assertEquals(34L, ((Number) group.get("total_orders")).longValue());
            assertEquals(25L, ((Number) group.get("valid_orders")).longValue());
            assertEquals(34L, ((Number) group.get("standalone_orders")).longValue());
            var category = revenue.groupOrderCategoryStats("B", "2026-10-27", "2026-10-27").get(0);
            assertEquals(34L, ((Number) category.get("order_count")).longValue());
            var person = revenue.adminOrderStats("B", "bob", List.of(), "2026-10-27", "2026-10-27").get(0);
            assertEquals(34L, ((Number) person.get("total_orders")).longValue());
            var domain = revenue.revenueOrdersByDomain("2026-10-27", "2026-10-27", "bob", List.of()).get(0);
            assertEquals(34L, ((Number) domain.get("total_orders")).longValue());
            assertEquals(25L, ((Number) domain.get("valid_orders")).longValue());
            assertEquals(34L, orders.orderTrendByGroup("2026-10-27", "2026-10-28", "B", "bob").stream()
                    .mapToLong(row -> ((Number) row.get("count")).longValue()).sum());
        }
    }

}
