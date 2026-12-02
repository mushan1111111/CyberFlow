import json
import unittest

from crawlers.ua_rules import UaRuleConfigError, parse_entries


class UaRuleConfigTest(unittest.TestCase):
    def test_missing_or_blank_config_means_no_manual_rules(self):
        self.assertEqual([], parse_entries(None))
        self.assertEqual([], parse_entries(""))
        self.assertEqual([], parse_entries("   "))

    def test_json_text_and_raw_lists_are_accepted(self):
        entries = [{"id": "custom-probe", "name": "probe-image-size", "ua_tokens": ["probe-image-size"]}]
        self.assertEqual(entries, parse_entries(json.dumps(entries)))
        self.assertEqual(entries, parse_entries(json.dumps(entries).encode("utf-8")))
        self.assertEqual(entries, parse_entries(entries))

    def test_invalid_shapes_are_rejected(self):
        for value in ("{", '{"id": "x"}', "[]x"):
            with self.subTest(value=value), self.assertRaises(UaRuleConfigError):
                parse_entries(value)
        with self.assertRaises(UaRuleConfigError):
            parse_entries([{"id": f"custom-{index}"} for index in range(201)])
