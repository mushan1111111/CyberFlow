package com.cyberflow.admin.dashboard.controller;

import com.cyberflow.admin.common.Result;
import com.cyberflow.admin.dashboard.service.SiteBehaviorRuleService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequiredArgsConstructor
@RequestMapping("/admin/dashboard/site-behavior/rules")
public class SiteBehaviorRuleController {
    private final SiteBehaviorRuleService service;

    @GetMapping
    @PreAuthorize("hasAuthority('dashboard:behavior:view')")
    public Result<List<SiteBehaviorRuleService.UaRule>> list() {
        return Result.ok(service.list());
    }

    @PutMapping
    @PreAuthorize("hasAuthority('dashboard:behavior:config')")
    public Result<List<SiteBehaviorRuleService.UaRule>> update(@RequestBody Rules body) {
        return Result.ok(service.save(body == null ? List.of() : body.entries()));
    }

    public record Rules(List<SiteBehaviorRuleService.UaRule> entries) {}
}
