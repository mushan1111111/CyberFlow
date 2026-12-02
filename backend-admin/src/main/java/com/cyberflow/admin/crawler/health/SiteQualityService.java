package com.cyberflow.admin.crawler.health;

import com.cyberflow.admin.common.DataScopeService;
import com.cyberflow.admin.system.mapper.SysUserMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static com.cyberflow.admin.crawler.health.SiteQuality.*;
import static com.cyberflow.admin.crawler.health.SiteQualityStore.*;

@Service
@RequiredArgsConstructor
class SiteQualityService {
    private static final List<Status> STATUS_PRIORITY = List.of(Status.CRITICAL, Status.REVIEW, Status.IMPROVE, Status.NOT_CHECKED, Status.CLEAN);
    private static final Comparator<Row> BY_PRIORITY = Comparator.comparingInt(row -> STATUS_PRIORITY.indexOf(row.status()));
    private static final Pattern RULE_CODE = Pattern.compile("Q-[0-9]{3}");

    public record Filters(String status, String reason, String userGroup, String adminName, String keyword, String ruleCode) {}
    public record ConfirmationRequest(String type, int validDays, String note, String taskId) {}
    public record IssueView(Issue issue, Confirmation confirmation, boolean confirmed, String taskId) {}
    public record Row(long siteId, String domain, String owner, String userGroup, Status status, String reason,
                      AttemptView lastAttempt, Snapshot lastValid, List<IssueView> issues, int criticalCount, int improveCount) {}
    public record Detail(Row site, List<Snapshot> snapshots, IndexSnapshot indexing) {}
    public record Overview(String ruleVersion, long total, Map<Status, Long> counts, List<String> userGroups,
                           List<String> adminNames, List<String> reasons, List<Row> records, Map<Status, Long> statusOptions) {}
    public record Export(String ruleVersion, String generatedAt, Map<Status, Long> summary, List<Detail> records) {}
    private final SiteQualityStore store;
    private final DataScopeService scope;
    private final SysUserMapper users;

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Overview page(Filters filters, int page, int size) {
        String owner = owner();
        LocalDateTime asOf = SiteQualityRunner.now();
        Status status = requestedStatus(filters.status());
        String reason = trim(filters.reason());
        String rule = requestedRule(filters.ruleCode());
        var confirmations = confirmationsBySite(owner);
        var groups = new TreeSet<String>();
        var names = new TreeSet<String>();
        var reasons = new TreeSet<String>();
        var rows = new ArrayList<Row>();
        Map<Status, Long> statusOptions = emptyCounts();
        for (AssetMatch match : store.assetsWithOptions(owner, trim(filters.userGroup()), trim(filters.adminName()), trim(filters.keyword()))) {
            Asset asset = match.asset();
            Row row = row(asset, confirmations.getOrDefault(asset.siteId(), List.of()), asOf);
            if (hasText(row.userGroup())) groups.add(row.userGroup());
            if (hasText(row.owner())) names.add(row.owner());
            if (hasText(row.reason())) reasons.add(row.reason());
            if (!match.matchesFilters() || !matchesResult(row, reason, rule)) continue;
            statusOptions.merge(row.status(), 1L, Long::sum);
            if (status == null || row.status() == status) rows.add(row);
        }
        rows.sort(BY_PRIORITY);
        int safeSize = Math.min(100, Math.max(1, size));
        int first = (int) Math.min(rows.size(), (Math.max(1, page) - 1L) * safeSize);
        return new Overview(VERSION, rows.size(), counts(rows), List.copyOf(groups), List.copyOf(names), List.copyOf(reasons),
                rows.subList(first, Math.min(rows.size(), first + safeSize)), statusOptions);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Detail detail(long siteId) {
        String owner = owner();
        Asset asset = asset(siteId, owner);
        Row row = row(asset, store.confirmations(owner, siteId), SiteQualityRunner.now());
        return details(List.of(row)).get(0);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Export export(Filters filters) {
        LocalDateTime asOf = SiteQualityRunner.now();
        List<Row> rows = select(owner(), filters, asOf);
        return new Export(VERSION, asOf.atOffset(ZoneOffset.UTC).toString(), counts(rows), details(rows));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void confirm(long siteId, String code, ConfirmationRequest request, Authentication authentication) {
        if (!Set.of("ACKNOWLEDGED", "INTENTIONAL").contains(java.util.Objects.toString(request.type(), ""))) {
            throw new IllegalArgumentException("确认类型无效");
        }
        if (request.validDays() < 1 || request.validDays() > 180) throw new IllegalArgumentException("确认有效期须为 1 至 180 天");
        String note = trim(request.note());
        if (note != null && note.codePointCount(0, note.length()) > 500) throw new IllegalArgumentException("备注最多 500 字");
        String owner = owner();
        if (store.lockAsset(siteId, owner).isEmpty()) throw unavailable();
        Asset asset = asset(siteId, owner);
        Issue issue;
        if ("Q-013".equals(code) && asset.attempt() != null && asset.attempt().taskId().equals(request.taskId())
                && asset.attempt().issue() != null && code.equals(asset.attempt().issue().code())) {
            issue = asset.attempt().issue();
        } else if (asset.valid() != null && asset.valid().taskId().equals(request.taskId())) {
            issue = asset.valid().analysis().issues().stream().filter(value -> value.code().equals(code)).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("最近有效结果没有该规则命中"));
        } else {
            throw new IllegalArgumentException("站点质量结果已更新，请刷新详情后确认");
        }
        String host = "Q-013".equals(code) ? issue.evidence().get("finalHost") : null;
        if ("INTENTIONAL".equals(request.type()) && "Q-013".equals(code) && !hasText(host)) {
            throw new IllegalArgumentException("缺少可确认的跳转目标");
        }
        var operator = users.selectByUsername(authentication.getName());
        if (operator == null) throw unavailable();
        var now = SiteQualityRunner.now();
        store.confirm(asset, code, request.type(), host, operator.getId(), now, now.plusDays(request.validDays()), note);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void revoke(long siteId, String code) {
        String owner = owner();
        List<String> domains = store.lockAsset(siteId, owner);
        if (domains.isEmpty()) throw unavailable();
        store.revoke(siteId, domains.get(0), code);
    }

    private List<Row> select(String owner, Filters filters, LocalDateTime asOf) {
        Status status = requestedStatus(filters.status());
        String reason = trim(filters.reason());
        String rule = requestedRule(filters.ruleCode());
        var confirmations = confirmationsBySite(owner);
        return store.assets(owner, trim(filters.userGroup()), trim(filters.adminName()), trim(filters.keyword()), null).stream()
                .map(asset -> row(asset, confirmations.getOrDefault(asset.siteId(), List.of()), asOf))
                .filter(row -> status == null || row.status() == status)
                .filter(row -> matchesResult(row, reason, rule)).sorted(BY_PRIORITY).toList();
    }

    private Map<Long, List<Confirmation>> confirmationsBySite(String owner) {
        return store.confirmations(owner, null).stream().collect(Collectors.groupingBy(Confirmation::siteId));
    }

    private static boolean matchesResult(Row row, String reason, String rule) {
        if (reason != null && !reason.equals(row.reason())) return false;
        if (rule == null) return true;
        var attempt = row.lastAttempt();
        return attempt != null && row.issues().stream().anyMatch(issue -> rule.equals(issue.issue().code())
                && attempt.taskId().equals(issue.taskId()) && !effectiveConfirmation(issue)
                && (attempt.outcome() == Outcome.SUCCESS || issue.issue().equals(attempt.issue())));
    }

    private static boolean effectiveConfirmation(IssueView view) {
        return view.confirmed() && (!"Q-013".equals(view.issue().code()) || "INTENTIONAL".equals(view.confirmation().type()));
    }

    private static Status requestedStatus(String status) {
        return hasText(status) ? Status.valueOf(status.trim()) : null;
    }

    private static String requestedRule(String value) {
        String rule = trim(value);
        if (rule == null) return null;
        rule = rule.toUpperCase(Locale.ROOT);
        if (!RULE_CODE.matcher(rule).matches()) throw new IllegalArgumentException("规则编号格式无效");
        return rule;
    }

    private List<Detail> details(List<Row> rows) {
        List<Detail> result = new ArrayList<>(rows.size());
        for (int index = 0; index < rows.size(); index += 250) {
            var batch = rows.subList(index, Math.min(index + 250, rows.size()));
            var sites = batch.stream().map(Row::siteId).toList();
            var snapshots = store.snapshots(sites);
            var indexing = store.indexing(sites);
            for (Row row : batch) result.add(new Detail(row, snapshots.getOrDefault(row.siteId(), List.of()), indexing.get(row.siteId())));
        }
        return result;
    }

    static Row row(Asset asset, List<Confirmation> confirmations, LocalDateTime asOf) {
        Snapshot valid = asset.valid();
        AttemptView attempt = asset.attempt();
        Map<String, Confirmation> byRule = confirmations.isEmpty() ? Map.of()
                : confirmations.stream().collect(Collectors.toMap(Confirmation::code, value -> value));
        Set<String> active = new HashSet<>();
        List<IssueView> issues = new ArrayList<>();
        if (attempt != null && attempt.issue() != null) {
            issues.add(issueView(attempt.issue(), byRule, asOf, attempt.taskId()));
        }
        if (valid != null) for (Issue issue : valid.analysis().issues()) {
            IssueView view = issueView(issue, byRule, asOf, valid.taskId());
            if (effectiveConfirmation(view)) active.add(issue.code());
            issues.add(view);
        }
        Status status = Status.NOT_CHECKED;
        String reason = "NEVER_CHECKED";
        if (attempt != null) {
            reason = attempt.reason();
            if (attempt.outcome() == Outcome.SUCCESS && valid != null) {
                status = valid.analysis().status(active);
                reason = valid.analysis().reviewReason();
                if (status == Status.REVIEW && reason == null) reason = "RULE_REVIEW";
            } else if (reason != null && REVIEW_REASONS.contains(reason)) {
                status = Status.REVIEW;
            }
        }
        final boolean currentAnalysis = attempt != null && attempt.outcome() == Outcome.SUCCESS;
        int key = currentAnalysis ? count(issues, Severity.CRITICAL) : 0;
        int improve = currentAnalysis ? count(issues, Severity.IMPROVE) : 0;
        return new Row(asset.siteId(), asset.domain(), asset.owner(), asset.group(), status, reason, attempt, valid, issues, key, improve);
    }

    private static IssueView issueView(Issue issue, Map<String, Confirmation> byRule, LocalDateTime asOf, String taskId) {
        Confirmation confirmation = byRule.get(issue.code());
        boolean confirmed = confirmation != null && confirmation.active(asOf)
                && (!"Q-013".equals(issue.code()) || java.util.Objects.equals(confirmation.subjectHost(), issue.evidence().get("finalHost")));
        return new IssueView(issue, confirmation, confirmed, taskId);
    }

    private static int count(List<IssueView> issues, Severity severity) {
        return (int) issues.stream().filter(view -> !view.confirmed() && !view.issue().needsReview() && view.issue().severity() == severity).count();
    }

    private static Map<Status, Long> counts(List<Row> rows) {
        Map<Status, Long> counts = emptyCounts();
        rows.forEach(row -> counts.merge(row.status(), 1L, Long::sum));
        return counts;
    }

    private static Map<Status, Long> emptyCounts() {
        Map<Status, Long> counts = new EnumMap<>(Status.class);
        for (Status status : Status.values()) counts.put(status, 0L);
        return counts;
    }

    private Asset asset(long siteId, String owner) {
        return store.assets(owner, null, null, null, siteId).stream().findFirst().orElseThrow(SiteQualityService::unavailable);
    }

    private String owner() {
        var data = scope.current();
        return data.administrator() ? null : data.ownOwnerFilter();
    }

    private static IllegalArgumentException unavailable() { return new IllegalArgumentException("站点不存在或无访问权限"); }
    private static boolean hasText(String value) { return value != null && !value.isBlank(); }
    private static String trim(String value) { return hasText(value) ? value.trim() : null; }
}
