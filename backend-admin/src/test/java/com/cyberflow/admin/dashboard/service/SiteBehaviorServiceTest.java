package com.cyberflow.admin.dashboard.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SiteBehaviorServiceTest {
    @Test
    void normalizesSiteDomainsBeforeMatchingOwnershipAndIndexSnapshots() {
        assertEquals("example.com", SiteBehaviorService.normalizeDomain(" WWW.Example.com "));
        assertEquals("example.com", SiteBehaviorService.normalizeDomain("example.com"));
        assertEquals("www2.example.com", SiteBehaviorService.normalizeDomain("www2.example.com"));
        assertEquals("", SiteBehaviorService.normalizeDomain(null));
    }
}
