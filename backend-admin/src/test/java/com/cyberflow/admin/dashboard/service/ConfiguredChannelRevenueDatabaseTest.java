package com.cyberflow.admin.dashboard.service;

import com.cyberflow.admin.common.ExcludedGroupQueryInterceptor;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.cyberflow.admin.dashboard.mapper.RevenueMapper;
import com.cyberflow.admin.dashboard.mapper.SpecialChannelOrderMapper;
import org.apache.ibatis.datasource.unpooled.UnpooledDataSource;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.*;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="CYBERFLOW_ADMIN_ORDER_DB_TEST", matches="1")
class ConfiguredChannelRevenueDatabaseTest {
    @ParameterizedTest
    @ValueSource(strings = {"utf8mb4_0900_ai_ci", "utf8mb4_unicode_ci", "utf8mb4_general_ci"})
    void configuredChannelUsesWholeDedupedIdentityAndDoesNotIncludeOtherGroupsOrCaseVariants(String connectionCollation) throws Exception {
        var ds = new UnpooledDataSource("com.mysql.cj.jdbc.Driver", System.getenv("CYBERFLOW_TEST_DB_URL"),
                "root", System.getenv("CYBERFLOW_TEST_DB_PASSWORD"));
        var config = new Configuration(new Environment("temporary-orders", new JdbcTransactionFactory(), ds));
        config.addMapper(RevenueMapper.class);
        config.addMapper(SpecialChannelOrderMapper.class);
        var plugins = new MybatisPlusInterceptor();
        plugins.addInnerInterceptor(new ExcludedGroupQueryInterceptor(() -> List.of("AB", "C", "D", "陈")));
        config.addInterceptor(plugins);
        String schema = "cyberflow_channel_test_" + UUID.randomUUID().toString().replace("-", "");
        try (var session = new SqlSessionFactoryBuilder().build(config).openSession()) {
            try {
            try (var sql = session.getConnection().createStatement()) {
                sql.execute("CREATE DATABASE `" + schema + "` CHARACTER SET utf8mb4");
            }
            session.getConnection().setCatalog(schema);
            try (var sql = session.getConnection().createStatement()) {
                sql.execute("SET NAMES utf8mb4 COLLATE " + connectionCollation);
                sql.execute("CREATE TABLE orders (id BIGINT,user_group VARCHAR(32) COLLATE utf8mb4_unicode_ci,admin_name VARCHAR(100),"
                        + "create_time DATETIME,product_host VARCHAR(255) COLLATE utf8mb4_0900_ai_ci,shipping_email VARCHAR(255) COLLATE utf8mb4_general_ci,dedupe_key CHAR(64) COLLATE utf8mb4_bin,"
                        + "payment_channel VARCHAR(100),pay_status_text VARCHAR(40),site_tag INT,amount DECIMAL(10,2),platform_order_num VARCHAR(128) DEFAULT '',merchant_order_num VARCHAR(128),card_number VARCHAR(100) DEFAULT '411111******1111',is_valid INT DEFAULT 0) CHARACTER SET utf8mb4");
                sql.executeUpdate("INSERT INTO orders (id,user_group,admin_name,create_time,product_host,shipping_email,dedupe_key,payment_channel,pay_status_text,site_tag,amount) VALUES "
                        + "(1,'A','owner','2026-11-03','shop.example','a@test','shared','mutiwp','支付失败',0,0),"
                        + "(2,'A','owner','2026-11-03','shop.example','a@test','shared','regular','已支付',0,100),"
                        + "(3,'A','owner','2026-11-03','shop.example','a@test','shared','mutiwp','已支付',1,200),"
                        + "(4,'A','owner','2026-11-03','shop.example','b@test','another','mutiwp','支付失败',0,0),"
                        + "(5,'A','owner','2026-11-03','shop.example','c@test','case','Mutiwp','已支付',0,50),"
                        + "(6,'B','other','2026-11-03','shop.example','a@test','shared','regular','已支付',0,999),"
                        + "(7,'C','excluded','2026-11-03','shop.example','d@test','excluded','mutiwp','已支付',0,999),"
                        + "(8,'A','owner','2026-11-03','fallback.example',' SAME@TEST ',NULL,'mutiwp','已支付',0,10),"
                        + "(9,'A','owner','2026-11-03','fallback.example','same@test',NULL,'regular','已支付',0,20),"
                        + "(10,'A','owner','2026-11-03','no-email.example',NULL,NULL,'mutiwp','支付失败',0,0),"
                        + "(11,'陈','excluded','2026-11-03','shop.example','e@test','excluded-cn','mutiwp','已支付',0,500)");
                sql.executeUpdate("UPDATE orders SET merchant_order_num=COALESCE(dedupe_key,CASE WHEN id IN (8,9) THEN 'fallback' ELSE CAST(id AS CHAR) END)");
                sql.executeUpdate("INSERT INTO orders (id,user_group,admin_name,create_time,product_host,merchant_order_num,card_number,payment_channel,pay_status_text,site_tag,amount) VALUES (12,'A','owner','2026-11-02','shop.example','shared','411111******1111','mutiwp','支付失败',0,0),(13,'A','owner','2026-11-03','shop.example','mastercard-only','511111******1111','mutiwp','支付失败',0,0)");
                sql.executeUpdate("INSERT INTO orders (id,user_group,admin_name,create_time,product_host,merchant_order_num,card_number,payment_channel,pay_status_text,site_tag,amount,is_valid,shipping_email,dedupe_key) VALUES (14,'A','owner','2026-11-03','shop.example','different-merchant','411111******2222','mutiwp','支付失败',0,0,0,'a@test','shared'),(15,'A','owner','2026-11-03','shop.example','invalid-visa','411111******3333','mutiwp','支付失败',0,0,1,'a@test','invalid')");
                sql.executeUpdate("UPDATE orders SET platform_order_num='already-synced' WHERE id=1 AND user_group='A'");
                sql.execute("CREATE TABLE special_channel_orders (order_key VARCHAR(128),admin_name VARCHAR(100),user_group VARCHAR(32),submitted_at DATETIME,import_token VARCHAR(36)) CHARACTER SET utf8mb4");
                sql.executeUpdate("INSERT INTO special_channel_orders VALUES ('already-synced','owner','A','2026-11-03','fixture'),('manual-only','owner','A','2026-11-03','fixture')");
            }
            var mapper = session.getMapper(RevenueMapper.class);
            var rows = mapper.adminChannelOrderStats(null,null,List.of(),"2026-11-01","2026-11-03",List.of("mutiwp"));
            assertEquals(1, rows.size());
            var row = rows.get(0);
            assertEquals("A", row.get("user_group"));
            assertEquals(5L, ((Number)row.get("special_orders")).longValue());
            var day = mapper.adminChannelOrderStats(null,null,List.of(),"2026-11-03","2026-11-03",List.of("mutiwp"));
            assertEquals(4L, ((Number)day.get(0).get("special_orders")).longValue());
            assertEquals(2L, ((Number)row.get("paid_orders")).longValue());
            assertEquals(new BigDecimal("330.00"), row.get("paid_amount"));
            assertEquals(new BigDecimal("200.00"), row.get("batch_paid_amount"));
            assertEquals(1, mapper.groupChannelOrderStats(null,null,List.of(),"2026-11-01","2026-11-03",List.of("mutiwp")).size());
            assertEquals(3, mapper.domainChannelOrderStats(null,null,List.of(),"2026-11-01","2026-11-03",List.of("mutiwp")).size());
            assertTrue(mapper.adminChannelOrderStats(null,"someone-else",List.of(),"2026-11-01","2026-11-03",List.of("mutiwp")).isEmpty());
            var manual = mapper.specialChannelStats("A",null,List.of(),"2026-11-01","2026-11-03");
            assertEquals(2L, ((Number)manual.get(0).get("special_orders")).longValue());
            assertEquals(1,session.getMapper(SpecialChannelOrderMapper.class).countAlreadySynced("fixture",List.of("C")));
            session.rollback();
            } finally {
                try (var sql = session.getConnection().createStatement()) {
                    sql.execute("DROP DATABASE IF EXISTS `" + schema + "`");
                }
            }
        }
    }
}
