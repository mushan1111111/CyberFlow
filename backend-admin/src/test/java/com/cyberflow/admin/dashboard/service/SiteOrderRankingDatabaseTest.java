package com.cyberflow.admin.dashboard.service;

import com.cyberflow.admin.dashboard.mapper.SiteOrderRankingMapper;
import org.apache.ibatis.datasource.unpooled.UnpooledDataSource;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named = "CYBERFLOW_ORDER_DB_TEST", matches = "1")
class SiteOrderRankingDatabaseTest {
    @Test void aggregatesOnlyMatchingGroupAndOwnerWithLatestIndexAndStablePaging() throws Exception {
        var ds = new UnpooledDataSource("com.mysql.cj.jdbc.Driver", System.getenv("CYBERFLOW_TEST_DB_URL"),
                System.getenv().getOrDefault("CYBERFLOW_TEST_DB_USER", "root"), System.getenv("CYBERFLOW_TEST_DB_PASSWORD"));
        var config = new Configuration(new Environment("test", new JdbcTransactionFactory(), ds));
        config.addMapper(SiteOrderRankingMapper.class);
        try (var session = new SqlSessionFactoryBuilder().build(config).openSession(true);
             var st = session.getConnection().createStatement()) {
            // Connection-local fixtures shadow production names and disappear on close.
            st.execute("CREATE TEMPORARY TABLE site_info (id BIGINT, site_domain VARCHAR(255), admin_name VARCHAR(100), builder_username VARCHAR(100), user_group VARCHAR(32), created_at DATETIME, theme_name VARCHAR(100), cat_names JSON, product_category VARCHAR(100)) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
            st.execute("CREATE TEMPORARY TABLE orders (id BIGINT, product_host VARCHAR(255), admin_name VARCHAR(100), user_group VARCHAR(32), amount DECIMAL(10,2), currency VARCHAR(10), pay_status_text VARCHAR(32), create_time DATETIME, dedupe_key VARCHAR(255), shipping_email VARCHAR(100)) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
            st.execute("CREATE TEMPORARY TABLE site_indexing_history (id BIGINT, site_domain VARCHAR(255), index_count INT, product_count INT, recorded_at DATETIME) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
            st.executeUpdate("INSERT INTO site_info VALUES (1,'example.test','甲','a','C','2026-07-08','theme',NULL,'旧分类'),(2,'empty.test','甲','a','C','2026-08-01','theme',NULL,'旧分类'),(3,'private.test','乙','b','C','2026-08-01','theme',NULL,'旧分类'),(4,'group.test','甲','a','D','2026-08-01','theme',NULL,'旧分类')");
            st.executeUpdate("UPDATE site_info SET cat_names=JSON_ARRAY('服装/女装', '配饰') WHERE id=1");
            st.executeUpdate("INSERT INTO orders VALUES (1,'www.EXAMPLE.test','甲','C',100,'USD','待支付','2026-11-01','k1','one@test'),(2,'example.test','甲','C',50,'USD','已支付','2026-11-02','k1','one@test'),(3,'example.test','甲','C',30,'USD','已支付','2026-11-05 23:59:59','k2','two@test'),(4,'example.test','甲','D',999,'USD','已支付','2026-11-02','other-group','x@test'),(5,'example.test','乙','C',500,'USD','已支付','2026-11-02','other-owner','y@test'),(6,'group.test','甲','C',888,'USD','已支付','2026-11-02','wrong-group','z@test')");
            st.executeUpdate("INSERT INTO site_indexing_history VALUES (1,'example.test',100,999,'2026-11-01'),(2,'www.EXAMPLE.test',200,40,'2026-11-05'),(3,'example.test',300,50,'2026-11-05')");
            var mapper = session.getMapper(SiteOrderRankingMapper.class);
            Map<String, Object> f = new HashMap<>();
            f.put("ownerName", "甲");
            f.put("startDate", "2026-11-01");
            f.put("endDate", "2026-11-05");
            assertEquals(3, mapper.count(f));
            var rows = mapper.list(f, "total_orders", "DESC", 0, 20);
            var first = rows.get(0);
            assertEquals("example.test", first.get("site_domain"));
            assertTrue(String.valueOf(first.get("cat_names")).contains("服装/女装"));
            assertEquals("旧分类", first.get("product_category"));
            assertEquals(3, ((Number) first.get("total_orders")).intValue());
            assertEquals(2, ((Number) first.get("deduplicated_orders")).intValue());
            assertEquals(2, ((Number) first.get("successful_orders")).intValue());
            assertEquals(new BigDecimal("180.00"), first.get("total_amount"));
            assertEquals(new BigDecimal("80.00"), first.get("successful_amount"));
            assertEquals(300, ((Number) first.get("index_count")).intValue());
            assertEquals(50, ((Number) first.get("product_count")).intValue());
            assertEquals("empty.test", mapper.list(f, "total_orders", "DESC", 1, 1).get(0).get("site_domain"));
            assertEquals(0, ((Number) rows.get(2).get("total_orders")).intValue());
            f.put("endDate", "2026-11-02");
            assertEquals(2, ((Number) mapper.list(f, "total_orders", "DESC", 0, 20).get(0).get("total_orders")).intValue());
            f.put("currency", "EUR");
            assertTrue(mapper.list(f, "total_orders", "DESC", 0, 20).stream().allMatch(row -> ((Number) row.get("total_orders")).intValue() == 0));
            f.put("userGroup", "C");
            assertEquals(2, mapper.count(f));
            f.put("siteStartDate", "2026-08-01");
            assertEquals(1, mapper.count(f));
        }
    }
}
