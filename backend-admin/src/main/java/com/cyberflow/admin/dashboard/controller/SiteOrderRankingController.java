package com.cyberflow.admin.dashboard.controller;

import com.cyberflow.admin.common.Result;
import com.cyberflow.admin.dashboard.model.SiteOrderRankingQuery;
import com.cyberflow.admin.dashboard.service.SiteOrderRankingService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequiredArgsConstructor
@RequestMapping("/admin/dashboard/site-order-ranking")
public class SiteOrderRankingController {
    private final SiteOrderRankingService service;

    @GetMapping
    @PreAuthorize("hasAuthority('dashboard:order:view')")
    public Result<Map<String, Object>> list(@ModelAttribute SiteOrderRankingQuery query) {
        return Result.ok(service.list(query));
    }
}
