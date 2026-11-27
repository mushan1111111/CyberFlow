package com.cyberflow.admin.crawler.health;

import com.cyberflow.admin.common.DataScopeService;
import com.cyberflow.admin.crawler.config.service.CrawlerConfigService;
import com.cyberflow.admin.crawler.health.mapper.SiteHealthMapper;
import com.cyberflow.admin.crawler.task.entity.TaskHistory;
import com.cyberflow.admin.crawler.task.service.TaskHistoryService;
import com.cyberflow.admin.system.service.SysNotificationService;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Select;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.core.task.TaskExecutor;

import java.lang.reflect.Method;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.LongAdder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SiteHealthCheckServiceTest {

    @Test
    void healthyApexHostWinsOverBrokenWwwHost() throws Exception {
        HttpClient client = mock(HttpClient.class);
        when(client.send(any(), any())).thenAnswer(call -> {
            HttpRequest request = call.getArgument(0);
            if (request.uri().getHost().startsWith("www.")) {
                return response(request.uri(), 404, "", Map.of());
            }
            return response(request.uri(), 200, "<p>Learn about internal server error codes</p>", Map.of());
        });

        var result = check(client, "example.com", 0);

        assertTrue(result.healthy());
        assertEquals("https://example.com", result.finalUrl());
    }

    @Test
    void triesAlternateHostAfterAnHttpError() throws Exception {
        HttpClient client = mock(HttpClient.class);
        when(client.send(any(), any())).thenAnswer(call -> {
            HttpRequest request = call.getArgument(0);
            return request.uri().getHost().startsWith("www.")
                    ? response(request.uri(), 200, "<p>Store</p>", Map.of())
                    : response(request.uri(), 404, "", Map.of());
        });

        assertEquals("https://www.example.com", check(client, "example.com", 0).finalUrl());
    }

    @Test
    void ambiguousResponsesAreMarkedForReview() throws Exception {
        assertEquals(SiteHealthCheckService.CheckState.REVIEW,
                check(homepage(200, "<p>Store</p>", Map.of()), "www.example.com", 1200).state());
        assertEquals(SiteHealthCheckService.CheckState.REVIEW,
                check(homepage(200, "<html></html>", Map.of("cf-mitigated", List.of("challenge"))),
                        "www.example.com", 0).state());
        for (int status : new int[]{401, 403, 429}) {
            assertEquals(SiteHealthCheckService.CheckState.REVIEW,
                    check(homepage(status, "", Map.of()), "www.example.com", 0).state());
        }
    }

    @Test
    void imageProbeFailureIsReviewAndPreservesQueryParameters() throws Exception {
        HttpClient client = mock(HttpClient.class);
        String image = "https://www.example.com/wp-content/uploads/banner.png";
        when(client.send(any(), any())).thenAnswer(call -> {
            HttpRequest request = call.getArgument(0);
            if (request.uri().getPath().endsWith(".png")) {
                assertEquals("v=1&format=png", request.uri().getRawQuery());
                return response(request.uri(), 403, null, Map.of());
            }
            return response(request.uri(), 200, "<img src='" + image + "?v=1&amp;format=png'>", Map.of());
        });

        var result = check(client, "www.example.com", 0);

        assertEquals(SiteHealthCheckService.CheckState.REVIEW, result.state());
        assertTrue(result.reason().contains("Banner"));
    }

    @Test
    void explicitErrorPagesAndServerFailuresRemainUnhealthy() throws Exception {
        assertTrue(check(homepage(200, "<h1>Error establishing a database connection</h1>", Map.of()),
                "www.example.com", 0).unhealthy());
        assertTrue(check(homepage(503, "", Map.of()), "www.example.com", 0).unhealthy());
        assertTrue(check(homepage(403, "suspected phishing", Map.of()), "www.example.com", 0).unhealthy());
    }

    @Test
    void homepageTimeoutIsMarkedForReview() throws Exception {
        HttpClient client = mock(HttpClient.class);
        when(client.send(any(), any())).thenThrow(new HttpTimeoutException("timeout"));

        var result = check(client, "www.example.com", 0);

        assertEquals(SiteHealthCheckService.CheckState.REVIEW, result.state());
        assertEquals("响应超时", result.reason());
    }

    private static SiteHealthCheckService.CheckResult check(HttpClient client, String domain, int minimumBodyLength) {
        SiteHealthCheckService service = new SiteHealthCheckService(null, null, null, null, null, null, null);
        return service.executeCheck(client, domain,
                SiteHealthCheckService.Strategy.from(Map.of("minimumBodyLength", minimumBodyLength)));
    }

    private static HttpClient homepage(int status, String body, Map<String, List<String>> headers)
            throws Exception {
        HttpClient client = mock(HttpClient.class);
        HttpResponse<Object> response = response(URI.create("https://www.example.com"), status, body, headers);
        when(client.send(any(), any())).thenReturn(response);
        return client;
    }

    @SuppressWarnings("unchecked")
    private static HttpResponse<Object> response(URI uri, int status, Object body,
                                                 Map<String, List<String>> headers) {
        HttpResponse<Object> response = mock(HttpResponse.class);
        when(response.uri()).thenReturn(uri);
        when(response.statusCode()).thenReturn(status);
        when(response.body()).thenReturn(body);
        when(response.headers()).thenReturn(HttpHeaders.of(headers, (name, value) -> true));
        return response;
    }

    @Test
    void triggerCreatesOnlyManualTask() {
        TaskHistoryService historyService = mock(TaskHistoryService.class);
        TaskExecutor executor = mock(TaskExecutor.class);
        SiteHealthCheckService service = new SiteHealthCheckService(
                mock(SiteHealthMapper.class), historyService, mock(CrawlerConfigService.class),
                mock(SysNotificationService.class), executor, mock(DataScopeService.class), mock(SiteQualityRunner.class));

        service.trigger();

        ArgumentCaptor<TaskHistory> savedTask = ArgumentCaptor.forClass(TaskHistory.class);
        verify(historyService).save(savedTask.capture());
        assertEquals("site_health", savedTask.getValue().getType());
        assertEquals("manual", savedTask.getValue().getTriggerType());
        verify(executor).execute(any());
    }

    @Test
    void normalizesConfiguredDomainsWithoutAcceptingPathsOrInvalidHosts() {
        assertEquals("example.com", SiteHealthCheckService.normalizeDomain(" HTTPS://Example.COM/shop "));
        assertEquals("www.example.com", SiteHealthCheckService.normalizeDomain("www.example.com"));
        assertThrows(IllegalArgumentException.class,
                () -> SiteHealthCheckService.normalizeDomain("http://localhost/admin"));
        assertThrows(IllegalArgumentException.class,
                () -> SiteHealthCheckService.normalizeDomain("not a domain"));
    }

    @Test
    void qualityExceptionLeavesHealthRowsProgressAndAlertInputsIntact() throws Exception {
        var mapper = mock(SiteHealthMapper.class);
        var history = mock(TaskHistoryService.class);
        var notifications = mock(SysNotificationService.class);
        var service = new SiteHealthCheckService(mapper, history, null, notifications, null, null, null);
        var config = mock(CrawlerConfigService.class);
        when(config.getSiteQualityStrategy()).thenReturn(Map.of("enabled", true, "allSites", true));
        var qualityStorage = mock(SiteQualityStore.class);
        var analyzer = mock(SiteQualityAnalyzer.class);
        when(analyzer.analyze(anyString(), anyBoolean(), isNull(), any(), anyString()))
                .thenThrow(new IllegalStateException("injected quality failure"));
        var runner = new SiteQualityRunner(config, qualityStorage, analyzer);
        var run = runner.begin("test-task");
        var http = homepage(500, "server error", Map.of());
        var target = SiteHealthCheckService.Target.from(Map.of("id", 42L, "site_domain", "www.example.com"));
        var strategy = SiteHealthCheckService.Strategy.from(Map.of("maxRetries", 1, "sameServerDelaySeconds", 0));
        var results = new ArrayList<SiteHealthCheckService.CheckResult>();
        Class<?> type = Class.forName(SiteHealthCheckService.class.getName() + "$BatchProgress");
        var ctor = type.getDeclaredConstructor(SiteHealthCheckService.class, String.class, int.class);
        ctor.setAccessible(true);
        var method = SiteHealthCheckService.class.getDeclaredMethod("checkServer", HttpClient.class, String.class,
                List.class, SiteHealthCheckService.Strategy.class, type, LongAdder.class, LongAdder.class, List.class, SiteQualityRunner.Run.class);
        method.setAccessible(true);
        method.invoke(service, http, "test-task", List.of(target), strategy, ctor.newInstance(service, "test-task", 1),
                new LongAdder(), new LongAdder(), results, run);
        run.finish();
        runner.stopParsers();
        verify(qualityStorage).saveBatch(org.mockito.ArgumentMatchers.argThat(attempts -> attempts.size() == 1
                && "PARSE_ERROR".equals(attempts.get(0).reason()) && attempts.get(0).analysis() == null));
        verify(http, times(1)).send(any(), any());
        verify(mapper).upsert(eq("www.example.com"), eq("UNHEALTHY"), eq("异常响应(500)"), eq(500), any(), any(), any(), any(), any(),
                org.mockito.ArgumentMatchers.anyLong(), any());
        verify(history).progress("test-task", 99, "已检查 1/1 个站点");
        assertTrue(results.get(0).unhealthy());
        var summary = SiteHealthCheckService.class.getDeclaredMethod("sendSummary", List.class, long.class, long.class,
                long.class, SiteHealthCheckService.Strategy.class);
        summary.setAccessible(true);
        summary.invoke(service, results, 1L, 0L, 1000L, strategy);
        verify(notifications).sendToEnabled(eq(com.cyberflow.admin.system.notification.NotificationPlatform.FEISHU),
                eq("CyberFlow 站点异常汇总"), org.mockito.ArgumentMatchers.contains("异常：1"));
    }

    @Test
    void healthStatusUpsertClosesValuesClauseBeforeDuplicateKeyUpdate() throws Exception {
        Method method = SiteHealthMapper.class.getMethod("upsert", String.class, String.class, String.class,
                Integer.class, String.class, String.class, String.class, String.class, String.class,
                long.class, java.time.LocalDateTime.class);
        String sql = String.join(" ", method.getAnnotation(Insert.class).value()).replaceAll("\\s+", " ");

        assertTrue(sql.contains("#{checkedAt} ) ON DUPLICATE KEY UPDATE"));
        assertFalse(sql.contains("#{checkedAt} ON DUPLICATE KEY UPDATE"));
        assertFalse(sql.contains("VALUES(status)"));
    }

    @Test
    void healthListMapsDisplayFieldsAndEnforcesOwnerScope() throws Exception {
        Method method = SiteHealthMapper.class.getMethod("list", String.class, String.class, String.class,
                String.class, String.class, String.class, int.class, int.class);
        String sql = String.join(" ", method.getAnnotation(Select.class).value()).replaceAll("\\s+", " ");

        assertTrue(sql.contains("site_domain AS siteDomain"));
        assertTrue(sql.contains("consecutive_failures AS consecutiveFailures"));
        assertTrue(sql.contains("admin_name=#{adminName}"));
        assertTrue(sql.contains("FIND_IN_SET(admin_name,#{ownerName})"));
        assertTrue(sql.contains("reason=#{reason}"));
        assertTrue(sql.contains("reason LIKE"));
    }

    @Test
    void resultFilterAppliesToListCountAndSummaryWithoutBypassingOwnerScope() throws Exception {
        Method[] methods = {
                SiteHealthMapper.class.getMethod("count", String.class, String.class, String.class,
                        String.class, String.class, String.class),
                SiteHealthMapper.class.getMethod("list", String.class, String.class, String.class,
                        String.class, String.class, String.class, int.class, int.class),
                SiteHealthMapper.class.getMethod("summary", String.class, String.class, String.class,
                        String.class, String.class, String.class),
                SiteHealthMapper.class.getMethod("listReasons", String.class)
        };
        for (Method method : methods) {
            String sql = String.join(" ", method.getAnnotation(Select.class).value());
            assertTrue(sql.contains("FIND_IN_SET(admin_name,#{ownerName})"), method.getName());
            if (!method.getName().equals("listReasons")) {
                assertTrue(sql.contains("reason=#{reason}"), method.getName());
            }
        }
    }
}
