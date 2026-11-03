package com.cyberflow.admin.dashboard.controller;

import com.cyberflow.admin.common.Result;
import com.cyberflow.admin.dashboard.mapper.RevenueMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import java.util.List;

@RestController
@RequiredArgsConstructor
public class OrderChannelController {
    private final RevenueMapper mapper;

    @GetMapping("/admin/crawler/config/revenue/channels")
    @PreAuthorize("hasAuthority('ROLE_ADMIN')")
    public Result<List<String>> channels() {
        return Result.ok(mapper.paymentChannels());
    }
}
