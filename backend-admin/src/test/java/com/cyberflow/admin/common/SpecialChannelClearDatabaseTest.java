package com.cyberflow.admin.common;

import com.cyberflow.admin.dashboard.mapper.SpecialChannelOrderMapper;
import com.cyberflow.admin.dashboard.service.SpecialChannelImportService;
import org.apache.ibatis.datasource.unpooled.UnpooledDataSource;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.*;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import java.time.LocalDateTime;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

/** All mutations target connection-local TEMPORARY tables; business tables are never mutated. */
@EnabledIfEnvironmentVariable(named = "CYBERFLOW_SPECIAL_CLEAR_TEST", matches = "1")
class SpecialChannelClearDatabaseTest {
    @Test
    void clearsAllDatesGroupsAndBatchesWhileOtherTablesStayIntactAndReuploadWorks() throws Exception {
        var datasource = new UnpooledDataSource("com.mysql.cj.jdbc.Driver", System.getenv("CYBERFLOW_TEST_DB_URL"),
                "root", System.getenv("CYBERFLOW_TEST_DB_PASSWORD"));
        var configuration = new Configuration(new Environment("temporary-clear-test", new JdbcTransactionFactory(), datasource));
        configuration.addMapper(SpecialChannelOrderMapper.class);
        try (var session = new SqlSessionFactoryBuilder().build(configuration).openSession()) {
            try (var sql = session.getConnection().createStatement()) {
                sql.execute("CREATE TEMPORARY TABLE special_channel_orders (order_key VARCHAR(128) PRIMARY KEY, "
                        + "admin_name VARCHAR(100), user_group VARCHAR(32), submitted_at DATETIME, domain VARCHAR(255) NOT NULL DEFAULT '', "
                        + "import_token CHAR(36), imported_at DATETIME DEFAULT CURRENT_TIMESTAMP)");
                sql.execute("CREATE TEMPORARY TABLE orders (marker INT)");
                sql.execute("CREATE TEMPORARY TABLE site_info (marker INT)");
                sql.execute("INSERT INTO orders VALUES (1),(2)");
                sql.execute("INSERT INTO site_info VALUES (1)");
                try (var definition = sql.executeQuery("SHOW CREATE TABLE special_channel_orders")) {
                    assertTrue(definition.next());
                    assertTrue(definition.getString(2).contains("CREATE TEMPORARY TABLE"));
                }
            }
            var mapper = session.getMapper(SpecialChannelOrderMapper.class);
            var first = new SpecialChannelOrderMapper.ImportedOrder("clear-test-one", "A-member", "A", LocalDateTime.of(2026, 10, 1, 0, 0));
            mapper.insertOrders(List.of(first), "temporary-batch-1");
            mapper.insertOrders(List.of(
                    new SpecialChannelOrderMapper.ImportedOrder("clear-test-two", "C-member", "C", LocalDateTime.of(2026, 11, 1, 0, 0)),
                    new SpecialChannelOrderMapper.ImportedOrder("clear-test-three", "D-member", "D", LocalDateTime.of(2026, 9, 1, 0, 0))), "temporary-batch-2");
            try (var sql = session.getConnection().createStatement()) {
                sql.executeUpdate("UPDATE special_channel_orders SET domain = 'already-listed.example'");
                String migration = Files.readString(Path.of("../script/migrations/20261103_discard_special_channel_domains.sql"));
                sql.executeUpdate(migration);
                sql.executeUpdate(migration); // Safe to apply again.
                try (var domains = sql.executeQuery("SELECT COUNT(*), SUM(domain <> '') FROM special_channel_orders")) {
                    assertTrue(domains.next());
                    assertEquals(3, domains.getInt(1));
                    assertEquals(0, domains.getInt(2));
                }
            }
            var service = new SpecialChannelImportService(mapper, null);
            assertEquals(3L, service.getSummary().get("total_orders"));
            assertEquals(3, service.clearAll().get("deleted_orders"));
            assertEquals(0L, mapper.countAll());
            try (var sql = session.getConnection().createStatement()) {
                try (var orders = sql.executeQuery("SELECT COUNT(*) FROM orders")) {
                    assertTrue(orders.next()); assertEquals(2, orders.getInt(1));
                }
                try (var sites = sql.executeQuery("SELECT COUNT(*) FROM site_info")) {
                    assertTrue(sites.next()); assertEquals(1, sites.getInt(1));
                }
            }
            mapper.insertOrders(List.of(first), "temporary-batch-3");
            assertEquals(1L, mapper.countAll());
            session.rollback();
        }
    }
}
