package com.cyberflow.admin.crawler.health;

import com.cyberflow.admin.common.DataScope;
import com.cyberflow.admin.common.DataScopeService;
import com.cyberflow.admin.system.entity.SysUser;
import com.cyberflow.admin.system.mapper.SysUserMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.cyberflow.admin.crawler.health.SiteQuality.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@EnabledIfEnvironmentVariable(named = "SITE_QUALITY_TEST_DB", matches = "jdbc:mysql://127\\.0\\.0\\.1:3306/site_quality_test.*")
class SiteQualityStoreDatabaseTest {
    @Test
    void preservesHistoryAndScopesWebAndExportsToTheCurrentOwner() throws Exception {
        var dataSource = new DriverManagerDataSource(System.getenv("SITE_QUALITY_TEST_DB"), "root", "");
        var jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("CREATE TABLE site_info (id BIGINT PRIMARY KEY, site_domain VARCHAR(255) NOT NULL, admin_name VARCHAR(100), user_group VARCHAR(32))");
        jdbc.execute("CREATE TABLE site_indexing_history (id BIGINT PRIMARY KEY, site_domain VARCHAR(255), recorded_at DATETIME, index_count INT)");
        new ResourceDatabasePopulator(new FileSystemResource(System.getenv("SITE_QUALITY_TEST_MIGRATION"))).execute(dataSource);
        jdbc.update("INSERT INTO site_info VALUES (1,'a.example.test','alice','A'),(2,'b.example.test','bob','B')");
        jdbc.update("INSERT INTO site_indexing_history VALUES (1,'www.a.example.test','2026-11-20 08:00:00',14)");
        var json = new ObjectMapper().findAndRegisterModules();
        var store = new SiteQualityStore(jdbc, json);
        var scope = mock(DataScopeService.class);
        var users = mock(SysUserMapper.class);
        var service = new SiteQualityService(store, scope, users);
        var transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        var time = LocalDateTime.of(2026, 11, 23, 8, 0);
        var evidence = new Issue("Q-001", Severity.CRITICAL, "检查索引指令", Map.of("meta", "noindex"), false);
        var analysis = new Analysis("ANALYZED", null, List.of(evidence));
        var filters = new SiteQualityService.Filters(null, null, null, null, null, null);
        var mvc = MockMvcBuilders.standaloneSetup(new SiteQualityController(service, mock(SiteQualityRunner.class), json)).build();

        for (int version = 0; version < 4; version++) {
            var attempt = new Attempt(1, "a.example.test", "success-" + version, time.plusMinutes(version), Outcome.SUCCESS, null, analysis, null);
            transaction.executeWithoutResult(status -> store.saveBatch(List.of(attempt)));
        }
        transaction.executeWithoutResult(status -> store.saveBatch(List.of(
                new Attempt(1, "a.example.test", "rate-limited", time.plusHours(1), Outcome.SKIPPED, "RATE_LIMITED", null, null),
                new Attempt(2, "b.example.test", "bob-task", time, Outcome.SUCCESS, null, analysis, null),
                new Attempt(1, "a.example.test", "stale-task", time.minusHours(1), Outcome.SUCCESS, null, analysis, null))));
        when(scope.current()).thenReturn(new DataScope(false, true, "alice", List.of(), Set.of()));
        var detail = service.detail(1);
        assertEquals(Status.REVIEW, detail.site().status());
        assertEquals("success-3", detail.site().lastValid().taskId());
        assertEquals(List.of("success-3", "success-2", "success-1"), detail.snapshots().stream().map(SiteQualityStore.Snapshot::taskId).toList());
        assertEquals(14, detail.indexing().indexedPages());
        assertThrows(IllegalArgumentException.class, () -> service.detail(2));

        var operator = new SysUser();
        operator.setId(12L);
        when(users.selectByUsername("operator")).thenReturn(operator);
        transaction.executeWithoutResult(status -> service.confirm(1, "Q-001",
                new SiteQualityService.ConfirmationRequest("INTENTIONAL", 90, "approved", "success-3"),
                new UsernamePasswordAuthenticationToken("operator", "")));
        assertTrue(service.detail(1).site().issues().get(0).confirmed());

        String path = "/admin/crawler/site-health/quality";
        mvc.perform(get(path).param("status", "REVIEW"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.counts.REVIEW").value(1))
                .andExpect(jsonPath("$.data.records[0].domain").value("a.example.test"));
        mvc.perform(get(path + "/export").param("format", "json").param("status", "REVIEW"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.summary.REVIEW").value(1))
                .andExpect(jsonPath("$.records[0].site.issues[0].issue.evidence.meta").value("noindex"))
                .andExpect(jsonPath("$.records.length()").value(1));
        String csv = mvc.perform(get(path + "/export").param("format", "csv").param("status", "REVIEW"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertTrue(csv.contains("\"summary\",\"" + VERSION + "\""));
        assertTrue(csv.contains("a.example.test") && csv.contains("RATE_LIMITED") && csv.contains("noindex"));
        assertFalse(csv.contains("b.example.test"));

        mvc.perform(get(path).param("ruleCode", "Q-001"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(0));
        when(scope.current()).thenReturn(DataScope.all());
        mvc.perform(get(path).param("size", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.records[0].domain").value("b.example.test"));
        mvc.perform(get(path).param("status", "REVIEW"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.statusOptions.CRITICAL").value(1));
        mvc.perform(get(path).param("ruleCode", "q-001").param("keyword", "B.EXAMPLE"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.records[0].domain").value("b.example.test"))
                .andExpect(jsonPath("$.data.adminNames[0]").value("alice"));
        mvc.perform(get(path + "/export").param("format", "json").param("ruleCode", "Q-001"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.summary.CRITICAL").value(1))
                .andExpect(jsonPath("$.records[0].site.domain").value("b.example.test"))
                .andExpect(jsonPath("$.records.length()").value(1));
        String ruleCsv = mvc.perform(get(path + "/export").param("format", "csv").param("ruleCode", "Q-001"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertTrue(ruleCsv.contains("b.example.test"));
        assertFalse(ruleCsv.contains("a.example.test"));

        jdbc.update("UPDATE site_info SET admin_name='bob' WHERE id=1");
        when(scope.current()).thenReturn(new DataScope(false, true, "alice", List.of(), Set.of()));
        assertEquals(0, service.export(filters).records().size());
        when(scope.current()).thenReturn(new DataScope(false, true, "bob", List.of(), Set.of()));
        assertEquals(2, service.export(filters).records().size());
        transaction.executeWithoutResult(status -> service.confirm(2, "Q-001",
                new SiteQualityService.ConfirmationRequest("INTENTIONAL", 90, null, "bob-task"),
                new UsernamePasswordAuthenticationToken("operator", "")));
        mvc.perform(get(path).param("ruleCode", "Q-001"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(0));
        jdbc.update("UPDATE site_info SET site_domain='renamed.example.test' WHERE id=1");
        assertEquals(Status.NOT_CHECKED, service.detail(1).site().status());
        transaction.executeWithoutResult(status -> store.saveBatch(List.of(
                new Attempt(1, "a.example.test", "stale-domain", time.plusDays(1), Outcome.SUCCESS, null, analysis, null))));
        assertNull(service.detail(1).site().lastValid());
    }
}
