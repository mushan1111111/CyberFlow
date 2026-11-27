package com.cyberflow.admin.dashboard.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.cyberflow.admin.crawler.config.entity.CrawlerRuntimeConfig;
import com.cyberflow.admin.crawler.config.mapper.CrawlerRuntimeConfigMapper;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 手动 UA 规则：追加到消费者内置的 non-google-crawlers.json，保存后下次分析生效。
 */
@Service
@RequiredArgsConstructor
public class SiteBehaviorRuleService {
    static final String GROUP = "uaRules";
    static final String KEY = "entries";
    static final int MAX_ENTRIES = 200;

    private static final Pattern ID = Pattern.compile("[a-z0-9][a-z0-9_-]{0,63}");
    private static final Pattern CONTROL = Pattern.compile("\\p{Cntrl}");

    private final CrawlerRuntimeConfigMapper runtimeConfigMapper;
    private final ObjectMapper json;

    public List<UaRule> list() {
        CrawlerRuntimeConfig row = runtimeConfigMapper.selectOne(new LambdaQueryWrapper<CrawlerRuntimeConfig>()
                .eq(CrawlerRuntimeConfig::getConfigGroup, GROUP)
                .eq(CrawlerRuntimeConfig::getConfigKey, KEY));
        if (row == null || row.getConfigValue() == null || row.getConfigValue().isBlank()) {
            return List.of();
        }
        try {
            return json.readValue(row.getConfigValue(), new TypeReference<List<UaRule>>() {}).stream()
                    .map(rule -> new UaRule(rule.id(), rule.name(), rule.uaTokens(),
                            normalizedCategory(rule.category()), rule.enabled() == null || rule.enabled()))
                    .toList();
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("UA 规则配置无法读取", error);
        }
    }

    @Transactional
    public List<UaRule> save(List<UaRule> entries) {
        List<UaRule> normalized = normalize(entries);
        final String value;
        try {
            value = json.writeValueAsString(normalized);
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("UA 规则配置无法保存", error);
        }
        CrawlerRuntimeConfig existing = runtimeConfigMapper.selectOne(new LambdaQueryWrapper<CrawlerRuntimeConfig>()
                .eq(CrawlerRuntimeConfig::getConfigGroup, GROUP)
                .eq(CrawlerRuntimeConfig::getConfigKey, KEY));
        if (existing == null) {
            existing = new CrawlerRuntimeConfig();
            existing.setConfigGroup(GROUP);
            existing.setConfigKey(KEY);
            existing.setSensitive(0);
            existing.setConfigValue(value);
            runtimeConfigMapper.insert(existing);
        } else {
            existing.setConfigValue(value);
            runtimeConfigMapper.updateById(existing);
        }
        return normalized;
    }

    static List<UaRule> normalize(List<UaRule> entries) {
        if (entries == null) {
            return List.of();
        }
        if (entries.size() > MAX_ENTRIES) {
            throw new IllegalArgumentException("手动 UA 规则最多 " + MAX_ENTRIES + " 条");
        }
        List<UaRule> result = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        for (UaRule entry : entries) {
            if (entry == null) {
                throw new IllegalArgumentException("UA 规则条目不能为空");
            }
            String name = entry.name() == null ? "" : entry.name().trim();
            if (name.isEmpty() || name.length() > 128 || CONTROL.matcher(name).find()) {
                throw new IllegalArgumentException("UA 规则名称必须是 1～128 字符且不含控制字符");
            }
            String id = entry.id() == null || entry.id().isBlank() ? newId() : entry.id().trim();
            if (!ID.matcher(id).matches()) {
                throw new IllegalArgumentException("UA 规则 id 不合法");
            }
            if (!ids.add(id)) {
                throw new IllegalArgumentException("UA 规则 id 重复");
            }
            result.add(new UaRule(id, name, normalizeTokens(entry.uaTokens()),
                    normalizedCategory(entry.category()), entry.enabled() == null || entry.enabled()));
        }
        return result;
    }

    private static List<String> normalizeTokens(List<String> raw) {
        if (raw == null || raw.isEmpty() || raw.size() > 32) {
            throw new IllegalArgumentException("每条规则需要 1～32 个 UA 特征");
        }
        List<String> tokens = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String value : raw) {
            String token = value == null ? "" : value.trim();
            if (token.isEmpty() || token.length() > 256 || CONTROL.matcher(token).find()) {
                throw new IllegalArgumentException("UA 特征必须是 1～256 字符的非空文本");
            }
            if (seen.add(token.toLowerCase(Locale.ROOT))) {
                tokens.add(token);
            }
        }
        return tokens;
    }

    private static String normalizedCategory(String value) {
        String category = value == null || value.isBlank() ? "crawler" : value.trim();
        if (!Set.of("crawler", "tool").contains(category)) {
            throw new IllegalArgumentException("UA 规则类型必须是 crawler（爬虫）或 tool（自动化工具）");
        }
        return category;
    }

    private static String newId() {
        return "custom-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record UaRule(String id, String name, @JsonProperty("ua_tokens") List<String> uaTokens,
                         String category, Boolean enabled) {}
}
