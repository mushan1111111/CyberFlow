package com.cyberflow.admin.crawler.config.controller;

import com.cyberflow.admin.common.Result;
import com.cyberflow.admin.common.DataScopeService;
import com.cyberflow.admin.crawler.config.entity.CrawlerScheduleConfig;
import com.cyberflow.admin.crawler.config.service.CrawlerConfigService;
import com.cyberflow.admin.crawler.service.CrawlerService;
import com.cyberflow.admin.crawler.siteaccount.service.SiteAccountSyncService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * 爬虫运行配置和定时配置管理接口。
 */
@RestController
@RequestMapping("/admin/crawler/config")
@RequiredArgsConstructor
public class CrawlerConfigController {

    private final CrawlerConfigService crawlerConfigService;
    private final CrawlerService crawlerService;
    private final SiteAccountSyncService siteAccountSyncService;
    private final DataScopeService dataScopeService;

    @GetMapping
    @PreAuthorize("hasAnyAuthority('crawler:site:start', 'crawler:order:view', 'crawler:collect:start')")
    public Result<Map<String, Object>> getRuntimeConfig() {
        return Result.ok(visibleRuntimeConfig(crawlerConfigService.getRuntimeConfig(true)));
    }

    @PutMapping
    @PreAuthorize("hasAnyAuthority('crawler:site:config:update', 'crawler:order:config', 'crawler:site:start', 'crawler:collect:start') and (!#body.containsKey('c4ChannelApi') or hasAuthority('ROLE_ADMIN'))")
    public Result<Map<String, Object>> updateRuntimeConfig(@RequestBody Map<String, Object> body) {
        return Result.ok(visibleRuntimeConfig(crawlerConfigService.updateRuntimeConfig(body)));
    }

    private Map<String, Object> visibleRuntimeConfig(Map<String, Object> config) {
        Map<String, Object> visible = new java.util.LinkedHashMap<>(config);
        visible.remove("revenue");
        if (!dataScopeService.current().administrator()) visible.remove("c4ChannelApi");
        return visible;
    }

    @GetMapping("/revenue")
    @PreAuthorize("hasAnyAuthority('ROLE_ADMIN', 'crawler:revenue:view', 'crawler:revenue:update')")
    public Result<Map<String, Object>> getRevenueConfig() {
        return Result.ok(visibleRevenueConfig(crawlerConfigService.getRevenueConfig()));
    }

    @PutMapping("/revenue")
    @PreAuthorize("hasAuthority('ROLE_ADMIN') or (hasAuthority('crawler:revenue:update') and !#body.containsKey('specialChannels') and !#body.containsKey('specialChannelSource') and !#body.containsKey('c4ChannelMerchants'))")
    public Result<Map<String, Object>> updateRevenueConfig(@RequestBody Map<String, Object> body) {
        return Result.ok(visibleRevenueConfig(crawlerConfigService.updateRevenueConfig(body)));
    }

    private Map<String, Object> visibleRevenueConfig(Map<String, Object> config) {
        Map<String, Object> visible = new java.util.LinkedHashMap<>(config);
        if (!dataScopeService.current().administrator()) {
            visible.remove("specialChannels");
            visible.remove("c4ChannelMerchants");
        }
        return visible;
    }

    @GetMapping("/schedules")
    @PreAuthorize("hasAnyAuthority('crawler:schedule:view', 'crawler:schedule:update', 'crawler:schedule:trigger', 'crawler:site:start', 'crawler:order:view', 'crawler:collect:start')")
    public Result<List<CrawlerScheduleConfig>> listSchedules() {
        return Result.ok(crawlerConfigService.listSchedules());
    }

    @PutMapping("/schedules/{taskType}")
    @PreAuthorize("hasAnyAuthority('crawler:schedule:update', 'crawler:site:config:update', 'crawler:order:config', 'crawler:site:start', 'crawler:collect:start')")
    public Result<CrawlerScheduleConfig> updateSchedule(@PathVariable String taskType, @RequestBody Map<String, Object> body) {
        return Result.ok(crawlerConfigService.updateSchedule(taskType, body));
    }

    @PostMapping("/schedules/{taskType}/trigger")
    @PreAuthorize("hasAnyAuthority('crawler:schedule:trigger', 'crawler:site:start', 'crawler:collect:start', 'crawler:order:config')")
    public Result<Map<String, Object>> trigger(@PathVariable String taskType) {
        return switch (taskType) {
            case "site_crawl" -> Result.ok(crawlerService.triggerSiteCrawler());
            case "site_index" -> Result.ok(crawlerService.triggerSiteIndexCrawler());
            case "order_crawl" -> Result.ok(crawlerService.triggerAllOrderCrawlers());
            case "site_account" -> Result.ok(siteAccountSyncService.triggerAll("manual"));
            default -> Result.fail("Unsupported task type: " + taskType);
        };
    }
}
