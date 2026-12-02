package com.cyberflow.admin.dashboard.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;

/** One definition of special-channel pricing and the point at which recovery is applied. */
public record RevenueSettlementPolicy(BigDecimal orderAmount, String mode, List<String> excludedGroups, List<String> specialChannels, String source) {
    public static final BigDecimal SUCCESS_RATE = BigDecimal.ONE;
    public static final String BEFORE = "BEFORE_RECOVERY";
    public static final String AFTER = "AFTER_RECOVERY";

    /** Only one special-order source contributes to settlement at a time. */
    public boolean automaticChannelPricingEnabled() {
        return "AUTO".equals(source);
    }

    public static RevenueSettlementPolicy from(Map<String, Object> config) {
        BigDecimal amount;
        try { amount = new BigDecimal(Objects.toString(config.get("specialChannelOrderAmount"), "30")); }
        catch (NumberFormatException e) { throw new IllegalArgumentException("特殊通道每笔成功金额必须是数字"); }
        if (amount.signum() < 0 || amount.compareTo(new BigDecimal("1000000")) > 0
                || amount.stripTrailingZeros().scale() > 2) {
            throw new IllegalArgumentException("特殊通道每笔成功金额须在 0 到 1000000 之间，最多两位小数");
        }
        String mode = Objects.toString(config.get("specialChannelSettlementMode"), BEFORE);
        if (!Set.of(BEFORE, AFTER).contains(mode)) throw new IllegalArgumentException("特殊通道结算方式无效");
        Object raw = config.getOrDefault("excludedUserGroups", List.of());
        if (!(raw instanceof Collection<?> groups) || groups.size() > 100) {
            throw new IllegalArgumentException("排除组别必须是数组，最多 100 个");
        }
        List<String> excluded = new ArrayList<>();
        for (Object group : groups) {
            if (!(group instanceof String name) || name.trim().isEmpty() || name.trim().length() > 32
                    || !name.trim().matches("[\\p{L}\\p{N}_-]+") || excluded.contains(name.trim())) {
                throw new IllegalArgumentException("排除组别不能为空、重复或包含无效字符");
            }
            excluded.add(name.trim());
        }
        Object rawChannels = config.getOrDefault("specialChannels", List.of());
        if (!(rawChannels instanceof Collection<?> channels) || channels.size() > 100) {
            throw new IllegalArgumentException("特殊通道必须是数组，最多 100 个");
        }
        List<String> names = new ArrayList<>();
        for (Object channel : channels) {
            if (!(channel instanceof String name) || name.trim().isEmpty() || name.trim().length() > 100
                    || names.contains(name.trim())) throw new IllegalArgumentException("特殊通道名称不能为空、重复或超过 100 字符");
            names.add(name.trim());
        }
        String source = Objects.toString(config.get("specialChannelSource"), "EXCEL");
        if (!Set.of("EXCEL", "AUTO").contains(source)) {
            throw new IllegalArgumentException("特殊通道入账方式必须为 EXCEL 或 AUTO");
        }
        return new RevenueSettlementPolicy(amount, mode, List.copyOf(excluded), List.copyOf(names), source);
    }

    public BigDecimal specialAmount(long orders) {
        return BigDecimal.valueOf(orders).multiply(orderAmount).setScale(2, RoundingMode.HALF_UP);
    }

    /** totalRaw includes specialRaw; both inputs are in USD, before conversion to RMB. */
    public BigDecimal recoveredAmount(BigDecimal totalRaw, BigDecimal specialRaw, BigDecimal factor) {
        return AFTER.equals(mode)
                ? totalRaw.subtract(specialRaw).multiply(factor).add(specialRaw)
                : totalRaw.multiply(factor);
    }
}
