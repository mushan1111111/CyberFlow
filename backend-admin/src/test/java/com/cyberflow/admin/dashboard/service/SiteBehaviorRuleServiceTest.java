package com.cyberflow.admin.dashboard.service;

import com.cyberflow.admin.crawler.config.entity.CrawlerRuntimeConfig;
import com.cyberflow.admin.crawler.config.mapper.CrawlerRuntimeConfigMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SiteBehaviorRuleServiceTest {
    private final ObjectMapper json = new ObjectMapper();

    private static SiteBehaviorRuleService.UaRule rule(String id, String name, List<String> tokens,
                                                       String category, Boolean enabled) {
        return new SiteBehaviorRuleService.UaRule(id, name, tokens, category, enabled);
    }

    @Test
    void normalizesEntriesAndAssignsIdsOnlyWhenMissing() {
        var saved = SiteBehaviorRuleService.normalize(List.of(
                rule(null, " probe-image-size ", List.of("probe-image-size", " Probe-Image-Size "), null, null),
                rule("custom-keep", " scanner ", List.of("wp2shell-rce"), "tool", false)));

        assertEquals(2, saved.size());
        assertTrue(saved.get(0).id().startsWith("custom-"));
        assertEquals("probe-image-size", saved.get(0).name());
        assertEquals(List.of("probe-image-size"), saved.get(0).uaTokens());
        assertEquals("crawler", saved.get(0).category());
        assertEquals(true, saved.get(0).enabled());
        assertEquals("custom-keep", saved.get(1).id());
        assertEquals("tool", saved.get(1).category());
        assertEquals(false, saved.get(1).enabled());
    }

    @Test
    void rejectsInvalidEntriesBeforeWriting() {
        assertThrows(IllegalArgumentException.class, () -> SiteBehaviorRuleService.normalize(List.of(
                rule("custom-x", "  ", List.of("x"), "crawler", true))));
        assertThrows(IllegalArgumentException.class, () -> SiteBehaviorRuleService.normalize(List.of(
                rule("custom-x", "x", List.of(), "crawler", true))));
        assertThrows(IllegalArgumentException.class, () -> SiteBehaviorRuleService.normalize(List.of(
                rule("custom-x", "x", List.of("x"), "crawler", true),
                rule("custom-x", "y", List.of("y"), "crawler", true))));
        assertThrows(IllegalArgumentException.class, () -> SiteBehaviorRuleService.normalize(List.of(
                rule("bad id", "x", List.of("x"), "crawler", true))));
        assertThrows(IllegalArgumentException.class, () -> SiteBehaviorRuleService.normalize(List.of(
                rule("custom-x", "x", List.of("x"), "scanner", true))));
        assertThrows(IllegalArgumentException.class, () -> SiteBehaviorRuleService.normalize(List.of(
                rule("custom-x", "x", IntStream.range(0, 33).mapToObj(index -> "token-" + index).toList(),
                        "crawler", true))));
        assertThrows(IllegalArgumentException.class, () -> SiteBehaviorRuleService.normalize(
                IntStream.range(0, 201).mapToObj(index -> rule(
                        "custom-" + index, "rule-" + index, List.of("token-" + index), "crawler", true)).toList()));
    }

    @Test
    void listsStoredRulesAndSavesNormalizedJson() throws Exception {
        var mapper = mock(CrawlerRuntimeConfigMapper.class);
        var row = new CrawlerRuntimeConfig();
        row.setConfigGroup("uaRules");
        row.setConfigKey("entries");
        row.setConfigValue("[{\"id\":\"custom-a\",\"name\":\"probe\",\"ua_tokens\":[\"probe-image-size\"],\"enabled\":true}]");
        when(mapper.selectOne(any())).thenReturn(row);
        var service = new SiteBehaviorRuleService(mapper, json);
        var stored = service.list();
        assertEquals(List.of("probe"), stored.stream().map(SiteBehaviorRuleService.UaRule::name).toList());
        assertEquals("crawler", stored.get(0).category());

        when(mapper.selectOne(any())).thenReturn(null);
        var saved = service.save(List.of(rule(null, "axios", List.of("axios"), "tool", true)));
        assertEquals(1, saved.size());
        assertEquals("tool", saved.get(0).category());
        var captor = org.mockito.ArgumentCaptor.forClass(CrawlerRuntimeConfig.class);
        verify(mapper).insert(captor.capture());
        assertEquals("uaRules", captor.getValue().getConfigGroup());
        assertEquals("entries", captor.getValue().getConfigKey());
        assertTrue(captor.getValue().getConfigValue().contains("\"ua_tokens\":[\"axios\"]"));
        assertTrue(captor.getValue().getConfigValue().contains("\"category\":\"tool\""));
    }
}
