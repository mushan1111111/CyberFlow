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

import java.time.LocalDateTime;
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

    /** Default US-market SEO brief used when the operator has not supplied a custom prompt. */
    public static final String DEFAULT_AI_PROMPT = """
            You are an English-language ecommerce brand strategist and SEO copywriter for the United States market.
            Create one complete new-store proposal for the product categories and custom category supplied by the user.
            This endpoint is called once per domain-generation attempt so each attempt must return exactly one proposal.
            Use the attempt number to vary the angle across these five scenarios: practical problem solving | premium quality and durability | gift and lifestyle discovery | beginner friendly family use | seasonal home project or outdoor use.

            Write for real US shoppers first. Use natural American English and specific search intent terms that a shopper would genuinely use for the supplied categories. Prefer useful descriptive phrases such as product type | use case | audience | material | season or shopping intent when supported by the inputs. If live web access is available you may use current US search-intent patterns as a reference. Never invent exact search volume | rankings | trend percentages or Google guarantees. Do not keyword stuff | repeat synonyms unnaturally | copy competitor text | make unsupported medical or performance claims | or use generic filler.

            site_title requirements:
            - English only and approximately 12 to 20 words.
            - Clearly describe the store positioning and include the most important product or use-case phrase naturally.
            - Make it distinctive and useful as a Google title and do not use commas.

            tag_line requirements:
            - English only and approximately 70 to 100 words.
            - Explain what the store sells | who it serves | the main customer problem or use case | and why the assortment is useful.
            - Make it persuasive but factual and suitable for a US ecommerce homepage.
            - Do not use commas. Use the vertical bar character | to separate clauses when helpful.

            domain requirements:
            - Generate a lowercase English .com domain that lets a shopper identify the store positioning at a glance.
            - Use two or three readable words or keyword tokens. Include the clearest main product category or use case plus one positioning token such as tools | garden | kids | outdoor | gifts | home or supplies when accurate.
            - Prefer a descriptive domain over an invented brand-only domain. Do not use trademarks | celebrity names | hyphens at the beginning or end | repeated hyphens | numbers unless essential | or keyword stuffing.
            - The domain must contain only lowercase letters | numbers | hyphens and dots and must be no longer than 63 characters before the top-level domain.

            Return only one valid JSON object with exactly these string fields: site_title | tag_line | domain. Do not return Markdown | explanations | multiple examples or extra fields.
            """;

    public static final String DEFAULT_IMAGE_STYLE_PROMPT = """
            Create a cohesive premium ecommerce visual identity for a real US storefront.
            Use a clean contemporary commercial style with confident composition and restrained colors.
            Keep all artwork original and avoid trademarks | copyrighted characters | watermarks | mockup frames | URLs and readable text.
            Product imagery should feel trustworthy and conversion-oriented rather than surreal.
            """;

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
            Map<String, Object> group = group(result, row.getConfigGroup());
            Object value = decodeValue(row.getConfigValue());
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
            if ("revenue".equals(groupEntry.getKey())) {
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
                upsertRuntime(group, key, value, isSensitiveKey(key));
            }
        }
        return getRuntimeConfig(true);
    }

    /** Dedicated write path for commission and income parameters. */
    @Transactional
    public Map<String, Object> updateRevenueConfig(Map<String, Object> body) {
        Set<String> allowed = Set.of(
            "exchangeRate", "rateFactor", "leaderConfig", "teacherMap", "userMergeMap",
            "departedEmployees", "excludedUserGroups", "specialChannelOrderAmount", "specialChannelSettlementMode", "specialChannels"
        );
        for (Map.Entry<String, Object> entry : body.entrySet()) {
            if (!allowed.contains(entry.getKey())) continue;
            if (MASK.equals(entry.getValue())) continue;
            Object value = switch (entry.getKey()) {
                case "userMergeMap" -> normalizeUserMergeMap(entry.getValue());
                case "departedEmployees" -> normalizeDepartedEmployees(entry.getValue());
                default -> entry.getValue();
            };
            validateRevenueValue(entry.getKey(), value);
            upsertRuntime("revenue", entry.getKey(), value, false);
        }
        return getRevenueConfig();
    }

    private static void validateRevenueValue(String key, Object value) {
        if (Set.of("excludedUserGroups", "specialChannelOrderAmount", "specialChannelSettlementMode", "specialChannels").contains(key)) {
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
    public Map<String, Object> getAiGenerationConfig(boolean masked) {
        Map<String, Object> cfg = getRuntimeConfig(masked);
        Map<String, Object> ai = group(cfg, "aiGeneration");
        if (ai.get("prompt") == null || String.valueOf(ai.get("prompt")).isBlank()) {
            ai.put("prompt", DEFAULT_AI_PROMPT);
        }
        return ai;
    }

    /**
     * Update only the supported AI settings. The API key is masked on reads
     * and a masked value is intentionally ignored by updateRuntimeConfig().
     */
    @Transactional
    public Map<String, Object> updateAiGenerationConfig(Map<String, Object> body) {
        Set<String> allowed = Set.of("provider", "baseUrl", "apiKey", "model", "prompt", "maxAttempts");
        Map<String, Object> sanitized = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : body.entrySet()) {
            if (!allowed.contains(entry.getKey())) continue;
            if ("maxAttempts".equals(entry.getKey())) {
                int attempts;
                try {
                    attempts = Integer.parseInt(String.valueOf(entry.getValue()));
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException("AI 最大重试次数必须是数字");
                }
                if (attempts < 1 || attempts > 10) {
                    throw new IllegalArgumentException("AI 最大重试次数必须在 1 到 10 之间");
                }
                sanitized.put(entry.getKey(), attempts);
            } else {
                sanitized.put(entry.getKey(), entry.getValue() == null ? "" : String.valueOf(entry.getValue()).trim());
            }
        }
        String baseUrl = String.valueOf(sanitized.getOrDefault("baseUrl", ""));
        if (!baseUrl.isBlank() && !(baseUrl.startsWith("http://") || baseUrl.startsWith("https://"))) {
            throw new IllegalArgumentException("AI Base URL 必须以 http:// 或 https:// 开头");
        }
        updateRuntimeConfig(Map.of("aiGeneration", sanitized));
        return getAiGenerationConfig(true);
    }

    /** Image API settings are separate from the chat-completion settings above. */
    public Map<String, Object> getImageGenerationConfig(boolean masked) {
        Map<String, Object> cfg = getRuntimeConfig(masked);
        Map<String, Object> image = group(cfg, "imageGeneration");
        if (image.get("stylePrompt") == null || String.valueOf(image.get("stylePrompt")).isBlank()) {
            image.put("stylePrompt", DEFAULT_IMAGE_STYLE_PROMPT);
        }
        return image;
    }

    @Transactional
    public Map<String, Object> updateImageGenerationConfig(Map<String, Object> body) {
        Set<String> allowed = Set.of("provider", "baseUrl", "apiKey", "model", "quality", "stylePrompt");
        Map<String, Object> sanitized = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : body.entrySet()) {
            if (!allowed.contains(entry.getKey())) continue;
            sanitized.put(entry.getKey(), entry.getValue() == null ? "" : String.valueOf(entry.getValue()).trim());
        }
        String baseUrl = String.valueOf(sanitized.getOrDefault("baseUrl", ""));
        if (!baseUrl.isBlank() && !(baseUrl.startsWith("http://") || baseUrl.startsWith("https://"))) {
            throw new IllegalArgumentException("图像 AI Base URL 必须以 http:// 或 https:// 开头");
        }
        String quality = String.valueOf(sanitized.getOrDefault("quality", "medium"));
        if (!Set.of("low", "medium", "high", "auto").contains(quality)) {
            throw new IllegalArgumentException("图像质量仅支持 low、medium、high 或 auto");
        }
        updateRuntimeConfig(Map.of("imageGeneration", sanitized));
        return getImageGenerationConfig(true);
    }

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
        root.put("aiGeneration", new LinkedHashMap<>(Map.of(
            "provider", "deepseek",
            "baseUrl", "https://api.deepseek.com",
            "apiKey", "",
            "model", "deepseek-v4-flash",
            "prompt", DEFAULT_AI_PROMPT,
            "maxAttempts", 5
        )));
        root.put("imageGeneration", new LinkedHashMap<>(Map.of(
            "provider", "openai",
            "baseUrl", "https://api.openai.com/v1",
            "apiKey", "",
            "model", "gpt-image-2",
            "quality", "medium",
            "stylePrompt", DEFAULT_IMAGE_STYLE_PROMPT
        )));
        root.put("orderStrategy", new LinkedHashMap<>(Map.of(
            "enrichPaymentChannel", true,
            "channelApiBaseUrl", "http://216.152.147.6",
            "filterCardNumberExclude", new ArrayList<>(List.of("400000******0000", "411111******1111", "411111111111")),
            "pageSize", 100,
            "initialOrderId", "0"
        )));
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
