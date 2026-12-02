import gzip
import json
import tempfile
import unittest
from pathlib import Path

from crawlers.logpilot_behavior import LogPilotReportError, analyze_logpilot_inbox


class LogPilotBehaviorTest(unittest.TestCase):
    day = "2026-11-26"

    def write_report(self, folder, day, site, *, file_day=None):
        with gzip.open(Path(folder) / f"server-a__{file_day or day}.json.gz", "wt", encoding="utf-8") as output:
            json.dump({"date": day, "timezone": "+08:00", "period_status": "closed", "servers": [site]}, output)

    def test_filters_anchor_ua_and_preserves_legacy_totals_without_raw_ua(self):
        browser = "Mozilla/5.0 private browser example"
        crawler = "Mozilla/5.0 (compatible; AhrefsBot/7.0)"
        updated = {"id": "example.com", "ok": True, "requests": 18, "ua_200": {browser: 10, crawler: 4},
                   "crawler_focus": {"groups": [
                       {"family": "Googlebot", "state": "google_verified", "statuses": {"200": 2}},
                       {"family": "AhrefsBot", "state": "non_google", "statuses": {"200": 4}},
                   ]}, "funnel_by_ua": {
                       browser: {"add_to_cart": 2, "checkout_views": 1, "order_received_hits": 1},
                       crawler: {"add_to_cart": 2, "checkout_views": 2, "order_received_hits": 9},
                   }}
        legacy = {"id": "example.com", "ok": True, "requests": 3,
                  "funnel": {"add_to_cart": 1, "checkout_views": 2, "order_received_hits": 2}}
        with tempfile.TemporaryDirectory() as folder:
            self.write_report(folder, "2026-11-25", legacy)
            self.write_report(folder, self.day, updated)
            result = analyze_logpilot_inbox(folder, "2026-11-25", self.day)
        self.assertEqual((2, 1, 21, 1), (result["files"], result["machines"], result["sourceRows"], result["legacySiteDays"]))
        self.assertEqual([{"domain": "example.com", "machine": "server-a", "requests": 21, "botRequests": 6,
                           "cartRequests": 3, "checkoutRequests": 3, "orderCompletedRequests": 3}], result["sites"])
        self.assertEqual([
            {"date": "2026-11-25", "requests": 3, "botRequests": 0, "cartRequests": 1, "checkoutRequests": 2,
             "orderCompletedRequests": 2, "siteDays": 1},
            {"date": self.day, "requests": 18, "botRequests": 6, "cartRequests": 2, "checkoutRequests": 1,
             "orderCompletedRequests": 1, "siteDays": 1},
        ], result["daily"])
        self.assertEqual(4, next(row["requests"] for row in result["traffic"] if row["family"] == "AhrefsBot"))
        self.assertNotIn(browser, json.dumps(result))

    def test_empty_ua_map_keeps_collector_crawler_groups(self):
        site = {"id": "example.com", "ok": True, "requests": 5, "ua_200": {},
                "crawler_focus": {"groups": [
                    {"family": "AhrefsBot", "state": "non_google", "statuses": {"200": 3}},
                ]}}
        with tempfile.TemporaryDirectory() as folder:
            self.write_report(folder, self.day, site)
            result = analyze_logpilot_inbox(folder, self.day, self.day)
        self.assertEqual({"domain": "example.com", "machine": "server-a", "requests": 5, "botRequests": 3,
                          "cartRequests": 0, "checkoutRequests": 0, "orderCompletedRequests": 0}, result["sites"][0])
        self.assertEqual(3, next(row["requests"] for row in result["traffic"] if row["family"] == "AhrefsBot"))

    def test_manual_rules_remove_matching_ua_from_the_funnel(self):
        site = {"id": "example.com", "ok": True, "requests": 10,
                "ua_200": {"probe-image-size/7.4.0": 5},
                "funnel_by_ua": {"probe-image-size/7.4.0": {"add_to_cart": 2, "checkout_views": 1}}}
        manual = [{"id": "custom-probe", "name": "probe-image-size",
                   "ua_tokens": ["probe-image-size"], "enabled": True}]
        with tempfile.TemporaryDirectory() as folder:
            self.write_report(folder, self.day, site)
            matched = analyze_logpilot_inbox(folder, self.day, self.day, manual)
            plain = analyze_logpilot_inbox(folder, self.day, self.day)
        self.assertEqual((5, 0, 1), (matched["sites"][0]["botRequests"],
                                     matched["sites"][0]["cartRequests"], matched["ruleManualEntries"]))
        self.assertEqual((0, 2, 0), (plain["sites"][0]["botRequests"],
                                     plain["sites"][0]["cartRequests"], plain["ruleManualEntries"]))

    def test_missing_or_mislabeled_report_is_not_published_as_zero(self):
        with tempfile.TemporaryDirectory() as folder:
            with self.assertRaisesRegex(LogPilotReportError, "没有已下载"):
                analyze_logpilot_inbox(folder, self.day, self.day)
            self.write_report(folder, "2026-11-25", {"id": "example.com"}, file_day=self.day)
            with self.assertRaisesRegex(LogPilotReportError, "日期与文件名不符"):
                analyze_logpilot_inbox(folder, self.day, self.day)
