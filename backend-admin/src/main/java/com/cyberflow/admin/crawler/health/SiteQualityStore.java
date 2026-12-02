package com.cyberflow.admin.crawler.health;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static com.cyberflow.admin.crawler.health.SiteQuality.*;

@Repository
class SiteQualityStore {
    private static final TypeReference<List<Issue>> ISSUES = new TypeReference<>() {};
    private static final String ASSET_MATCH = "q.site_id=s.id AND BINARY q.checked_domain=BINARY s.site_domain";
    private static final String ASSET_FILTERS = """
            ((:userGroup IS NULL OR s.user_group=:userGroup)
             AND (:adminName IS NULL OR s.admin_name=:adminName)
             AND (:keyword IS NULL OR s.site_domain LIKE CONCAT('%', :keyword, '%')))
            """;
    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate named;
    private final ObjectMapper json;

    SiteQualityStore(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.named = new NamedParameterJdbcTemplate(jdbc);
        this.json = json;
    }

    record AttemptView(String taskId, LocalDateTime time, String ruleVersion, Outcome outcome, String reason, Issue issue) {}
    record Snapshot(String taskId, LocalDateTime time, String ruleVersion, Analysis analysis) {}
    record Asset(long siteId, String domain, String owner, String group, AttemptView attempt, Snapshot valid) {}
    record AssetMatch(Asset asset, boolean matchesFilters) {}
    record Confirmation(long siteId, String code, String type, String subjectHost, long confirmedBy,
                        LocalDateTime confirmedAt, LocalDateTime expiresAt, String note) {
        boolean active(LocalDateTime time) { return !time.isBefore(confirmedAt) && time.isBefore(expiresAt); }
    }
    record IndexSnapshot(String source, LocalDateTime recordedAt, int indexedPages) {}
    private record Stamp(String domain, String attemptTask, LocalDateTime attemptTime,
                         String validTask, LocalDateTime validTime) {}

    List<Asset> assets(String owner, String userGroup, String adminName, String keyword, Long siteId) {
        return queryAssets(owner, userGroup, adminName, keyword, siteId, false).stream().map(AssetMatch::asset).toList();
    }

    List<AssetMatch> assetsWithOptions(String owner, String userGroup, String adminName, String keyword) {
        return queryAssets(owner, userGroup, adminName, keyword, null, true);
    }

    private List<AssetMatch> queryAssets(String owner, String userGroup, String adminName, String keyword,
                                         Long siteId, boolean includeOptions) {
        return named.query("""
                SELECT s.id, s.site_domain, s.admin_name, s.user_group,
                       q.last_attempt_task_id, q.last_attempt_at, q.last_attempt_rule_version,
                       q.last_attempt_result, q.last_attempt_reason, q.last_attempt_issue,
                       q.last_valid_task_id, q.last_valid_at, q.last_valid_rule_version,
                       q.last_valid_coverage, q.last_valid_review_reason, q.last_valid_issues,
                       %s AS matches_filters
                FROM site_info s LEFT JOIN site_quality_latest q ON %s
                WHERE TRIM(s.site_domain)<>''
                  AND (:owner IS NULL OR BINARY s.admin_name=BINARY :owner)
                  AND (:siteId IS NULL OR s.id=:siteId)
                  %s
                ORDER BY s.site_domain, s.id
                """.formatted(includeOptions ? ASSET_FILTERS : "TRUE", ASSET_MATCH,
                        includeOptions ? "" : "AND " + ASSET_FILTERS), new MapSqlParameterSource().addValue("owner", owner)
                .addValue("userGroup", userGroup).addValue("adminName", adminName)
                .addValue("keyword", keyword).addValue("siteId", siteId), (rs, row) -> {
            String attempt = rs.getString("last_attempt_task_id");
            String valid = rs.getString("last_valid_task_id");
            var asset = new Asset(rs.getLong("id"), rs.getString("site_domain"), rs.getString("admin_name"), rs.getString("user_group"),
                    attempt == null ? null : new AttemptView(attempt, time(rs, "last_attempt_at"), rs.getString("last_attempt_rule_version"),
                            Outcome.valueOf(rs.getString("last_attempt_result")), rs.getString("last_attempt_reason"), decodeIssue(rs.getString("last_attempt_issue"))),
                    valid == null ? null : new Snapshot(valid, time(rs, "last_valid_at"), rs.getString("last_valid_rule_version"),
                            new Analysis(rs.getString("last_valid_coverage"), rs.getString("last_valid_review_reason"), decode(rs.getString("last_valid_issues")))));
            return new AssetMatch(asset, rs.getBoolean("matches_filters"));
        });
    }

    List<Confirmation> confirmations(String owner, Long siteId) {
        return named.query("""
                SELECT c.site_id, c.rule_code, c.confirmation_type, c.subject_host, c.confirmed_by,
                       c.confirmed_at, c.expires_at, c.note
                FROM site_quality_confirmation c JOIN site_quality_latest q ON q.site_id=c.site_id
                  AND q.checked_domain=c.checked_domain
                JOIN site_info s ON %s
                WHERE (:owner IS NULL OR BINARY s.admin_name=BINARY :owner) AND (:siteId IS NULL OR s.id=:siteId)
                """.formatted(ASSET_MATCH), new MapSqlParameterSource().addValue("owner", owner).addValue("siteId", siteId),
                (rs, row) -> new Confirmation(rs.getLong("site_id"), rs.getString("rule_code"), rs.getString("confirmation_type"),
                        rs.getString("subject_host"), rs.getLong("confirmed_by"), time(rs, "confirmed_at"), time(rs, "expires_at"), rs.getString("note")));
    }

    Map<Long, List<Snapshot>> snapshots(List<Long> sites) {
        if (sites.isEmpty()) return Map.of();
        Map<Long, List<Snapshot>> result = new HashMap<>();
        named.query("""
                SELECT h.site_id,h.task_id,h.checked_at,h.rule_version,h.coverage,h.review_reason,h.issues
                FROM site_quality_snapshot h JOIN site_info s ON s.id=h.site_id AND BINARY s.site_domain=BINARY h.checked_domain
                WHERE h.site_id IN (:sites) ORDER BY h.checked_at DESC,h.task_id DESC
                """, Map.of("sites", sites), (org.springframework.jdbc.core.RowCallbackHandler) rs -> {
            var snapshots = result.computeIfAbsent(rs.getLong("site_id"), ignored -> new ArrayList<>());
            if (snapshots.size() < 3) snapshots.add(new Snapshot(rs.getString("task_id"), time(rs, "checked_at"), rs.getString("rule_version"),
                    new Analysis(rs.getString("coverage"), rs.getString("review_reason"), decode(rs.getString("issues")))));
        });
        return result;
    }

    Map<Long, IndexSnapshot> indexing(List<Long> sites) {
        if (sites.isEmpty()) return Map.of();
        Map<Long, IndexSnapshot> result = new HashMap<>();
        named.query("""
                SELECT s.id, h.recorded_at, h.index_count FROM site_info s
                JOIN site_indexing_history h ON h.id=(SELECT i.id FROM site_indexing_history i
                    WHERE i.site_domain IN (s.site_domain, TRIM(LEADING 'www.' FROM s.site_domain),
                        CONCAT('www.', TRIM(LEADING 'www.' FROM s.site_domain)))
                    ORDER BY i.recorded_at DESC, i.id DESC LIMIT 1)
                WHERE s.id IN (:sites)
                """, Map.of("sites", sites), (org.springframework.jdbc.core.RowCallbackHandler) rs -> result.put(rs.getLong("id"),
                new IndexSnapshot("CyberFlow 站点收录历史", time(rs, "recorded_at"), rs.getInt("index_count"))));
        return result;
    }

    @Transactional(timeout = 8)
    public void saveBatch(List<Attempt> attempts) {
        var ordered = attempts.stream().sorted(java.util.Comparator.comparingLong(Attempt::siteId)).toList();
        for (Attempt attempt : ordered) save(attempt);
    }

    private void save(Attempt attempt) {
        if (!lockAsset(attempt.siteId(), null).contains(attempt.domain())) return;
        Stamp stamp = jdbc.query("""
                SELECT checked_domain,last_attempt_task_id,last_attempt_at,last_valid_task_id,last_valid_at
                FROM site_quality_latest WHERE site_id=? FOR UPDATE
                """, (rs, row) -> new Stamp(rs.getString(1), rs.getString(2), time(rs, "last_attempt_at"),
                rs.getString(4), time(rs, "last_valid_at")), attempt.siteId()).stream().findFirst().orElse(null);
        if (stamp != null && !stamp.domain().equals(attempt.domain())) {
            jdbc.update("DELETE FROM site_quality_latest WHERE site_id=?", attempt.siteId());
            stamp = null;
        }
        String attemptIssue = attempt.issue() == null ? null : encode(attempt.issue());
        if (stamp == null) {
            jdbc.update("""
                    INSERT INTO site_quality_latest (site_id,checked_domain,last_attempt_task_id,last_attempt_rule_version,
                        last_attempt_at,last_attempt_result,last_attempt_reason,last_attempt_issue) VALUES (?,?,?,?,?,?,?,?)
                    """, attempt.siteId(), attempt.domain(), attempt.taskId(), VERSION, attempt.time(), attempt.outcome().name(), attempt.reason(), attemptIssue);
        } else if (newer(attempt, stamp.attemptTime(), stamp.attemptTask())) {
            jdbc.update("""
                    UPDATE site_quality_latest SET last_attempt_task_id=?,last_attempt_rule_version=?,last_attempt_at=?,
                        last_attempt_result=?,last_attempt_reason=?,last_attempt_issue=? WHERE site_id=?
                    """, attempt.taskId(), VERSION, attempt.time(), attempt.outcome().name(), attempt.reason(), attemptIssue, attempt.siteId());
        }
        if (attempt.analysis() == null) return;

        Analysis analysis = attempt.analysis();
        String issues = encode(analysis.issues());
        String grade = analysis.status(java.util.Set.of()).name();
        if (stamp == null || newer(attempt, stamp.validTime(), stamp.validTask())) {
            jdbc.update("""
                    UPDATE site_quality_latest SET last_valid_task_id=?,last_valid_at=?,last_valid_rule_version=?,
                        last_valid_grade=?,last_valid_coverage=?,last_valid_review_reason=?,last_valid_issues=? WHERE site_id=?
                    """, attempt.taskId(), attempt.time(), VERSION, grade, analysis.coverage(), analysis.reviewReason(), issues, attempt.siteId());
        }
        jdbc.update("""
                INSERT INTO site_quality_snapshot (site_id,checked_domain,task_id,checked_at,rule_version,grade,coverage,review_reason,issues)
                VALUES (?,?,?,?,?,?,?,?,?) ON DUPLICATE KEY UPDATE task_id=site_quality_snapshot.task_id
                """, attempt.siteId(), attempt.domain(), attempt.taskId(), attempt.time(), VERSION, grade, analysis.coverage(), analysis.reviewReason(), issues);
        var older = jdbc.queryForList("""
                SELECT task_id FROM site_quality_snapshot WHERE site_id=? ORDER BY checked_at DESC,task_id DESC
                LIMIT 18446744073709551615 OFFSET 3
                """, String.class, attempt.siteId());
        if (!older.isEmpty()) named.update("DELETE FROM site_quality_snapshot WHERE site_id=:siteId AND task_id IN (:tasks)",
                Map.of("siteId", attempt.siteId(), "tasks", older));
    }

    List<String> lockAsset(long siteId, String owner) {
        return jdbc.queryForList("SELECT site_domain FROM site_info WHERE id=? AND (? IS NULL OR BINARY admin_name=BINARY ?) FOR UPDATE",
                String.class, siteId, owner, owner);
    }

    void confirm(Asset asset, String rule, String type, String host, long userId, LocalDateTime now, LocalDateTime expiresAt, String note) {
        jdbc.update("""
                INSERT INTO site_quality_confirmation (site_id,checked_domain,rule_code,confirmation_type,subject_host,
                    confirmed_by,confirmed_at,expires_at,note) VALUES (?,?,?,?,?,?,?,?,?) AS pending
                ON DUPLICATE KEY UPDATE confirmation_type=pending.confirmation_type, subject_host=pending.subject_host,
                    confirmed_by=pending.confirmed_by, confirmed_at=pending.confirmed_at, expires_at=pending.expires_at, note=pending.note
                """, asset.siteId(), asset.domain(), rule, type, host, userId, now, expiresAt, note);
    }

    void revoke(long siteId, String domain, String rule) {
        jdbc.update("DELETE FROM site_quality_confirmation WHERE site_id=? AND checked_domain=? AND rule_code=?", siteId, domain, rule);
    }

    @Transactional(timeout = 8)
    public void pruneOrphans() {
        jdbc.update("DELETE q FROM site_quality_latest q LEFT JOIN site_info s ON " + ASSET_MATCH + " WHERE s.id IS NULL");
    }

    private static boolean newer(Attempt attempt, LocalDateTime time, String taskId) {
        return time == null || attempt.time().isAfter(time) || (attempt.time().equals(time) && attempt.taskId().compareTo(taskId) > 0);
    }

    private static LocalDateTime time(ResultSet rs, String field) throws SQLException {
        return rs.getObject(field, LocalDateTime.class);
    }

    private List<Issue> decode(String value) {
        try { return json.readValue(value, ISSUES); }
        catch (JsonProcessingException e) { throw new IllegalStateException("无法读取质量证据", e); }
    }

    private Issue decodeIssue(String value) {
        if (value == null) return null;
        try { return json.readValue(value, Issue.class); }
        catch (JsonProcessingException e) { throw new IllegalStateException("无法读取质量覆盖证据", e); }
    }

    String encode(Object value) {
        try { return json.writeValueAsString(value); }
        catch (JsonProcessingException e) { throw new IllegalStateException("无法序列化质量证据", e); }
    }
}
