"""Timestamp-incremental channel reads; payment orders remain authoritative."""
import asyncio
from dataclasses import dataclass
from datetime import datetime, timedelta

import aiohttp

from crawlers.admin_api_http import AdminApiError, request_admin_json, page_items, page_total, has_next_page
from crawlers.site_crawler import AsyncSiteCrawler
from crawlers.site_index_crawler import normalize_domain, normalize_datetime


@dataclass
class ChannelBatch:
    rows: list[dict]
    watermark: str
    pages: int
    total: int | None = None


def channel_matches(rows):
    candidates = {}
    for row in rows:
        if row["merchant_order_num"] and row["domain"] and row["payment_channel"]:
            candidates.setdefault((row["domain"], row["merchant_order_num"]), set()).add(
                (row["payment_channel"], row["platform_order_num"]))
    result, ambiguous = {}, 0
    for key, values in candidates.items():
        channels = {value[0] for value in values}
        if len(channels) != 1:
            ambiguous += 1
            continue
        numbers = {value[1] for value in values}
        result[key] = (next(iter(channels)), next(iter(numbers)) if len(numbers) == 1 else "")
    return result, ambiguous


class AsyncOrderChannelCrawler(AsyncSiteCrawler):
    def __init__(self, *args, on_page=None, **kwargs):
        super().__init__(*args, **kwargs)
        self.on_page = on_page

    @staticmethod
    def normalize_row(row):
        try:
            remote_id = int(row["id"])
            submitted = normalize_datetime(row["submit_date"])
            merchant = str(row["shop_order_num"] or "").strip()
            domain = normalize_domain(row["domain"])
            channel = str(row["paymentChannel"] or "").strip()
            number = str(row.get("platform_order_num") or "").strip()
            if not 0 < remote_id <= 9223372036854775807 or not submitted:
                raise ValueError()
            if len(merchant) > 128 or len(domain) > 255 or len(channel) > 100 or len(number) > 128:
                raise ValueError()
        except (KeyError, TypeError, ValueError) as error:
            raise AdminApiError("通道接口缺少有效 ID、提交时间或匹配字段，未推进通道游标") from error
        return {"remote_id": remote_id, "submitted_at": submitted, "domain": domain,
                "merchant_order_num": merchant, "payment_channel": channel, "platform_order_num": number}

    async def run(self, since=None, lookback_minutes=30):
        cutoff = datetime.fromisoformat(since) - timedelta(minutes=lookback_minutes) if since else None
        watermark = since or "1970-01-01 00:00:00"
        collected, received, page, previous_time = {}, 0, 1, None
        remote_total = None
        async with aiohttp.ClientSession(
            connector=aiohttp.TCPConnector(ssl=self.verify_ssl, force_close=True),
            timeout=aiohttp.ClientTimeout(total=60, sock_connect=15, sock_read=45),
        ) as self.client:
            await self.login()
            while True:
                if self.on_page:
                    await self.on_page(f"通道{'增量' if since else '首次基线'}：正在读取第 {page} 页")
                data = await request_admin_json(self.client, "get",
                    f"{self.base_url}/adminapi/order/getOrderList",
                    params={"page": page, "pageSize": self.page_size},
                    headers=self._headers(), on_retry=self.on_retry)
                items = page_items(data)
                total = page_total(data)
                if total is not None:
                    remote_total = total
                received += len(items)
                more = has_next_page(data, len(items), page, self.page_size, received)
                metadata = data.get("data")
                if isinstance(metadata, dict) and isinstance(metadata.get("has_more"), bool):
                    more = metadata["has_more"]
                page_times = []
                for raw in items:
                    row = self.normalize_row(raw)
                    submitted = datetime.fromisoformat(row["submitted_at"])
                    # Live inserts may shift a row onto the next page. Repeated
                    # IDs are harmless; genuinely unsorted new rows are unsafe.
                    if previous_time is not None and submitted > previous_time and row["remote_id"] not in collected:
                        raise AdminApiError("通道接口未按提交时间倒序返回，停止增量并保留原游标")
                    previous_time = min(previous_time, submitted) if previous_time else submitted
                    page_times.append(submitted)
                    watermark = max(watermark, row["submitted_at"])
                    collected[row["remote_id"]] = row
                # Include the entire boundary page and continue through ties.
                if not more or (cutoff and page_times and min(page_times) < cutoff):
                    break
                page += 1
                await asyncio.sleep(0.3)
        return ChannelBatch(list(collected.values()), watermark, page, remote_total)
