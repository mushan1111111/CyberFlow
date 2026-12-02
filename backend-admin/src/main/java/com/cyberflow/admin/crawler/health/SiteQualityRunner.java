package com.cyberflow.admin.crawler.health;

import com.cyberflow.admin.crawler.config.service.CrawlerConfigService;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;

import static com.cyberflow.admin.crawler.health.SiteQuality.*;

@Slf4j
@Service
class SiteQualityRunner {
    public record Settings(boolean enabled, boolean allSites, List<String> domains) {}
    private static final int WORKERS = Math.min(8, Math.max(2, Runtime.getRuntime().availableProcessors()));
    private final ThreadPoolExecutor parsers = new ThreadPoolExecutor(WORKERS, WORKERS, 0, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(32), job -> {
        var thread = new Thread(job, "site-quality-parser");
        thread.setDaemon(true);
        return thread;
    });
    private final CrawlerConfigService config;
    private final SiteQualityStore store;
    private final SiteQualityAnalyzer analyzer;
    private volatile Settings activeSettings = new Settings(false, false, List.of());

    SiteQualityRunner(CrawlerConfigService config, SiteQualityStore store, SiteQualityAnalyzer analyzer) {
        this.config = config;
        this.store = store;
        this.analyzer = analyzer;
    }

    public synchronized Settings settings() {
        var values = config.getSiteQualityStrategy();
        Object configuredDomains = values.get("domains");
        List<String> domains = configuredDomains instanceof Collection<?> items ? items.stream().map(String::valueOf).toList() : List.of();
        return new Settings(Boolean.TRUE.equals(values.get("enabled")), Boolean.TRUE.equals(values.get("allSites")), domains);
    }

    public synchronized Settings update(Settings requested) {
        List<String> domains = requested.domains() == null ? List.of() : requested.domains().stream()
                .filter(Objects::nonNull).map(String::trim).filter(value -> !value.isEmpty())
                .map(SiteHealthCheckService::normalizeDomain).distinct().toList();
        if (requested.enabled() && !requested.allSites() && domains.isEmpty()) {
            throw new IllegalArgumentException("启用质量初筛时请指定试点域名或选择全部站点");
        }
        config.updateSiteQualityStrategy(requested.enabled(), requested.allSites(), domains);
        activeSettings = new Settings(requested.enabled(), requested.allSites(), domains);
        return activeSettings;
    }

    synchronized Run begin(String taskId) {
        try {
            activeSettings = settings();
            if (!activeSettings.enabled()) return null;
            LocalDateTime now = now();
            Map<Long, String> aliases = store.confirmations(null, null).stream()
                    .filter(value -> "Q-013".equals(value.code()) && "INTENTIONAL".equals(value.type())
                            && value.subjectHost() != null && value.active(now))
                    .collect(Collectors.toMap(SiteQualityStore.Confirmation::siteId, SiteQualityStore.Confirmation::subjectHost));
            return new Run(taskId, activeSettings, aliases);
        } catch (RuntimeException e) {
            log.warn("Unable to start site quality analysis for {}", taskId, e);
            return null;
        }
    }

    final class Run {
        private final String taskId;
        private final Settings settings;
        private final Set<String> domains;
        private final Map<Long, String> aliases;
        private final ConcurrentLinkedQueue<Attempt> attempts = new ConcurrentLinkedQueue<>();

        Run(String taskId, Settings settings, Map<Long, String> aliases) {
            this.taskId = taskId;
            this.settings = settings;
            this.domains = Set.copyOf(settings.domains());
            this.aliases = aliases;
        }

        boolean includes(SiteHealthCheckService.Target target) {
            return target.siteId() != null && activeSettings.equals(settings)
                    && (settings.allSites() || domains.contains(target.domain()));
        }

        void inspect(SiteHealthCheckService.Target target, Homepage home, String reason) {
            if (!includes(target)) return;
            LocalDateTime at = now();
            Finding finding = parse(target, home, reason, aliases.get(target.siteId()));
            attempts.add(new Attempt(target.siteId(), target.assetDomain(), taskId, at,
                    finding.outcome(), finding.reason(), finding.analysis(), finding.issue()));
        }

        void finish() {
            List<Attempt> results = List.copyOf(attempts);
            for (int index = 0; index < results.size(); index += 50) {
                try { store.saveBatch(results.subList(index, Math.min(index + 50, results.size()))); }
                catch (RuntimeException e) {
                    log.warn("Unable to store site quality batch for {} at {}", taskId, index, e);
                    return;
                }
            }
            if (!results.isEmpty()) {
                try { store.pruneOrphans(); }
                catch (RuntimeException e) { log.warn("Unable to prune orphaned site quality rows for {}", taskId, e); }
            }
        }
    }

    private Finding parse(SiteHealthCheckService.Target target, Homepage home, String reason, String alias) {
        Future<Finding> future;
        try { future = parsers.submit(() -> analyzer.analyze(target.domain(), target.indexRequested(), alias, home, reason)); }
        catch (RejectedExecutionException e) { return Finding.skipped("PARSER_BUSY"); }
        try {
            return future.get(PARSE_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            parsers.purge();
            return Finding.failed("PARSE_TIMEOUT");
        } catch (InterruptedException e) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            return Finding.failed("PARSE_INTERRUPTED");
        } catch (ExecutionException e) {
            log.debug("Site quality parser failed for {}", target.siteId(), e.getCause());
            return Finding.failed("PARSE_ERROR");
        }
    }

    static LocalDateTime now() { return LocalDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS); }

    @PreDestroy
    void stopParsers() { parsers.shutdownNow(); }
}
