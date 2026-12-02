package com.cyberflow.admin.dashboard.controller;

import com.cyberflow.admin.common.Result;
import com.cyberflow.admin.dashboard.service.SiteBehaviorService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.UUID;

@RestController
@RequiredArgsConstructor
@RequestMapping("/admin/dashboard/site-behavior")
@PreAuthorize("hasAuthority('dashboard:behavior:view')")
public class SiteBehaviorController {
    private final SiteBehaviorService service;

    @GetMapping
    public Result<SiteBehaviorService.State> state() {
        return Result.ok(service.state());
    }

    @GetMapping("/{taskId}")
    public Result<SiteBehaviorService.Report> report(@PathVariable UUID taskId) {
        return service.report(taskId.toString()).map(Result::ok).orElseGet(() -> Result.fail(404, "报告不存在或尚未生成"));
    }

    @PostMapping
    public Result<String> run(@RequestBody DateRange range, Authentication authentication) {
        return Result.ok(service.run(range.startDate(), range.endDate(), authentication.getName()));
    }

    public record DateRange(LocalDate startDate, LocalDate endDate) {}
}
