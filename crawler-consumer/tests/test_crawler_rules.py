import unittest

from crawlers.crawler_rules import CrawlerRules


def rule(rule_id="custom-probe", name="probe-image-size", tokens=("probe-image-size",), enabled=True, category=None):
    entry = {"id": rule_id, "name": name, "ua_tokens": list(tokens), "enabled": enabled}
    if category is not None:
        entry["category"] = category
    return entry


class ManualCrawlerRulesTest(unittest.TestCase):
    def test_manual_entries_extend_catalog_and_change_digest(self):
        base = CrawlerRules()
        rules = CrawlerRules(manual_entries=[rule()])
        self.assertEqual(("probe-image-size", "non_google"),
                         rules.classify("probe-image-size/7.4.0 (+https://github.com/nodeca/probe-image-size)"))
        self.assertEqual(base.enabled_entries + 1, rules.enabled_entries)
        self.assertEqual(1, rules.manual_entries)
        self.assertNotEqual(base.sha256, rules.sha256)

    def test_manual_tool_category_is_reported_as_tools(self):
        rules = CrawlerRules(manual_entries=[rule(category="tool")])
        self.assertEqual(("probe-image-size", "tools"), rules.classify("probe-image-size/7.4.0"))
        self.assertEqual(("probe-image-size", "non_google"), CrawlerRules(manual_entries=[rule(category="crawler")])
                         .classify("probe-image-size/7.4.0"))

    def test_manual_tokens_keep_word_boundaries_but_allow_trailing_punctuation(self):
        boundary = CrawlerRules(manual_entries=[rule(name="zzqx", tokens=("zzqx",))])
        self.assertEqual(("未识别", "unknown"), boundary.classify("xzzqxx"))
        prefixed = CrawlerRules(manual_entries=[rule(name="AHC", tokens=("AHC/",), category="tool")])
        self.assertEqual(("AHC", "tools"), prefixed.classify("AHC/2.1"))

    def test_disabled_manual_entry_is_ignored(self):
        rules = CrawlerRules(manual_entries=[rule(enabled=False)])
        self.assertEqual(("未识别", "unknown"), rules.classify("probe-image-size/7.4.0"))
        self.assertEqual(0, rules.manual_entries)

    def test_empty_manual_list_keeps_catalog_digest(self):
        self.assertEqual(CrawlerRules().sha256, CrawlerRules(manual_entries=[]).sha256)
        self.assertEqual(CrawlerRules().enabled_entries, CrawlerRules(manual_entries=[]).enabled_entries)

    def test_invalid_manual_entries_are_rejected(self):
        cases = [
            [rule(rule_id="Bad Id")],
            [rule(rule_id="dup"), rule(rule_id="dup")],
            [rule(name="")],
            [rule(tokens=())],
            [{"id": "custom-probe", "name": "x", "ua_tokens": "probe-image-size"}],
            [rule(tokens=(" probe-image-size",))],
            [rule(category="scanner")],
            [{"id": "custom-probe", "name": "probe-image-size", "ua_tokens": ["x"], "enabled": "yes"}],
            [{"id": "custom-probe", "name": "probe-image-size"}],
        ]
        for manual in cases:
            with self.subTest(manual=manual), self.assertRaises(ValueError):
                CrawlerRules(manual_entries=manual)
        with self.assertRaises(ValueError):
            CrawlerRules(manual_entries=[rule(rule_id=f"custom-{index}") for index in range(201)])
        with self.assertRaises(ValueError):
            CrawlerRules(manual_entries=[rule(tokens=tuple(f"token-{index}" for index in range(33)))])
