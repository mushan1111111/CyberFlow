package com.cyberflow.admin.dashboard.service;

import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class RevenueSettlementPolicyTest {
    @Test
    void sourceDefaultsToExcelAndRejectsUnknownModes() {
        assertFalse(RevenueSettlementPolicy.from(Map.of()).automaticChannelPricingEnabled());
        assertTrue(RevenueSettlementPolicy.from(Map.of("specialChannelSource", "AUTO")).automaticChannelPricingEnabled());
        assertThrows(IllegalArgumentException.class, () -> RevenueSettlementPolicy.from(Map.of("specialChannelSource", "BOTH")));
    }
    @Test
    void appliesRecoveryOnceAtTheSelectedStageAndRepricesPreviouslyImportedCounts() {
        var before = RevenueSettlementPolicy.from(Map.of());
        var after = RevenueSettlementPolicy.from(Map.of("specialChannelSettlementMode", RevenueSettlementPolicy.AFTER));
        var total = new BigDecimal("160");
        var special = before.specialAmount(2);
        assertEquals(new BigDecimal("60.00"), special);
        assertEquals(0, new BigDecimal("67.20").compareTo(before.recoveredAmount(total, special, new BigDecimal("0.42"))));
        assertEquals(0, new BigDecimal("102.00").compareTo(after.recoveredAmount(total, special, new BigDecimal("0.42"))));
        assertEquals(new BigDecimal("75.00"), RevenueSettlementPolicy.from(Map.of("specialChannelOrderAmount", 25)).specialAmount(3));
        assertEquals(0, after.recoveredAmount(total, special, BigDecimal.ZERO).compareTo(special));
        assertEquals(0, before.recoveredAmount(total, special, BigDecimal.ONE).compareTo(total));
    }

    @Test
    void rejectsInvalidSettingsAndMatchesABAsOneGroup() {
        for (Object amount : List.of(-1, "NaN", "Infinity", "1.001", "1000000.01")) {
            assertThrows(IllegalArgumentException.class, () -> RevenueSettlementPolicy.from(Map.of("specialChannelOrderAmount", amount)));
        }
        assertThrows(IllegalArgumentException.class, () -> RevenueSettlementPolicy.from(Map.of("specialChannelSettlementMode", "unknown")));
        assertThrows(IllegalArgumentException.class, () -> RevenueSettlementPolicy.from(Map.of("excludedUserGroups", "AB,C,D")));
        assertThrows(IllegalArgumentException.class, () -> RevenueSettlementPolicy.from(Map.of("excludedUserGroups", List.of("AB", " AB "))));
        var policy = RevenueSettlementPolicy.from(Map.of("excludedUserGroups", List.of("AB", "C", "D")));
        assertFalse(policy.excludedGroups().contains("A"));
        assertFalse(policy.excludedGroups().contains("B"));
        assertEquals(BigDecimal.ZERO.setScale(2), RevenueSettlementPolicy.from(Map.of("specialChannelOrderAmount", 0)).specialAmount(5));
    }
}
