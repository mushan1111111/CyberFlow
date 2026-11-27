package com.cyberflow.admin.dashboard.service;

import com.cyberflow.admin.crawler.messaging.TaskMessagePublisher;
import com.cyberflow.admin.dashboard.mapper.SiteIndexingHistoryMapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

@Slf4j
@Service
@RequiredArgsConstructor
public class SiteBehaviorService {
    private static final String RUNS = """
        SELECT t.task_id, t.status, t.progress, t.progress_message, t.error_msg, t.finished_at, r.start_date, r.end_date
        FROM site_behavior_report r JOIN task_history t ON t.task_id=r.task_id
        WHERE t.type='site_behavior'
        """;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final TaskMessagePublisher publisher;
    private final ObjectMapper json;

    public String run(LocalDate start, LocalDate end, String operator) {
        if (start == null || end == null || end.isBefore(start) || start.getYear() < 1000 || end.getYear() > 9998) {
            throw new IllegalArgumentException("请选择有效的开始和结束日期");
        }
        String taskId = publisher.createTaskId();
        transaction.executeWithoutResult(status -> {
            jdbc.update("""
                INSERT INTO task_history (task_id, type, trigger_type, triggered_by, status, progress_message)
                VALUES (?, 'site_behavior', 'manual', ?, 'PENDING', '等待读取 LogPilot 压缩日报')
                """, taskId, operator);
            jdbc.update("INSERT INTO site_behavior_report (task_id, start_date, end_date) VALUES (?, ?, ?)",
                    taskId, start, end);
        });
        try {
            publisher.publishSiteBehavior(taskId);
        } catch (RuntimeException error) {
            log.error("Failed to dispatch site behavior task {}", taskId, error);
            jdbc.update("""
                UPDATE task_history SET status='FAILED', error_msg='任务下发失败，请重试', finished_at=NOW()
                WHERE task_id=? AND status='PENDING'
                """, taskId);
            throw new IllegalStateException("行为分析任务下发失败，请重试");
        }
        return taskId;
    }

    public State state() {
        var current = latest(false);
        var completed = current != null && "SUCCESS".equals(current.status()) ? current : latest(true);
        return new State("logpilot", current, completed);
    }

    private Run latest(boolean completed) {
        String sql = RUNS + (completed ? " AND t.status='SUCCESS' AND r.report_json IS NOT NULL" : "")
                + " ORDER BY t.id DESC LIMIT 1";
        return jdbc.query(sql, (rs, row) -> new Run(rs.getString("task_id"), rs.getString("status"),
                rs.getInt("progress"), rs.getString("progress_message"), rs.getString("error_msg"),
                rs.getObject("start_date", LocalDate.class), rs.getObject("end_date", LocalDate.class),
                rs.getObject("finished_at", LocalDateTime.class))).stream().findFirst().orElse(null);
    }

    public Optional<Report> report(String taskId) {
        return jdbc.query("""
                SELECT r.start_date, r.end_date, r.report_json FROM site_behavior_report r
                JOIN task_history t ON t.task_id=r.task_id
                WHERE r.task_id=? AND t.type='site_behavior' AND t.status='SUCCESS' AND r.report_json IS NOT NULL
                """, (rs, row) -> {
            LocalDate start = rs.getObject("start_date", LocalDate.class);
            LocalDate end = rs.getObject("end_date", LocalDate.class);
            JsonNode content = readReport(rs.getString("report_json"));
            enrichSites(content, start, end);
            return new Report(taskId, start, end, content);
        }, taskId).stream().findFirst();
    }

    /** Attach ownership, theme, indexing snapshot and database orders to every site row. */
    private void enrichSites(JsonNode content, LocalDate start, LocalDate end) {
        if (!(content instanceof ObjectNode report)) {
            return;
        }
        if (!(report.get("sites") instanceof ArrayNode sites)) {
            return;
        }
        Map<String, SiteMeta> metadata = loadSiteMetadata();
        Map<String, IndexMeta> indexes = loadLatestIndex();
        Map<String, Integer> orders = loadOrderCounts(start, end);
        Set<String> seen = new HashSet<>();
        for (JsonNode node : sites) {
            if (!(node instanceof ObjectNode site)) {
                continue;
            }
            String domain = normalizeDomain(site.path("domain").asText(""));
            seen.add(domain);
            applyDetails(site, domain, metadata, indexes);
            site.put("orderCount", orders.getOrDefault(domain, 0));
        }
        // Orders for sites missing from the daily report still belong to the date; list them so the comparison is complete.
        for (Map.Entry<String, Integer> entry : orders.entrySet()) {
            if (entry.getValue() <= 0 || seen.contains(entry.getKey())) {
                continue;
            }
            ObjectNode site = sites.addObject();
            site.put("domain", entry.getKey());
            site.putNull("machine");
            site.put("requests", 0);
            site.put("botRequests", 0);
            site.put("cartRequests", 0);
            site.put("checkoutRequests", 0);
            site.put("orderCompletedRequests", 0);
            applyDetails(site, entry.getKey(), metadata, indexes);
            site.put("orderCount", entry.getValue());
            site.put("logCovered", false);
        }
    }

    private static void applyDetails(ObjectNode site, String domain, Map<String, SiteMeta> metadata,
                                     Map<String, IndexMeta> indexes) {
        SiteMeta meta = metadata.get(domain);
        putText(site, "adminName", meta == null ? null : meta.adminName());
        putText(site, "builderUsername", meta == null ? null : meta.builderUsername());
        putText(site, "userGroup", meta == null ? null : meta.userGroup());
        putText(site, "themeName", meta == null ? null : meta.themeName());
        IndexMeta index = indexes.get(domain);
        if (index == null) {
            site.putNull("indexCount");
            site.putNull("indexedAt");
        } else {
            site.put("indexCount", index.indexCount());
            site.put("indexedAt", index.indexedAt().toString());
        }
    }

    private Map<String, SiteMeta> loadSiteMetadata() {
        Map<String, SiteMeta> metadata = new HashMap<>();
        RowCallbackHandler active = rs -> metadata.putIfAbsent(normalizeDomain(rs.getString("site_domain")),
                new SiteMeta(rs.getString("admin_name"), rs.getString("builder_username"),
                        rs.getString("user_group"), rs.getString("theme_name")));
        jdbc.query("SELECT site_domain, admin_name, builder_username, user_group, theme_name FROM site_info", active);
        // Retired sites keep their last ownership/default theme and should still be attributable in old reports.
        jdbc.query("SELECT site_domain, admin_name, NULL AS builder_username, user_group, theme_name FROM retired_site_info",
                rs -> {
                    metadata.putIfAbsent(normalizeDomain(rs.getString("site_domain")),
                            new SiteMeta(rs.getString("admin_name"), rs.getString("builder_username"),
                                    rs.getString("user_group"), rs.getString("theme_name")));
                });
        return metadata;
    }

    private Map<String, IndexMeta> loadLatestIndex() {
        Map<String, IndexMeta> indexes = new HashMap<>();
        jdbc.query(SiteIndexingHistoryMapper.LATEST_INDEX_CTE
                        + "SELECT normalized_domain, index_count, DATE(recorded_at) AS indexed_at FROM latest_index",
                rs -> {
                    indexes.putIfAbsent(rs.getString("normalized_domain"),
                            new IndexMeta(rs.getObject("indexed_at", LocalDate.class), rs.getInt("index_count")));
                });
        return indexes;
    }

    private Map<String, Integer> loadOrderCounts(LocalDate start, LocalDate end) {
        Map<String, Integer> counts = new HashMap<>();
        jdbc.query("""
                SELECT LOWER(TRIM(product_host)) AS domain, COUNT(*) AS order_count
                FROM orders
                WHERE create_time >= ? AND create_time < ?
                  AND TRIM(COALESCE(product_host, '')) <> ''
                GROUP BY LOWER(TRIM(product_host))
                """, rs -> {
            counts.merge(normalizeDomain(rs.getString("domain")), rs.getInt("order_count"), Integer::sum);
        }, start.atStartOfDay(), end.plusDays(1).atStartOfDay());
        return counts;
    }

    static String normalizeDomain(String value) {
        String domain = value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
        return domain.startsWith("www.") ? domain.substring(4) : domain;
    }

    private static void putText(ObjectNode node, String field, String value) {
        if (value == null || value.isBlank()) {
            node.putNull(field);
        } else {
            node.put(field, value.trim());
        }
    }

    private record SiteMeta(String adminName, String builderUsername, String userGroup, String themeName) {}

    private record IndexMeta(LocalDate indexedAt, int indexCount) {}

    private JsonNode readReport(String content) {
        try {
            return json.readTree(content);
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("行为分析报告内容无法读取", error);
        }
    }

    public record State(String source, Run current, Run completed) {}
    public record Run(String taskId, String status, int progress, String progressMessage, String error,
                      LocalDate startDate, LocalDate endDate, LocalDateTime finishedAt) {}
    public record Report(String taskId, LocalDate startDate, LocalDate endDate, JsonNode data) {}
}
