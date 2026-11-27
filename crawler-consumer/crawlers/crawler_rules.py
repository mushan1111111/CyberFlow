"""中心端非 Google UA 归类。规则文件只接受字面特征，后台手动规则追加到同一份匹配表。"""

import functools
import hashlib
import json
from pathlib import Path
import re


CATALOG = Path(__file__).with_name("non-google-crawlers.json")
AUTOMATION_BROWSERS = ("HeadlessChrome", "Lightpanda")
MAX_MANUAL_ENTRIES = 200


class CrawlerRules:
    def __init__(self, filename=CATALOG, manual_entries=None):
        path = Path(filename)
        if path.stat().st_size > 2 * 1024 * 1024:
            raise ValueError("库文件超过 2 MiB")
        raw = path.read_bytes()
        data = json.loads(raw.decode("utf-8-sig"))
        if not isinstance(data, dict) or type(data.get("version")) is not int or data["version"] != 1:
            raise ValueError("version 必须是 1")
        entries = data.get("entries")
        if not isinstance(entries, list) or len(entries) > 2000:
            raise ValueError("entries 必须是最多 2000 条的列表")
        manual = list(manual_entries or [])
        if len(manual) > MAX_MANUAL_ENTRIES:
            raise ValueError(f"手动 UA 规则最多 {MAX_MANUAL_ENTRIES} 条")
        rules, enabled, manual_enabled = self._compile(entries + manual, len(entries))
        self.rules = rules
        self.enabled_entries = enabled
        self.manual_entries = manual_enabled
        digest = hashlib.sha256(raw)
        if manual:
            canonical = json.dumps(manual, ensure_ascii=False, sort_keys=True, separators=(",", ":"))
            digest.update(b"\n" + canonical.encode("utf-8"))
        self.sha256 = digest.hexdigest()
        self.classify = functools.lru_cache(maxsize=8192)(self._classify)

    @staticmethod
    def _compile(entries, catalog_size):
        rules, ids, enabled, manual_enabled = [], set(), 0, 0
        for index, entry in enumerate(entries):
            manual = index >= catalog_size
            if not isinstance(entry, dict):
                raise ValueError("UA 规则条目必须是对象")
            key, name, tokens = entry.get("id"), entry.get("name"), entry.get("ua_tokens")
            if not isinstance(key, str) or not re.fullmatch(r"[a-z0-9][a-z0-9_-]{0,63}", key) or key in ids:
                raise ValueError("UA 规则 id 不合法或重复")
            ids.add(key)
            if not isinstance(name, str) or not name.strip() or len(name) > 128:
                raise ValueError("UA 规则名称必须是 1～128 字符的名称")
            active = entry.get("enabled", True)
            if not isinstance(active, bool):
                raise ValueError("UA 规则 enabled 必须是 true 或 false")
            if not isinstance(tokens, list) or not 1 <= len(tokens) <= 32:
                raise ValueError("UA 规则特征必须包含 1～32 个特征")
            state = "non_google"
            if manual:
                category = entry.get("category", "crawler")
                if category not in ("crawler", "tool"):
                    raise ValueError("手动 UA 规则类型必须是 crawler 或 tool")
                if category == "tool":
                    state = "tools"
            for token in tokens:
                if not isinstance(token, str) or not token or token != token.strip() or len(token) > 256:
                    raise ValueError("UA 特征必须是 1～256 字符的非空字面文本")
                if active:
                    # Only guard the token edges that are word characters, so tokens like "AHC/" still match.
                    leading = r"(?<![A-Za-z0-9_-])" if re.match(r"[A-Za-z0-9_-]", token) else ""
                    trailing = r"(?![A-Za-z0-9_-])" if re.match(r"[A-Za-z0-9_-]", token[-1]) else ""
                    pattern = re.compile(leading + re.escape(token) + trailing, re.I)
                    rules.append((len(token), key, pattern, name, state))
            enabled += active
            if manual and active:
                manual_enabled += 1
        return sorted(rules, key=lambda rule: (-rule[0], rule[1])), enabled, manual_enabled

    def _classify(self, agent):
        for _, _, pattern, name, state in self.rules:
            if pattern.search(agent):
                return name, state
        for name in AUTOMATION_BROWSERS:
            if re.search(r"(?<![A-Za-z0-9_-])" + name + r"/\d", agent, re.I):
                return name, "tools"
        if re.search(r"bot\b|spider|crawler|scanner", agent, re.I):
            return "其他爬虫/扫描器特征", "non_google"
        if re.search(r"curl/|wget/|python-requests/|python-httpx/|aiohttp/|Go-http-client/|libwww-perl", agent, re.I):
            return "自动化客户端", "tools"
        return "未识别", "unknown"
