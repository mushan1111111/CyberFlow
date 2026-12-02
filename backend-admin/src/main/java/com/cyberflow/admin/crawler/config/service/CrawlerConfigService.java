package com.cyberflow.admin.crawler.config.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.cyberflow.admin.crawler.config.entity.CrawlerRuntimeConfig;
import com.cyberflow.admin.crawler.config.entity.CrawlerScheduleConfig;
import com.cyberflow.admin.crawler.config.CrawlerTimeZone;
import com.cyberflow.admin.crawler.config.mapper.CrawlerRuntimeConfigMapper;
import com.cyberflow.admin.crawler.config.mapper.CrawlerScheduleConfigMapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.cyberflow.admin.dashboard.service.RevenueSettlementPolicy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.quartz.CronExpression;
import org.quartz.Scheduler;
import org.quartz.SchedulerException;
import org.quartz.Trigger;
import org.quartz.TriggerBuilder;
import org.quartz.TriggerKey;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 爬虫平台、策略和定时配置服务。
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class CrawlerConfigService {

    private static final String MASK = "******";
    private static final String C4_CHANNEL_API = "c4ChannelApi";
    private static final String C4_CHANNEL_MERCHANTS = "c4ChannelMerchants";

    /** Default US-market SEO brief used when the operator has not supplied a custom prompt. */




    private final CrawlerRuntimeConfigMapper runtimeConfigMapper;
    private final CrawlerScheduleConfigMapper scheduleConfigMapper;
    private final ObjectMapper objectMapper;
    private final Scheduler scheduler;

    public Map<String, Object> getRuntimeConfig(boolean masked) {
        Map<String, Object> result = defaultRuntimeConfig();
        List<CrawlerRuntimeConfig> rows = runtimeConfigMapper.selectList(
            new LambdaQueryWrapper<CrawlerRuntimeConfig>().orderByAsc(CrawlerRuntimeConfig::getConfigGroup)
        );
        for (CrawlerRuntimeConfig row : rows) {
            if (Set.of("aiGeneration", "imageGeneration", "siteQuality", "uaRules").contains(row.getConfigGroup())) continue;
            Map<String, Object> group = group(result, row.getConfigGroup());
            Object value = C4_CHANNEL_API.equals(row.getConfigGroup()) && !"enabled".equals(row.getConfigKey())
                    ? row.getConfigValue() : decodeValue(row.getConfigValue());
            if (masked && row.getSensitive() != null && row.getSensitive() == 1 && value != null && !String.valueOf(value).isBlank()) {
                value = MASK;
            }
            group.put(row.getConfigKey(), value);
        }
        return result;
    }

    @Transactional
    @SuppressWarnings("unchecked")
    public Map<String, Object> updateRuntimeConfig(Map<String, Object> body) {
        for (Map.Entry<String, Object> groupEntry : body.entrySet()) {
            if (Set.of("revenue", "aiGeneration", "imageGeneration", "siteQuality", "uaRules").contains(groupEntry.getKey())) {
                continue;
            }
            if (!(groupEntry.getValue() instanceof Map<?, ?> rawGroup)) {
                continue;
            }
            for (Map.Entry<?, ?> entry : rawGroup.entrySet()) {
                String group = groupEntry.getKey();
                String key = String.valueOf(entry.getKey());
                Object value = entry.getValue();
                if (MASK.equals(value)) {
                    continue;
                }
                if (C4_CHANNEL_API.equals(group)) {
                    value = normalizeC4ChannelSetting(key, value);
                }
                upsertRuntime(group, key, value, isSensitiveKey(key));
            }
        }
        return getRuntimeConfig(true);
    }

    private static Object normalizeC4ChannelSetting(String key, Object value) {
        if ("enabled".equals(key) && value instanceof Boolean) return value;
        if (value instanceof String text) {
            if ("account".equals(key)) return text.trim();
            if ("password".equals(key)) return text;
            if ("startDate".equals(key)) {
                String date = text.trim();
                if (date.isEmpty()) return date;
                if (date.matches("(?!0000)[0-9]{4}-[0-9]{2}-[0-9]{2}")) {
                    try {
                        return LocalDate.parse(date).toString();
                    } catch (DateTimeParseException error) {
                        throw new IllegalArgumentException("C4PartyPay 起始日期无效");
                    }
                }
                throw new IllegalArgumentException("C4PartyPay 起始日期必须为 YYYY-MM-DD");
            }
        }
        throw new IllegalArgumentException("无效的 C4PartyPay 同步配置");
    }

    private static List<String> normalizeC4ChannelMerchants(Object value) {
        if (!(value instanceof List<?> items) || items.size() > 100) {
            throw new IllegalArgumentException("C4PartyPay 商户必须为数组，最多 100 个");
        }
        Set<String> unique = new HashSet<>();
        List<String> merchants = new ArrayList<>();
        for (Object item : items) {
            String name = item instanceof String text ? text.trim() : "";
            if (name.isBlank() || name.length() > 100 || name.chars().anyMatch(Character::isISOControl) || !unique.add(name)) {
                throw new IllegalArgumentException("C4PartyPay 商户名称不能为空、重复、包含控制字符或超过 100 字符");
            }
            merchants.add(name);
        }
        return merchants;
    }

    /** Dedicated write path for commission and income parameters. */
    @Transactional
    public Map<String, Object> updateRevenueConfig(Map<String, Object> body) {
        Set<String> allowed = Set.of(
            "exchangeRate", "rateFactor", "leaderConfig", "teacherMap", "userMergeMap",
            "departedEmployees", "excludedUserGroups", "specialChannelOrderAmount", "specialChannelSettlementMode", "specialChannels", "specialChannelSource",
            C4_CHANNEL_MERCHANTS
        );
        for (Map.Entry<String, Object> entry : body.entrySet()) {
            if (!allowed.contains(entry.getKey())) continue;
            if (MASK.equals(entry.getValue())) continue;
            Object value = switch (entry.getKey()) {
                case "userMergeMap" -> normalizeUserMergeMap(entry.getValue());
                case "departedEmployees" -> normalizeDepartedEmployees(entry.getValue());
                case C4_CHANNEL_MERCHANTS -> normalizeC4ChannelMerchants(entry.getValue());
                default -> entry.getValue();
            };
            validateRevenueValue(entry.getKey(), value);
            upsertRuntime("revenue", entry.getKey(), value, false);
        }
        return getRevenueConfig();
    }

    private static void validateRevenueValue(String key, Object value) {
        if (Set.of("excludedUserGroups", "specialChannelOrderAmount", "specialChannelSettlementMode", "specialChannels", "specialChannelSource").contains(key)) {
            if (value == null) throw new IllegalArgumentException(key + " 不能为空");
            RevenueSettlementPolicy.from(Map.of(key, value));
        }
        if (Set.of("exchangeRate", "rateFactor").contains(key)) {
            final double number;
            try {
                number = Double.parseDouble(String.valueOf(value));
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException(key + " 必须是数字");
            }
            boolean valid = Double.isFinite(number)
                    && ("exchangeRate".equals(key) ? number > 0 : number >= 0 && number <= 1);
            if (!valid) {
                throw new IllegalArgumentException("汇率必须大于 0，折算系数必须在 0 到 1 之间");
            }
        } else if (Set.of("leaderConfig", "teacherMap", "userMergeMap").contains(key)
                && (!(value instanceof Map<?, ?>))) {
            throw new IllegalArgumentException(key + " 必须是对象");
        }
    }

    public Map<String, Object> getAdminPlatform() {
        Map<String, Object> cfg = getRuntimeConfig(false);
        return group(cfg, "adminApi");
    }

    public Map<String, Object> getPaymentPlatform(String userGroup) {
        Map<String, Object> cfg = getRuntimeConfig(false);
        String group = normalizeUserGroup(userGroup);
        return group(cfg, "paymentApi" + group);
    }

    public static String normalizeUserGroup(String value) {
        String normalized = value == null ? "" : value.trim();
        if (normalized.isEmpty() || normalized.length() > 32 || !normalized.matches("[\\p{L}\\p{N}_-]+")) {
            throw new IllegalArgumentException("userGroup must be an existing site group");
        }
        return normalized;
    }

    public Map<String, Object> getSiteStrategy() {
        Map<String, Object> cfg = getRuntimeConfig(false);
        return group(cfg, "siteStrategy");
    }

    public Map<String, Object> getSiteHealthStrategy() {
        Map<String, Object> cfg = getRuntimeConfig(false);
        return group(cfg, "siteHealth");
    }

    public Map<String, Object> getSiteQualityStrategy() {
        Map<String, Object> settings = new LinkedHashMap<>(Map.of("enabled", false, "allSites", false, "domains", List.of()));
        runtimeConfigMapper.selectList(new LambdaQueryWrapper<CrawlerRuntimeConfig>()
                .eq(CrawlerRuntimeConfig::getConfigGroup, "siteQuality"))
                .forEach(row -> settings.put(row.getConfigKey(), decodeValue(row.getConfigValue())));
        return settings;
    }

    @Transactional
    public void updateSiteQualityStrategy(boolean enabled, boolean allSites, List<String> domains) {
        upsertRuntime("siteQuality", "enabled", enabled, false);
        upsertRuntime("siteQuality", "allSites", allSites, false);
        upsertRuntime("siteQuality", "domains", domains, false);
    }

    @Transactional
    public Map<String, Object> updateSiteHealthStrategy(Map<String, Object> body) {
        Set<String> listKeys = Set.of("userGroups", "excludeDomains", "excludeServerIps");
        Map<String, int[]> integerKeys = Map.of(
                "minimumAgeDays", new int[]{0, 365},
                "maxRetries", new int[]{1, 10},
                "retryDelaySeconds", new int[]{0, 60},
                "maxParallelServers", new int[]{1, 100},
                "sameServerDelaySeconds", new int[]{0, 60},
                "connectTimeoutSeconds", new int[]{1, 60},
                "requestTimeoutSeconds", new int[]{2, 120},
                "minimumBodyLength", new int[]{0, 100000}
        );
        for (Map.Entry<String, Object> entry : body.entrySet()) {
            String key = entry.getKey();
            Object value;
            if (listKeys.contains(key)) {
                if (!(entry.getValue() instanceof Collection<?> items)) {
                    throw new IllegalArgumentException(key + " 必须是数组");
                }
                value = items.stream().map(String::valueOf).map(String::trim)
                        .filter(item -> !item.isEmpty()).distinct().toList();
            } else if (integerKeys.containsKey(key)) {
                int number;
                try { number = Integer.parseInt(String.valueOf(entry.getValue())); }
                catch (NumberFormatException e) { throw new IllegalArgumentException(key + " 必须是整数"); }
                int[] range = integerKeys.get(key);
                if (number < range[0] || number > range[1]) {
                    throw new IllegalArgumentException(key + " 超出允许范围");
                }
                value = number;
            } else if ("notifyEveryRun".equals(key)) {
                value = Boolean.TRUE.equals(entry.getValue()) || "true".equalsIgnoreCase(String.valueOf(entry.getValue()));
            } else {
                continue;
            }
            upsertRuntime("siteHealth", key, value, false);
        }
        return getSiteHealthStrategy();
    }

    public Map<String, Object> getOrderStrategy() {
        Map<String, Object> cfg = getRuntimeConfig(false);
        Map<String, Object> strategy = new LinkedHashMap<>(group(cfg, "orderStrategy"));
        strategy.remove(C4_CHANNEL_API);
        Map<String, Object> c4Platform = new LinkedHashMap<>(group(cfg, C4_CHANNEL_API));
        if (Boolean.TRUE.equals(c4Platform.get("enabled"))) {
            c4Platform.put("merchants", group(cfg, "revenue").get(C4_CHANNEL_MERCHANTS));
            strategy.put(C4_CHANNEL_API, c4Platform);
            strategy.remove("channelPlatform");
            return strategy;
        }
        Map<String, Object> platform = new LinkedHashMap<>(group(cfg, "adminApi"));
        String url = String.valueOf(strategy.getOrDefault("channelApiBaseUrl", "")).trim();
        if (!url.isBlank()) platform.put("baseUrl", url);
        strategy.put("channelPlatform", platform);
        return strategy;
    }

    public Map<String, Object> getRevenueConfig() {
        Map<String, Object> cfg = getRuntimeConfig(false);
        Map<String, Object> revenue = group(cfg, "revenue");
        // Commission ratios are fixed business rules. Older databases may still
        // contain editable values, but they must never affect or re-enter the UI.
        revenue.remove("batchSiteCommissionRate");
        revenue.remove("leaderCommissionRate");
        revenue.remove("commissionTiers");
        return revenue;
    }

    public Map<String, List<String>> getUserMergeMap() {
        return normalizeUserMergeMap(getRevenueConfig().getOrDefault("userMergeMap", Map.of()));
    }

    public List<String> getExcludedUserGroups() {
        return RevenueSettlementPolicy.from(getRevenueConfig()).excludedGroups();
    }

    static Map<String, List<String>> normalizeUserMergeMap(Object value) {
        if (!(value instanceof Map<?, ?> rawMap)) {
            throw new IllegalArgumentException("userMergeMap 必须是对象");
        }
        Map<String, List<String>> result = new LinkedHashMap<>();
        Set<String> aliases = new HashSet<>();
        for (Map.Entry<?, ?> entry : rawMap.entrySet()) {
            if (!(entry.getKey() instanceof String)) {
                throw new IllegalArgumentException("多账号合并的主账号必须是字符串");
            }
            String primary = String.valueOf(entry.getKey()).trim();
            if (primary.isEmpty() || result.containsKey(primary)) {
                throw new IllegalArgumentException("多账号合并的主账号不能为空或重复");
            }
            if (!(entry.getValue() instanceof Collection<?> rawAliases) || rawAliases.isEmpty()) {
                throw new IllegalArgumentException("主账号 " + primary + " 必须配置待合并账号");
            }
            if (rawAliases.stream().anyMatch(alias -> !(alias instanceof String))) {
                throw new IllegalArgumentException("主账号 " + primary + " 的待合并账号必须是字符串");
            }
            List<String> normalizedAliases = rawAliases.stream()
                    .map(alias -> ((String) alias).trim())
                    .filter(alias -> !alias.isEmpty())
                    .distinct()
                    .toList();
            if (normalizedAliases.size() != rawAliases.size() || normalizedAliases.contains(primary)) {
                throw new IllegalArgumentException("主账号 " + primary + " 的待合并账号不能为空、重复或等于主账号");
            }
            for (String alias : normalizedAliases) {
                if (!aliases.add(alias)) {
                    throw new IllegalArgumentException("待合并账号不能归属于多个主账号: " + alias);
                }
            }
            result.put(primary, normalizedAliases);
        }
        for (String primary : result.keySet()) {
            if (aliases.contains(primary)) {
                throw new IllegalArgumentException("主账号不能同时作为其他主账号的待合并账号: " + primary);
            }
        }
        return result;
    }

    static List<String> normalizeDepartedEmployees(Object value) {
        if (!(value instanceof Collection<?> rawEmployees)) {
            throw new IllegalArgumentException("departedEmployees 必须是数组");
        }
        if (rawEmployees.stream().anyMatch(employee -> !(employee instanceof String))) {
            throw new IllegalArgumentException("离职员工账号必须是字符串");
        }
        List<String> employees = rawEmployees.stream()
                .map(employee -> ((String) employee).trim())
                .filter(employee -> !employee.isEmpty())
                .distinct()
                .toList();
        if (employees.size() != rawEmployees.size()) {
            throw new IllegalArgumentException("离职员工账号不能为空或重复");
        }
        return employees;
    }

    /** AI generation settings used by the new-site module. */


    /**
     * Update only the supported AI settings. The API key is masked on reads
     * and a masked value is intentionally ignored by updateRuntimeConfig().
     */


    /** Image API settings are separate from the chat-completion settings above. */




    public List<CrawlerScheduleConfig> listSchedules() {
        return scheduleConfigMapper.selectList(
            new LambdaQueryWrapper<CrawlerScheduleConfig>()
                .ne(CrawlerScheduleConfig::getTaskType, "site_health")
                .orderByAsc(CrawlerScheduleConfig::getTaskType)
        );
    }

    public CrawlerScheduleConfig getSchedule(String taskType) {
        return scheduleConfigMapper.selectById(taskType);
    }

    public boolean isScheduleEnabled(String taskType) {
        CrawlerScheduleConfig config = getSchedule(taskType);
        return config != null && config.getEnabled() != null && config.getEnabled() == 1;
    }

    @Transactional
    public CrawlerScheduleConfig updateSchedule(String taskType, Map<String, Object> body) {
        if ("site_health".equals(taskType)) {
            throw new IllegalArgumentException("站点健康检查只能由管理员手动启动，不能设置自动计划");
        }
        CrawlerScheduleConfig config = getSchedule(taskType);
        if (config == null) {
            config = new CrawlerScheduleConfig();
            config.setTaskType(taskType);
            config.setCronExpression(defaultCron(taskType));
            config.setEnabled(1);
            scheduleConfigMapper.insert(config);
        }
        if (body.containsKey("cronExpression")) {
            String expression = String.valueOf(body.get("cronExpression")).trim();
            if (!CronExpression.isValidExpression(expression)) {
                throw new IllegalArgumentException("Cron 表达式无效，请使用 Quartz 六段或七段格式");
            }
            config.setCronExpression(expression);
        }
        if (body.containsKey("enabled")) {
            config.setEnabled(Boolean.TRUE.equals(body.get("enabled")) || "1".equals(String.valueOf(body.get("enabled"))) ? 1 : 0);
        }
        scheduleConfigMapper.updateById(config);
        reschedule(taskType, config.getCronExpression());
        return config;
    }

    public void markTriggered(String taskType) {
        CrawlerScheduleConfig config = getSchedule(taskType);
        if (config != null) {
            config.setLastTriggeredAt(LocalDateTime.now());
            scheduleConfigMapper.updateById(config);
        }
    }

    @EventListener(ApplicationReadyEvent.class)
    public void applyStoredSchedules() {
        try {
            for (CrawlerScheduleConfig config : listSchedules()) {
                log.info("Applying crawler schedule: taskType={}, enabled={}, cron={}",
                    config.getTaskType(), config.getEnabled(), config.getCronExpression());
                reschedule(config.getTaskType(), config.getCronExpression());
            }
        } catch (RuntimeException e) {
            log.warn("Unable to load crawler schedules from database; using application defaults", e);
        }
    }

    private void reschedule(String taskType, String cronExpression) {
        String triggerName = switch (taskType) {
            case "site_crawl" -> "siteCrawlTrigger";
            case "site_index" -> "siteIndexCrawlTrigger";
            case "order_crawl" -> "orderCrawlTrigger";
            case "site_account" -> "siteAccountSyncTrigger";
            default -> null;
        };
        if (triggerName == null) {
            return;
        }
        try {
            TriggerKey triggerKey = TriggerKey.triggerKey(triggerName);
            if (scheduler.checkExists(triggerKey)) {
                Trigger current = scheduler.getTrigger(triggerKey);
                scheduler.rescheduleJob(triggerKey, TriggerBuilder.newTrigger()
                    .withIdentity(triggerKey)
                    .forJob(current.getJobKey())
                    .withSchedule(CrawlerTimeZone.cronSchedule(cronExpression))
                    .build());
                log.info("Crawler schedule applied: taskType={}, cron={}", taskType, cronExpression);
            }
        } catch (SchedulerException | RuntimeException e) {
            // The stored cron still applies on the next application restart if runtime reschedule fails.
            log.warn("Unable to apply crawler schedule: taskType={}, cron={}", taskType, cronExpression, e);
        }
    }

    private void upsertRuntime(String group, String key, Object value, boolean sensitive) {
        CrawlerRuntimeConfig existing = runtimeConfigMapper.selectOne(
            new LambdaQueryWrapper<CrawlerRuntimeConfig>()
                .eq(CrawlerRuntimeConfig::getConfigGroup, group)
                .eq(CrawlerRuntimeConfig::getConfigKey, key)
        );
        if (existing == null) {
            existing = new CrawlerRuntimeConfig();
            existing.setConfigGroup(group);
            existing.setConfigKey(key);
            existing.setSensitive(sensitive ? 1 : 0);
            existing.setConfigValue(encodeValue(value));
            runtimeConfigMapper.insert(existing);
        } else {
            existing.setConfigValue(encodeValue(value));
            existing.setSensitive(sensitive ? 1 : 0);
            runtimeConfigMapper.updateById(existing);
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> group(Map<String, Object> root, String key) {
        return (Map<String, Object>) root.computeIfAbsent(key, ignored -> new LinkedHashMap<String, Object>());
    }





    private Map<String, Object> defaultRuntimeConfig() {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("adminApi", new LinkedHashMap<>(Map.of(
            "baseUrl", "",
            "username", "",
            "password", "",
            "verifySsl", true
        )));
        root.put("paymentApiA", paymentPlatformDefaults());
        root.put("paymentApiB", paymentPlatformDefaults());
        root.put("paymentApi", new LinkedHashMap<>(Map.of(
            "baseUrl", "",
            "account", "",
            "password", "",
            "verifySsl", true
        )));
        root.put("siteStrategy", new LinkedHashMap<>(Map.of(
            "skipSiteCheck", true,
            "fetchAdminLoginUrl", false,
            "filterBuiltOnly", false,
            "pageSize", 100
        )));
        Map<String, Object> siteHealth = new LinkedHashMap<>();
        siteHealth.put("userGroups", new ArrayList<>());
        siteHealth.put("excludeDomains", new ArrayList<>());
        siteHealth.put("excludeServerIps", new ArrayList<>());
        siteHealth.put("minimumAgeDays", 7);
        siteHealth.put("maxRetries", 5);
        siteHealth.put("retryDelaySeconds", 2);
        siteHealth.put("maxParallelServers", 20);
        siteHealth.put("sameServerDelaySeconds", 3);
        siteHealth.put("connectTimeoutSeconds", 10);
        siteHealth.put("requestTimeoutSeconds", 30);
        siteHealth.put("minimumBodyLength", 1200);
        siteHealth.put("notifyEveryRun", true);
        root.put("siteHealth", siteHealth);


        root.put("orderStrategy", new LinkedHashMap<>(Map.of(
            "enrichPaymentChannel", true,
            "channelApiBaseUrl", "http://216.152.147.6",
            "filterCardNumberExclude", new ArrayList<>(List.of("400000******0000", "411111******1111", "411111111111")),
            "pageSize", 100,
            "initialOrderId", "0"
        )));
        root.put(C4_CHANNEL_API, new LinkedHashMap<>(Map.of("enabled", false, "account", "", "password", "", "startDate", "")));
        root.put("revenue", new LinkedHashMap<>(Map.of(
            "exchangeRate", 6.73,
            "rateFactor", 0.42,
            "excludedUserGroups", new ArrayList<>(List.of("AB", "C", "D")),
            "specialChannelOrderAmount", 30,
            "specialChannels", new ArrayList<>(),
            "specialChannelSettlementMode", RevenueSettlementPolicy.BEFORE,
            "leaderConfig", new LinkedHashMap<>(),
            "teacherMap", new LinkedHashMap<>(Map.of(
                "A-贺国君", "-hgj",
                "A-黄伟", "-hw",
                "A-邓志杭", "-dzh",
                "A-王志彬", "-wzb",
                "A-余嘉豪", "-yjh",
                "B-许晓龙", "-xxl",
                "B-许伟涛", "-xwt",
                "B-吴靖涛", "-wjt",
                "B-王华炜", "-whw"
            )),
            "userMergeMap", new LinkedHashMap<>(),
            "departedEmployees", new ArrayList<>()
        )));
        ((Map<String, Object>) root.get("revenue")).put("specialChannelSource", "EXCEL");
        ((Map<String, Object>) root.get("revenue")).put(C4_CHANNEL_MERCHANTS, List.of());
        return root;
    }

    private LinkedHashMap<String, Object> paymentPlatformDefaults() {
        return new LinkedHashMap<>(Map.of(
            "baseUrl", "",
            "account", "",
            "password", "",
            "verifySsl", true
        ));
    }

    private String defaultCron(String taskType) {
        return switch (taskType) {
            case "site_index" -> "0 0 0 * * ?";
            // Personal site sync is expensive (one login per member), so the
            // weekly default keeps it off the daily critical path.
            case "site_account" -> "0 30 3 ? * MON";
            case "site_crawl", "order_crawl" -> "0 0 */6 * * ?";
            default -> "0 0 */6 * * ?";
        };
    }

    private boolean isSensitiveKey(String key) {
        String normalized = key.toLowerCase();
        return normalized.contains("password") || normalized.contains("apikey")
                || normalized.contains("api_key") || normalized.contains("secret")
                || normalized.contains("token");
    }

    private String encodeValue(Object value) {
        if (value == null) {
            return "";
        }
        if (value instanceof String || value instanceof Number || value instanceof Boolean) {
            return String.valueOf(value);
        }
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            return String.valueOf(value);
        }
    }

    private Object decodeValue(String value) {
        if (value == null) {
            return "";
        }
        String trimmed = value.trim();
        if (trimmed.startsWith("[") || trimmed.startsWith("{")) {
            try {
                return objectMapper.readValue(trimmed, new TypeReference<Object>() {});
            } catch (JsonProcessingException ignored) {
                return value;
            }
        }
        if ("true".equalsIgnoreCase(trimmed) || "false".equalsIgnoreCase(trimmed)) {
            return Boolean.parseBoolean(trimmed);
        }
        return value;
    }
}
