"""Aggregate the existing LogPilot center inbox without retrieving raw access logs."""

import gzip
import json
import re
from collections import Counter, defaultdict
from datetime import date, timedelta
from pathlib import Path

from crawlers.crawler_rules import CrawlerRules


REPORT_NAME = re.compile(r"(?:(.+)__)?(\d{4}-\d{2}-\d{2})\.json\.gz\Z")
AUTOMATED = {"non_google", "tools"}


class LogPilotReportError(ValueError):
    pass


def _discover(inbox, start, end):
    if not inbox.is_dir():
        raise LogPilotReportError("LogPilot 日报目录不可用，请检查 LOGPILOT_INBOX_DIR 挂载")
    selected = {}
    for path in inbox.rglob("*.json.gz"):
        match = REPORT_NAME.fullmatch(path.name)
        if not match or not path.is_file():
            continue
        machine, day = match.groups()
        if not start <= day <= end:
            continue
        machine = machine or path.parent.name
        key = (day, machine)
        if key in selected:
            raise LogPilotReportError(f"{day} 的 {machine} 有重复日报，请保留一份后重试")
        selected[key] = path

    missing = (date.fromisoformat(start) + timedelta(days=offset)
               for offset in range((date.fromisoformat(end) - date.fromisoformat(start)).days + 1))
    present = {day for day, _ in selected}
    absent = next((day for day in missing if day.isoformat() not in present), None)
    if absent is not None:
        raise LogPilotReportError(f"{absent} 没有已下载的 LogPilot 日报，请检查日期和日报目录")
    return sorted(selected.items())


def _count(fields, key):
    value = fields.get(key, 0)
    if type(value) is not int or value < 0:
        raise ValueError(f"{key} 必须为非负整数")
    return value


SITE_METRICS = ("requests", "botRequests", "cartRequests", "checkoutRequests", "orderCompletedRequests")


def _site_counts(site, traffic, rules):
    counts = Counter()
    counts["requests"] += _count(site, "requests")
    # An empty UA map is an older report without raw UA counts; keep the collector's groups then.
    has_ua = bool(site.get("ua_200"))
    for group in (site.get("crawler_focus") or {}).get("groups", []):
        state = group.get("state") or "unknown"
        if state.startswith("google_") or not has_ua:
            count = _count(group.get("statuses") or {}, "200")
            traffic[state, group.get("family") or "未命名"] += count
            if state.startswith("google_") or state in AUTOMATED:
                counts["botRequests"] += count

    if has_ua:
        for agent, count in site["ua_200"].items():
            if type(count) is not int or count < 0:
                raise ValueError("UA 请求量必须为非负整数")
            family, state = rules.classify(agent)
            traffic[state, family] += count
            if state in AUTOMATED:
                counts["botRequests"] += count

    if "funnel_by_ua" in site:
        events = (funnel for agent, funnel in site["funnel_by_ua"].items()
                  if rules.classify(agent)[1] == "unknown")
    else:
        # Older reports carry the collector's prefiltered totals.
        events = [site.get("funnel") or {}]
    for event in events:
        counts["cartRequests"] += _count(event, "add_to_cart")
        counts["checkoutRequests"] += _count(event, "checkout_views")
        counts["orderCompletedRequests"] += _count(event, "order_received_hits")
    return counts


def analyze_logpilot_inbox(inbox, start, end, manual_rules=None):
    """Read each compressed server/day report once and retain aggregate values only."""
    files = _discover(Path(inbox), start, end)
    try:
        rules = CrawlerRules(manual_entries=manual_rules)
    except (OSError, ValueError) as error:
        raise LogPilotReportError(f"UA 规则库无法加载：{error}") from error
    traffic = Counter()
    sites = defaultdict(Counter)
    daily = defaultdict(Counter)
    coverage = Counter()
    timezones = set()
    machines = set()

    for (day, machine), path in files:
        try:
            with gzip.open(path, "rt", encoding="utf-8-sig") as source:
                report = json.load(source)
            if not isinstance(report, dict) or report.get("date") != day or not isinstance(report.get("servers"), list):
                raise ValueError("日期与文件名不符，或缺少 LogPilot 站点列表")
            if report.get("demo"):
                raise ValueError("该文件是演示日报")
            timezones.add(report.get("timezone") or "未注明")
            machines.add(machine)
            if report.get("period_status") != "closed":
                coverage["openReports"] += 1
            day_counts = daily[day]
            site_ids = set()
            for site in report["servers"]:
                domain = site["id"].strip()
                if not domain or domain in site_ids:
                    raise ValueError("站点标识为空或重复")
                site_ids.add(domain)
                coverage["siteDays"] += 1
                day_counts["siteDays"] += 1
                if not site.get("ok"):
                    coverage["incompleteSiteDays"] += 1
                if "funnel_by_ua" not in site:
                    coverage["legacySiteDays"] += 1
                counts = _site_counts(site, traffic, rules)
                sites[machine, domain].update(counts)
                day_counts.update(counts)
        except (OSError, EOFError, ValueError, TypeError, KeyError, AttributeError) as error:
            raise LogPilotReportError(f"无法读取 LogPilot 日报 {path.name}：{error}") from error
        finally:
            # Release the per-file IP and request details before opening the next file.
            report = None

    if len(timezones) != 1:
        raise LogPilotReportError("选定日报使用了不同时区，请按同一时区的日期范围分析")
    site_rows = [{"machine": machine, "domain": domain, "requests": counts["requests"],
                  "botRequests": counts["botRequests"], "cartRequests": counts["cartRequests"],
                  "checkoutRequests": counts["checkoutRequests"],
                  "orderCompletedRequests": counts["orderCompletedRequests"]}
                 for (machine, domain), counts in sorted(sites.items(), key=lambda item: (
                     -item[1]["checkoutRequests"], -item[1]["cartRequests"], item[0]))]
    return {
        "source": "logpilot",
        "timezone": next(iter(timezones)),
        "files": len(files),
        "machines": len(machines),
        "sourceRows": sum(row["requests"] for row in site_rows),
        "siteDays": coverage["siteDays"],
        "legacySiteDays": coverage["legacySiteDays"],
        "incompleteSiteDays": coverage["incompleteSiteDays"],
        "openReports": coverage["openReports"],
        "ruleEntries": rules.enabled_entries,
        "ruleManualEntries": rules.manual_entries,
        "ruleSha256": rules.sha256,
        "sites": site_rows,
        "daily": [{"date": day, **{metric: counts[metric] for metric in SITE_METRICS},
                   "siteDays": counts["siteDays"]}
                  for day, counts in sorted(daily.items())],
        "traffic": [{"category": state, "family": family, "requests": count}
                    for (state, family), count in sorted(traffic.items(), key=lambda item: (-item[1], item[0]))
                    if count],
    }
