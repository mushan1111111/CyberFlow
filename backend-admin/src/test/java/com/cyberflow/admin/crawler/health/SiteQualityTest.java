package com.cyberflow.admin.crawler.health;

import com.cyberflow.admin.crawler.config.service.CrawlerConfigService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.LongAdder;

import static com.cyberflow.admin.crawler.health.SiteQuality.*;
import static com.cyberflow.admin.crawler.health.SiteQualityStore.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SiteQualityTest {
    private final SiteQualityAnalyzer analyzer = new SiteQualityAnalyzer(new ObjectMapper());

    @Test
    void extractsStaticSignalsWithoutTreatingAnotherCrawlerAsGooglebot() {
        String html = """
                <html><head><title>店铺</title><link rel="canonical" href="/" />
                <link rel="canonical" href="https://example.test:443/#top" /></head>
                <body><h1 style="display: none">Hidden</h1><main>短正文</main></body></html>
                """;
        var result = analyzer.analyze("example.test", true, null,
                home(html, Map.of("X-Robots-Tag", List.of("otherbot: noindex, nofollow", "max-snippet:42")), 200), "正常");
        assertEquals(Outcome.SUCCESS, result.outcome());
        assertEquals(List.of("Q-004", "Q-011", "Q-012"), result.analysis().issues().stream().map(Issue::code).toList());
    }

    @Test
    void distinguishesNoindexReviewFromRequestedIndexing() {
        String html = "<title>店铺</title><meta name=description content=shop><h1>商店</h1>";
        var received = home(html, Map.of("X-Robots-Tag", List.of("googlebot: none")), 200);
        assertEquals(Status.REVIEW, analyzer.analyze("example.test", false, null, received, "正常").analysis().status(java.util.Set.of()));
        assertEquals(Status.CRITICAL, analyzer.analyze("example.test", true, null, received, "正常").analysis().status(java.util.Set.of()));
    }

    @Test
    void mergesStaleIdentityLinksIntoTheExistingCrossDomainCanonical() {
        String html = """
                <html><head><title>首页魔术用品</title><meta name=description content=Shop>
                <link rel=canonical href="https://www.old.test/">
                <meta property="og:url" content="https://old.test/?private=value">
                <script type="application/ld+json">
                {"@graph":[
                    {"@type":"Organization","url":"https://old.test/","@id":"https://old.test/#organization"},
                    {"@type":"WebSite","url":"https://old.test/","@id":"https://old.test/#website","publisher":{"@id":"https://old.test/#organization"}},
                    {"@type":"BreadcrumbList","itemListElement":[{"name":"Home","item":"https://old.test/"}]}
                ]}
                </script></head><body><h1>商店</h1></body></html>
                """;
        var issues = analyzer.analyze("example.test", true, null, home(html, Map.of(), 200), "正常").analysis().issues();
        assertEquals(List.of("Q-008"), issues.stream().map(Issue::code).toList());
        var evidence = issues.get(0).evidence();
        assertEquals("https://www.old.test/", evidence.get("canonical"));
        assertEquals("https://old.test/", evidence.get("openGraphUrl"));
        assertEquals("https://old.test/", evidence.get("websiteId"));
        assertEquals("https://old.test/", evidence.get("organizationUrl"));
        assertEquals("https://old.test/", evidence.get("breadcrumbHome"));
    }

    @Test
    void findsStaleIdentityWithCorrectCanonicalAndIgnoresThirdPartyEntitiesAndMalformedJson() {
        String html = """
                <html><head><title>商店</title><meta name=description content=Shop>
                <link rel=canonical href="https://example.test/">
                <meta property="og:url" content="https://example.test/">
                <script type="application/ld+json">{broken json</script>
                <script type="application/ld+json">
                [{"@type":["https://schema.org/WebSite"],"url":"https://old.test/","sameAs":["https://social.test/store"]},
                 {"@type":"Organization","@id":"https://supplier.test/#organization","url":"https://supplier.test/"}]
                </script></head><body><h1>商店</h1></body></html>
                """;
        var result = analyzer.analyze("example.test", true, null, home(html, Map.of(), 200), "正常");
        assertEquals(Outcome.SUCCESS, result.outcome());
        assertEquals(List.of("Q-014"), result.analysis().issues().stream().map(Issue::code).toList());
        assertEquals(Map.of("websiteUrl", "https://old.test/", "finalHost", "example.test"), result.analysis().issues().get(0).evidence());
    }

    @Test
    void unmatchedIdentityAndExcessiveTitleRemainSeparateAndTitleIsAHint() {
        String template = """
                <title>%s</title><meta name=description content=Shop>
                <link rel=canonical href="https://canonical.test/">
                <meta property="og:url" content="https://identity.test/">
                <h1>商店</h1>
                """;
        var boundary = analyzer.analyze("example.test", true, null, home(template.formatted("🃏".repeat(120)), Map.of(), 200), "正常");
        assertEquals(List.of("Q-008", "Q-014"), boundary.analysis().issues().stream().map(Issue::code).toList());
        var longTitle = analyzer.analyze("example.test", true, null, home(template.formatted("🃏".repeat(250)), Map.of(), 200), "正常");
        var hint = longTitle.analysis().issues().stream().filter(issue -> "Q-015".equals(issue.code())).findFirst().orElseThrow();
        assertEquals(Severity.HINT, hint.severity());
        assertEquals("250", hint.evidence().get("titleLength"));
        String displayedTitle = hint.evidence().get("title");
        assertEquals(200, displayedTitle.codePointCount(0, displayedTitle.length()));
        assertEquals(Status.CLEAN, longTitle.analysis().status(java.util.Set.of("Q-008", "Q-014")));
    }

    @Test
    void coverageFailuresHaveReasonsAndNoAnalysis() {
        var blocked = analyzer.analyze("example.test", true, null, home("challenge", Map.of(), 429), "探测请求受限");
        assertEquals("RATE_LIMITED", blocked.reason());
        assertNull(blocked.analysis());
        var large = analyzer.analyze("example.test", true, null,
                home("界".repeat(MAX_HTML_BYTES / 3 + 1), Map.of(), 200), "正常");
        assertEquals("HTML_TOO_LARGE", large.reason());
        assertNull(large.analysis());
    }

    @Test
    void latestFailureUsesAttemptStatusAndRetainsLastValidEvidence() {
        var at = LocalDateTime.of(2026, 11, 23, 8, 0);
        var analysis = new Analysis("ANALYZED", null, List.of(new Issue("Q-001", Severity.CRITICAL, "检查指令", Map.of("meta", "noindex"), false)));
        var valid = new Snapshot("good", at, VERSION, analysis);
        var failed = new AttemptView("limited", at.plusHours(1), VERSION, Outcome.SKIPPED, "RATE_LIMITED", null);
        var row = SiteQualityService.row(new Asset(42, "example.test", "owner", "A", failed, valid), List.of(), at.plusHours(1));
        assertEquals(Status.REVIEW, row.status());
        assertEquals(valid, row.lastValid());
        assertEquals("noindex", row.issues().get(0).issue().evidence().get("meta"));
        assertEquals(0, row.criticalCount());
    }

    @Test
    void activeConfirmationsSuppressCountsUntilTheExpiryInstant() {
        var at = LocalDateTime.of(2026, 11, 23, 8, 0);
        var analysis = new Analysis("ANALYZED", null, List.of(new Issue("Q-001", Severity.CRITICAL, "检查指令", Map.of(), false)));
        var asset = new Asset(42, "example.test", "owner", "A", new AttemptView("a", at, VERSION, Outcome.SUCCESS, null, null),
                new Snapshot("a", at, VERSION, analysis));
        var confirmation = new Confirmation(42, "Q-001", "INTENTIONAL", null, 1L, at, at.plusDays(1), null);
        assertEquals(Status.CLEAN, SiteQualityService.row(asset, List.of(confirmation), at).status());
        assertEquals(Status.CRITICAL, SiteQualityService.row(asset, List.of(confirmation), at.plusDays(1)).status());
        assertEquals("\"'=1+2\"", SiteQualityController.csvCell("=1+2"));
    }

    @Test
    void reopensAnApprovedAliasWhenItsConfirmationExpires() {
        var received = home("<title>店铺</title><meta name=description content=shop><h1>商店</h1>", Map.of(), 200);
        assertEquals("CROSS_DOMAIN_REDIRECT", analyzer.analyze("original.test", true, null, received, "正常").reason());
        var result = analyzer.analyze("original.test", true, "example.test", received, "正常");
        var at = LocalDateTime.of(2026, 11, 23, 8, 0);
        var asset = new Asset(42, "original.test", "owner", "A", new AttemptView("alias", at, VERSION, Outcome.SUCCESS, null, null),
                new Snapshot("alias", at, VERSION, result.analysis()));
        var confirmation = new Confirmation(42, "Q-013", "INTENTIONAL", "example.test", 1L, at, at.plusDays(1), null);
        assertEquals(Status.CLEAN, SiteQualityService.row(asset, List.of(confirmation), at).status());
        assertEquals(Status.REVIEW, SiteQualityService.row(asset, List.of(confirmation), at.plusDays(1)).status());
    }

    @Test
    void independentSettingCanStopTheCurrentPilotWithoutChangingItsTargetList() {
        var config = mock(CrawlerConfigService.class);
        var store = mock(SiteQualityStore.class);
        var runner = new SiteQualityRunner(config, store, analyzer);
        when(config.getSiteQualityStrategy()).thenReturn(Map.of());
        assertNull(runner.begin("disabled"));
        verifyNoInteractions(store);
        when(config.getSiteQualityStrategy()).thenReturn(Map.of("enabled", true, "domains", List.of("example.test")));
        var run = runner.begin("pilot");
        var site = SiteHealthCheckService.Target.from(Map.of("id", 1L, "site_domain", "example.test"));
        var otherSite = SiteHealthCheckService.Target.from(Map.of("id", 2L, "site_domain", "other.test"));
        assertTrue(run.includes(site));
        assertFalse(run.includes(otherSite));
        runner.update(new SiteQualityRunner.Settings(false, false, List.of("example.test")));
        assertFalse(run.includes(site));
        runner.stopParsers();
    }

    @Test
    void homepageCaptureCountsSourceBytesAndPreservesTheDecodedText() {
        String text = "CyberFlow 商城";
        byte[] source = text.getBytes(StandardCharsets.UTF_8);
        LongAdder bytes = new LongAdder();
        var info = mock(HttpResponse.ResponseInfo.class);
        when(info.headers()).thenReturn(HttpHeaders.of(Map.of("content-type", List.of("text/html; charset=UTF-8")), (key, value) -> true));
        when(info.version()).thenReturn(HttpClient.Version.HTTP_1_1);
        var subscriber = SiteQualityProbe.countBytes(bytes).apply(info);
        subscriber.onSubscribe(mock(Flow.Subscription.class));
        subscriber.onNext(List.of(ByteBuffer.wrap(source)));
        subscriber.onComplete();
        assertEquals(source.length, bytes.sum());
        assertEquals(text, subscriber.getBody().toCompletableFuture().join());
    }

    @Test
    void stopsQualityWritesAfterAStorageFailureInsteadOfHoldingUpHealthCompletion() {
        var config = mock(CrawlerConfigService.class);
        when(config.getSiteQualityStrategy()).thenReturn(Map.of("enabled", true, "allSites", true));
        var store = mock(SiteQualityStore.class);
        doThrow(new IllegalStateException("injected storage failure")).when(store).saveBatch(anyList());
        var runner = new SiteQualityRunner(config, store, analyzer);
        var run = runner.begin("storage-failure");
        try {
            for (long id = 1; id <= 51; id++) {
                var site = SiteHealthCheckService.Target.from(Map.of("id", id, "site_domain", "example.test"));
                run.inspect(site, null, "响应超时");
            }
            assertDoesNotThrow(run::finish);
            verify(store, times(1)).saveBatch(anyList());
            verify(store, never()).pruneOrphans();
        } finally {
            runner.stopParsers();
        }
    }

    private static Homepage home(String text, Map<String, List<String>> headers, int status) {
        var all = new java.util.HashMap<>(headers);
        all.put("content-type", List.of("text/html; charset=utf-8"));
        return new Homepage(URI.create("https://example.test/"), status, HttpHeaders.of(all, (key, value) -> true),
                text.getBytes(StandardCharsets.UTF_8).length, text);
    }
}
