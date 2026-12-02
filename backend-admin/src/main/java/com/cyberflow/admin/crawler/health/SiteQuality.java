package com.cyberflow.admin.crawler.health;

import java.net.URI;
import java.net.http.HttpHeaders;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class SiteQuality {
    static final String VERSION = "v0.2";
    static final int MAX_HTML_BYTES = 512 * 1024;
    static final long PARSE_TIMEOUT_MS = 200;
    static final Set<String> REVIEW_REASONS = Set.of("RATE_LIMITED", "ACCESS_RESTRICTED", "CHALLENGE", "REQUEST_TIMEOUT", "CROSS_DOMAIN_REDIRECT");

    enum Status { CRITICAL, IMPROVE, CLEAN, REVIEW, NOT_CHECKED }
    enum Severity { CRITICAL, IMPROVE, HINT }
    enum Outcome { SUCCESS, FAILED, SKIPPED }

    record Homepage(URI uri, int status, HttpHeaders headers, long bytes, String html) {}
    record Issue(String code, Severity severity, String advice, Map<String, String> evidence, boolean needsReview) {}
    record Analysis(String coverage, String reviewReason, List<Issue> issues) {
        Status status(Set<String> confirmed) {
            var open = issues.stream().filter(issue -> !confirmed.contains(issue.code())).toList();
            if (open.stream().anyMatch(issue -> !issue.needsReview() && issue.severity() == Severity.CRITICAL)) {
                return Status.CRITICAL;
            }
            if ("REVIEW".equals(coverage) || open.stream().anyMatch(Issue::needsReview)) return Status.REVIEW;
            if (open.stream().anyMatch(issue -> issue.severity() == Severity.IMPROVE)) return Status.IMPROVE;
            return Status.CLEAN;
        }
    }

    record Attempt(long siteId, String domain, String taskId, LocalDateTime time, Outcome outcome,
                   String reason, Analysis analysis, Issue issue) {}
    record Finding(Outcome outcome, String reason, Analysis analysis, Issue issue) {
        static Finding skipped(String reason) { return skipped(reason, null); }
        static Finding skipped(String reason, Issue issue) { return new Finding(Outcome.SKIPPED, reason, null, issue); }
        static Finding failed(String reason) { return new Finding(Outcome.FAILED, reason, null, null); }
        static Finding success(Analysis analysis) { return new Finding(Outcome.SUCCESS, null, analysis, null); }
    }

    private SiteQuality() {}
}
