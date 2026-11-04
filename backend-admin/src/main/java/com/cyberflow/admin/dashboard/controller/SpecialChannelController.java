package com.cyberflow.admin.dashboard.controller;

import com.cyberflow.admin.common.Result;
import com.cyberflow.admin.dashboard.service.SpecialChannelImportService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.Map;

@RestController
@RequestMapping("/admin/dashboard/special-channel")
@RequiredArgsConstructor
public class SpecialChannelController {
    private final SpecialChannelImportService service;

    @GetMapping("/summary")
    @PreAuthorize("hasRole('ADMIN')")
    public Result<Map<String, Object>> summary() {
        return Result.ok(service.getSummary());
    }

    @DeleteMapping("/clear")
    @PreAuthorize("hasRole('ADMIN')")
    public Result<Map<String, Object>> clearAll() {
        return Result.ok(service.clearAll());
    }

    @PostMapping(value = "/import", consumes = "multipart/form-data")
    @PreAuthorize("hasRole('ADMIN')")
    public Result<Map<String, Object>> importOrders(@RequestParam("file") MultipartFile file) {
        return Result.ok(service.importFile(file));
    }
}
