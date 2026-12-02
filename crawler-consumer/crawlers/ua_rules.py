"""手动 UA 规则：后台写入 crawler_runtime_config，消费者和命令行按同一格式读取。"""

import json

RULE_GROUP = "uaRules"
RULE_KEY = "entries"
MAX_ENTRIES = 200


class UaRuleConfigError(ValueError):
    pass


def parse_entries(value):
    """Return the stored rule list; an absent or blank value means no manual rules."""
    if value is None:
        return []
    if isinstance(value, (bytes, bytearray)):
        value = value.decode("utf-8")
    if isinstance(value, str):
        text = value.strip()
        if not text:
            return []
        try:
            value = json.loads(text)
        except json.JSONDecodeError as error:
            raise UaRuleConfigError("UA 规则配置不是有效 JSON") from error
    if not isinstance(value, list):
        raise UaRuleConfigError("UA 规则配置必须是数组")
    if len(value) > MAX_ENTRIES:
        raise UaRuleConfigError(f"手动 UA 规则最多 {MAX_ENTRIES} 条")
    return value
