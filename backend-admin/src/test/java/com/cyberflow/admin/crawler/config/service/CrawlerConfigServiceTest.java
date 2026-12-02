package com.cyberflow.admin.crawler.config.service;

import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.List;
import com.cyberflow.admin.crawler.config.entity.CrawlerRuntimeConfig;
import com.cyberflow.admin.crawler.config.mapper.CrawlerRuntimeConfigMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.any;

import static org.junit.jupiter.api.Assertions.assertThrows;

class CrawlerConfigServiceTest {
    private CrawlerRuntimeConfig row(String group, String key, String value) {
        var row = new CrawlerRuntimeConfig();
        row.setConfigGroup(group); row.setConfigKey(key); row.setConfigValue(value);
        return row;
    }

    @Test
    @SuppressWarnings("unchecked")
    void preservesPaymentAsPrimaryAndSuppliesAdminCredentialsOnlyForChannelEnrichment() {
        var mapper = mock(CrawlerRuntimeConfigMapper.class);
        var service = new CrawlerConfigService(mapper, null, new ObjectMapper(), null);
        when(mapper.selectList(any())).thenReturn(List.of(
                row("adminApi", "username", "fixture-admin"),
                row("paymentApiA", "account", "fixture-payment")));
        assertEquals("fixture-payment", service.getPaymentPlatform("A").get("account"));
        var strategy = service.getOrderStrategy();
        assertEquals(true, strategy.get("enrichPaymentChannel"));
        var platform = (Map<String,Object>) strategy.get("channelPlatform");
        assertEquals("fixture-admin", platform.get("username"));
        assertEquals("http://216.152.147.6", platform.get("baseUrl"));
        assertEquals(false, strategy.containsKey("c4ChannelApi"));
        assertEquals(false, ((Map<?,?>)service.getRuntimeConfig(true).get("orderStrategy")).containsKey("channelPlatform"));
    }

    @Test
    void selectsC4ChannelPlatformWithRevenueMerchantsAndMasksItsPassword() {
        var mapper = mock(CrawlerRuntimeConfigMapper.class);
        var service = new CrawlerConfigService(mapper, null, new ObjectMapper(), null);
        var password = row("c4ChannelApi", "password", "false");
        password.setSensitive(1);
        when(mapper.selectList(any())).thenReturn(List.of(
                row("c4ChannelApi", "enabled", "true"), row("c4ChannelApi", "account", "fixture-platform"), password,
                row("revenue", "c4ChannelMerchants", "[\"Merchant One\",\"Merchant Two\"]")));
        var strategy = service.getOrderStrategy();
        var platform = (Map<?, ?>) strategy.get("c4ChannelApi");
        assertEquals(false, strategy.containsKey("channelPlatform"));
        assertEquals("fixture-platform", platform.get("account"));
        assertEquals("false", platform.get("password"));
        assertEquals(List.of("Merchant One", "Merchant Two"), platform.get("merchants"));
        assertEquals(platform.get("merchants"), service.getRevenueConfig().get("c4ChannelMerchants"));
        var visible = (Map<?, ?>) service.getRuntimeConfig(true).get("c4ChannelApi");
        assertEquals("******", visible.get("password"));
        assertEquals(false, visible.containsKey("merchants"));
    }

    @Test
    void validatesC4ConfigBeforeWriting() {
        var service = new CrawlerConfigService(null, null, null, null);
        assertThrows(IllegalArgumentException.class, () -> service.updateRevenueConfig(Map.of("c4ChannelMerchants", List.of("one", " one "))));
        assertThrows(IllegalArgumentException.class, () -> service.updateRuntimeConfig(Map.of("c4ChannelApi", Map.of("startDate", "2026-02-30"))));
        assertThrows(IllegalArgumentException.class, () -> service.updateRuntimeConfig(Map.of("c4ChannelApi", Map.of("baseUrl", "https://another.example"))));
    }

    @Test
    void rejectsDuplicateSpecialChannelsBeforeWriting() {
        var service = new CrawlerConfigService(null, null, null, null);
        assertThrows(IllegalArgumentException.class, () -> service.updateRevenueConfig(Map.of("specialChannels", List.of("mutiwp", " mutiwp "))));
    }

    @Test
    void rejectsInvalidSettlementAndExclusionSettingsBeforeWriting() {
        CrawlerConfigService service = new CrawlerConfigService(null, null, null, null);
        assertThrows(IllegalArgumentException.class, () -> service.updateRevenueConfig(Map.of("specialChannelOrderAmount", -1)));
        assertThrows(IllegalArgumentException.class, () -> service.updateRevenueConfig(Map.of("specialChannelSettlementMode", "unknown")));
        assertThrows(IllegalArgumentException.class, () -> service.updateRevenueConfig(Map.of("excludedUserGroups", List.of("C", " C "))));
    }

    @Test
    void cannotCreateOrUpdateSiteHealthSchedule() {
        CrawlerConfigService service = new CrawlerConfigService(null, null, null, null);

        assertThrows(IllegalArgumentException.class,
                () -> service.updateSchedule("site_health", Map.of("enabled", true)));
    }
}
