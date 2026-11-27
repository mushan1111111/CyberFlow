package com.cyberflow.admin.crawler.health;

import com.cyberflow.admin.common.Result;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.Set;

@RestController
@RequestMapping("/admin/crawler/site-health/quality")
@RequiredArgsConstructor
public class SiteQualityController {
    private static final String VIEW = "hasAnyAuthority('crawler:health:view','crawler:schedule:view')";
    private static final String CONFIRM = "hasAnyRole('ADMIN','OPERATOR') and " + VIEW;
    private final SiteQualityService quality;
    private final SiteQualityRunner runner;
    private final ObjectMapper json;

    @GetMapping
    @PreAuthorize(VIEW)
    public Result<?> list(SiteQualityService.Filters filters,
                          @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int size) {
        return Result.ok(quality.page(filters, page, size));
    }

    @GetMapping("/{siteId}")
    @PreAuthorize(VIEW)
    public Result<?> detail(@PathVariable long siteId) { return Result.ok(quality.detail(siteId)); }

    @GetMapping("/config")
    @PreAuthorize("hasAuthority('crawler:schedule:update')")
    public Result<?> config() { return Result.ok(runner.settings()); }

    @PutMapping("/config")
    @PreAuthorize("hasAuthority('crawler:schedule:update')")
    public Result<?> config(@RequestBody SiteQualityRunner.Settings settings) { return Result.ok(runner.update(settings)); }

    @PutMapping("/{siteId}/confirmations/{rule}")
    @PreAuthorize(CONFIRM)
    public Result<?> confirm(@PathVariable long siteId, @PathVariable String rule,
                             @RequestBody SiteQualityService.ConfirmationRequest request, Authentication authentication) {
        quality.confirm(siteId, rule, request, authentication);
        return Result.ok(null);
    }

    @DeleteMapping("/{siteId}/confirmations/{rule}")
    @PreAuthorize(CONFIRM)
    public Result<?> revoke(@PathVariable long siteId, @PathVariable String rule) {
        quality.revoke(siteId, rule);
        return Result.ok(null);
    }

    @GetMapping("/export")
    @PreAuthorize(VIEW)
    public void export(SiteQualityService.Filters filters, @RequestParam String format, HttpServletResponse response) throws IOException {
        if (!Set.of("json", "csv").contains(format)) throw new IllegalArgumentException("仅支持 JSON、CSV 导出");
        var export = quality.export(filters);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType("json".equals(format) ? "application/json" : "text/csv");
        response.setHeader("Content-Disposition", "attachment; filename=site-quality." + format);
        response.setHeader("Cache-Control", "no-store");
        if ("json".equals(format)) {
            json.writeValue(response.getOutputStream(), export);
            return;
        }
        Writer writer = response.getWriter();
        writer.write('\ufeff');
        writeRow(writer, "recordType", "ruleVersion", "generatedAt", "siteId", "domain", "owner", "userGroup", "status", "reason",
                "count", "criticalCount", "improveCount", "lastAttempt", "lastValid", "issues", "snapshots", "indexing");
        for (var value : export.summary().entrySet()) {
            writeRow(writer, "summary", export.ruleVersion(), export.generatedAt(), null, null, null, null, value.getKey(),
                    null, value.getValue(), null, null, null, null, null, null, null);
        }
        for (var detail : export.records()) {
            var row = detail.site();
            writeRow(writer, "site", export.ruleVersion(), export.generatedAt(), row.siteId(), row.domain(), row.owner(),
                    row.userGroup(), row.status(), row.reason(), null, row.criticalCount(), row.improveCount(),
                    json.writeValueAsString(row.lastAttempt()), json.writeValueAsString(row.lastValid()),
                    json.writeValueAsString(row.issues()), json.writeValueAsString(detail.snapshots()), json.writeValueAsString(detail.indexing()));
        }
    }

    private static void writeRow(Writer writer, Object... values) throws IOException {
        for (int i = 0; i < values.length; i++) {
            if (i > 0) writer.write(',');
            writer.write(csvCell(Objects.toString(values[i], "")));
        }
        writer.write("\r\n");
    }

    static String csvCell(String value) {
        String stripped = value.stripLeading();
        if ((!stripped.isEmpty() && "=+-@＝＋－＠".indexOf(stripped.charAt(0)) >= 0)
                || (!value.isEmpty() && "\t\r\n".indexOf(value.charAt(0)) >= 0)) value = "'" + value;
        return '"' + value.replace("\"", "\"\"") + '"';
    }
}
