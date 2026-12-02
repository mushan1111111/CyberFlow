"""Compare daily IP/card identities without changing platform validity flags."""
from __future__ import annotations
import ipaddress
import re
from datetime import datetime, timedelta, timezone
from collections import defaultdict
from typing import Any, Iterable

BUSINESS_TIMEZONE = timezone(timedelta(hours=8))


def absolute_order_time(row: dict) -> datetime:
    value = row.get("create_time")
    if not isinstance(value, datetime):
        value = datetime.fromisoformat(str(value or "").strip().replace("Z", "+00:00"))
    if value.tzinfo is None:
        value = value.replace(tzinfo=BUSINESS_TIMEZONE)
    return value.astimezone(timezone.utc)


def anchored_24h_ip_card_groups(rows: Iterable[dict], mode: str) -> list[list[dict]]:
    """Group within group/site/merchant using a fixed 24h anchor, not midnight.

    All candidate history must be supplied before filtering report dates. A
    duplicate does not extend expiry. Exactly 24h starts another window. OR
    links active groups transitively; merging keeps the earliest anchor.
    """
    if mode not in {"OR", "AND"}:
        raise ValueError("mode must be OR or AND")
    records = sorted(list(rows), key=lambda r: (absolute_order_time(r), int(r.get("id") or 0)))
    active = defaultdict(list)
    finished = []
    for row in records:
        now = absolute_order_time(row)
        host = str(row.get("product_host") or "").strip().lower().removeprefix("www.")
        merchant = str(row.get("merchant_order_num") or "").strip()
        scope = str(row.get("user_group") or "").strip().upper(), host, merchant
        ip = normalize_customer_ip(row.get("customer_ip"))
        card = re.sub(r"[\s-]+", "", str(row.get("card_number") or "")).upper().replace("X", "*")
        if not re.match(r"^[0-9]", card):
            card = ""
        tokens = {("pair", ip, card)} if mode == "AND" and ip and card else set()
        if mode == "OR":
            tokens = {(kind, value) for kind, value in (("ip", ip), ("card", card)) if value}
        if not all(scope):
            tokens = set()
        live = []
        for group in active[scope]:
            if now - group["anchor"] >= timedelta(hours=24):
                finished.append(group["rows"])
            else:
                live.append(group)
        matches = [group for group in live if group["tokens"] & tokens]
        if not matches:
            live.append({"anchor": now, "tokens": tokens, "rows": [row]})
        else:
            first = min(matches, key=lambda group: group["anchor"])
            first["tokens"].update(tokens)
            first["rows"].append(row)
            for other in matches:
                if other is not first:
                    first["tokens"].update(other["tokens"])
                    first["rows"].extend(other["rows"])
                    live = [group for group in live if group is not other]
        active[scope] = live
    finished.extend(group["rows"] for groups in active.values() for group in groups)
    order = lambda r: (absolute_order_time(r), int(r.get("id") or 0))
    return sorted((sorted(group, key=order) for group in finished), key=lambda group: order(group[0]))


def normalize_customer_ip(value: Any) -> str:
    try:
        address = ipaddress.ip_address(str(value or "").strip())
        if isinstance(address, ipaddress.IPv6Address) and address.ipv4_mapped:
            address = address.ipv4_mapped
        return str(address)
    except ValueError:
        return ""


def customer_ip_from_order(row: dict) -> str | None:
    # Confirmed payment API field. Never use country or proxy/request headers.
    return normalize_customer_ip(row.get("customer_ip")) or None


def daily_ip_card_groups(rows: Iterable[dict], mode: str, *, within_site: bool = True, within_merchant: bool = False) -> list[list[dict]]:
    """OR uses transitive links; AND requires both nonempty IP and card.

    Input timestamps must already use the project's business time standard.
    Missing identifiers never act as a shared value. Keep platform is_valid
    intact; callers decide whether to restrict the candidate population.
    """
    if mode not in {"OR", "AND"}:
        raise ValueError("mode must be OR or AND")
    records = list(rows)
    parents = list(range(len(records)))
    seen = {}
    def root(i):
        while parents[i] != i:
            parents[i] = parents[parents[i]]
            i = parents[i]
        return i
    for i, row in enumerate(records):
        host = str(row.get("product_host") or "").strip().lower().removeprefix("www.")
        merchant = str(row.get("merchant_order_num") or "").strip()
        scope = (str(row.get("create_time") or "")[:10], str(row.get("user_group") or "").strip().upper(),
                 host if within_site or within_merchant else "", merchant if within_merchant else "")
        ip = normalize_customer_ip(row.get("customer_ip"))
        card = re.sub(r"[\s-]+", "", str(row.get("card_number") or "")).upper().replace("X", "*")
        if not re.match(r"^[0-9]", card):
            card = ""
        tokens = [("pair", ip, card)] if mode == "AND" and ip and card else []
        if mode == "OR":
            tokens = [(kind, value) for kind, value in (("ip", ip), ("card", card)) if value]
        if not scope[0] or not scope[1] or ((within_site or within_merchant) and not host) or (within_merchant and not merchant):
            tokens = []
        for token in tokens:
            key = scope, token
            if key in seen:
                parents[root(i)] = root(seen[key])
            else:
                seen[key] = i
    groups = defaultdict(list)
    for i, row in enumerate(records):
        groups[root(i)].append(row)
    def order(row):
        return str(row.get("create_time") or ""), int(row.get("id") or 0)
    return sorted((sorted(group, key=order) for group in groups.values()), key=lambda group: order(group[0]))
