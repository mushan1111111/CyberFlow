"""Tests for the server_name -> server_ip fallback in AsyncSiteCrawler.

The upstream domain/domain/list endpoint exposes a server name but never an
IP, while site/site/list is permission scoped.  Without a fallback, domains
the sync account cannot see get an empty server_ip, and site_info keeps a
stale IP forever after the site is moved to another server.
"""

import unittest
from unittest.mock import AsyncMock, patch

from crawlers.site_crawler import AsyncSiteCrawler


SERVER_A = "新-抗投诉(勿建站)"
IP_A = "91.246.50.114"


def site_item(domain, server_name=SERVER_A, server_ip=IP_A):
    return {
        "site_domain": domain,
        "server_info": {"server_name": server_name, "server_ip": server_ip},
        "theme_name": "",
        "product_category": "",
        "cat_names": [],
        "site_tag": 0,
        "admin_info": {"username": "builder", "realname": "C-张三"},
        "adddate": None,
    }


def domain_item(domain, server_name=SERVER_A, status=2):
    return {
        "domain": domain,
        "status": status,
        "admin_name": "C-张三",
        "server_name": server_name,
        "add_date": None,
        "last_submit": None,
    }


class ServerIpFallbackTest(unittest.IsolatedAsyncioTestCase):
    def make_crawler(self, **kwargs):
        crawler = AsyncSiteCrawler("https://api.example", "admin", "secret", **kwargs)
        crawler.token = "fake-token"
        crawler.client = object()
        return crawler

    async def test_mapping_is_built_and_ambiguous_names_are_excluded(self):
        items = [
            site_item("a.example"),
            site_item("b.example"),
            # Same name pointing at two IPs in one snapshot is unsafe to guess.
            site_item("c.example", "重名服务器", "1.1.1.1"),
            site_item("d.example", "重名服务器", "2.2.2.2"),
            # A row without a domain still contributes its server mapping.
            {"server_info": {"server_name": "仅映射", "server_ip": "3.3.3.3"}},
        ]
        crawler = self.make_crawler()
        with patch("crawlers.site_crawler.fetch_admin_pages", new=AsyncMock(return_value=items)):
            site_map = await crawler.fetch_site_map()

        self.assertEqual(4, len(site_map))
        self.assertEqual(IP_A, crawler.server_ip_by_name[SERVER_A])
        self.assertEqual("3.3.3.3", crawler.server_ip_by_name["仅映射"])
        self.assertNotIn("重名服务器", crawler.server_ip_by_name)

    async def test_moved_domain_gets_current_ip_from_its_server_name(self):
        site_items = [site_item("visible.example")]
        domain_items = [
            domain_item("visible.example"),
            # Not visible in site/site/list: previously got an empty IP.
            domain_item("moved.example"),
            # Name is not in the mapping, and a retired domain is skipped.
            domain_item("unknown.example", "空白"),
            domain_item("retired.example", SERVER_A, status=1),
        ]
        crawler = self.make_crawler()
        with patch("crawlers.site_crawler.fetch_admin_pages",
                   new=AsyncMock(side_effect=[site_items, domain_items])):
            site_map = await crawler.fetch_site_map()
            records = await crawler.fetch_domains(site_map)

        by_domain = {r["site_domain"]: r["server_ip"] for r in records}
        self.assertEqual(IP_A, by_domain["visible.example"])
        self.assertEqual(IP_A, by_domain["moved.example"])
        self.assertEqual("", by_domain["unknown.example"])
        self.assertNotIn("retired.example", by_domain)
        self.assertEqual(["retired.example"],
                         [r["site_domain"] for r in crawler.retired_domains])

    async def test_existing_non_empty_ip_is_never_replaced_by_fallback(self):
        site_items = [site_item("visible.example", SERVER_A, "9.9.9.9")]
        domain_items = [domain_item("visible.example")]
        crawler = self.make_crawler()
        with patch("crawlers.site_crawler.fetch_admin_pages",
                   new=AsyncMock(side_effect=[site_items, domain_items])):
            site_map = await crawler.fetch_site_map()
            records = await crawler.fetch_domains(site_map)

        # site/list's per-domain server_info stays authoritative.
        self.assertEqual("9.9.9.9", records[0]["server_ip"])

    async def test_personal_sync_still_limits_rows_to_visible_domains(self):
        site_items = [site_item("visible.example")]
        domain_items = [domain_item("visible.example"), domain_item("hidden.example")]
        crawler = self.make_crawler(site_map_only=True)
        with patch("crawlers.site_crawler.fetch_admin_pages",
                   new=AsyncMock(side_effect=[site_items, domain_items])):
            site_map = await crawler.fetch_site_map()
            records = await crawler.fetch_domains(site_map)

        self.assertEqual(["visible.example"], [r["site_domain"] for r in records])


if __name__ == "__main__":
    unittest.main()
