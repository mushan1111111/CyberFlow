import asyncio
from datetime import date, datetime, time, timedelta, timezone

import aiohttp

from crawlers.admin_api_http import AdminApiError, has_next_page, page_items, request_admin_json
from crawlers.order_channel_crawler import ChannelBatch
from crawlers.order_crawler import payment_api_token
from crawlers.site_index_crawler import normalize_datetime, normalize_domain


BASE_URL = "https://c4partypay.com"
PAGE_SIZE = 15
BEIJING = timezone(timedelta(hours=8))
MERCHANT_FIELDS = ("tenant_name", "tenantName")
CHANNEL_FIELDS = ("down_channelName", "down_channel_name", "downChannelName", "pay_channel_name", "payment_channel", "channel")


def field_text(row, fields):
    return next((row[key].strip() for key in fields if isinstance(row.get(key), str) and row[key].strip()), "")


def channel_row(raw, submitted):
    if not any(key in raw for key in CHANNEL_FIELDS):
        raise AdminApiError("C4PartyPay 返回的订单缺少通道字段，未保存通道数据")
    channel = field_text(raw, CHANNEL_FIELDS)
    if not channel:
        return None
    try:
        remote_id = int(raw.get("id") or raw["order_id"])
        domain = normalize_domain(raw.get("product_host"))
        order_number = str(raw.get("orderSn") or "").strip()
        if not 0 < remote_id <= 9223372036854775807:
            raise ValueError()
        if len(domain) > 255 or len(order_number) > 128 or len(channel) > 100:
            raise ValueError()
    except (KeyError, TypeError, ValueError) as error:
        raise AdminApiError("C4PartyPay 返回无效订单 ID、时间或匹配字段，未保存通道数据") from error
    if not domain or not order_number:
        return None
    return {"remote_id": remote_id, "submitted_at": submitted, "domain": domain,
            "merchant_order_num": order_number, "payment_channel": channel, "platform_order_num": ""}


class AsyncC4ChannelCrawler:
    def __init__(self, account, password, merchants, start_date="", on_retry=None):
        self.account = account
        self.password = password
        self.merchants = frozenset(merchants)
        self.start_date = start_date
        self.on_retry = on_retry

    async def run(self, since=None):
        end = datetime.now(BEIJING).replace(tzinfo=None, microsecond=0)
        try:
            first_day = date.fromisoformat(self.start_date) if self.start_date else end.date()
            baseline = start = datetime.combine(first_day, time.min)
            if since:
                overlap = datetime.fromisoformat(since) - timedelta(minutes=30)
                start = max(start, overlap) if self.start_date else overlap
        except (ValueError, TypeError, OverflowError) as error:
            raise AdminApiError("C4PartyPay 起始日期或增量游标无效，未推进通道游标") from error
        if start > end:
            raise AdminApiError("C4PartyPay 起始时间晚于当前北京时间，未推进通道游标")
        async with aiohttp.ClientSession(
            timeout=aiohttp.ClientTimeout(total=60, sock_connect=15, sock_read=45),
        ) as client:
            login = await request_admin_json(
                client, "post", f"{BASE_URL}/platformapi/login/account", allow_redirects=False,
                json={"account": self.account, "password": self.password, "googleCode": "", "terminal": 1},
                on_retry=self.on_retry,
            )
            token = payment_api_token(login)
            if not token:
                raise AdminApiError("C4PartyPay 登录未返回令牌，请检查账号、密码或平台验证要求")
            headers = {"token": token, "Referer": f"{BASE_URL}/platform/payment/order_lists"}
            rows, pages, latest = await self._fetch_channels(client, headers, start, end)
        watermark = max(since or baseline.isoformat(sep=" "), latest)
        return ChannelBatch(rows, watermark, pages)

    async def _fetch_channels(self, client, headers, start, end):
        page, received, selected, seen_pages, rows, latest = 1, 0, 0, set(), {}, ""
        start_text, end_text = start.isoformat(sep=" "), end.isoformat(sep=" ")
        params = {"order_sn_ab": 1, "order_sn_fuzzy": "false", "start_time": start_text, "end_time": end_text,
                  "page_size": PAGE_SIZE}
        while True:
            if self.on_retry:
                await self.on_retry(f"C4PartyPay 通道同步：正在读取订单第 {page} 页")
            data = await request_admin_json(
                client, "get", f"{BASE_URL}/platformapi/pay.pay_order/lists", headers=headers,
                params={**params, "page_no": page}, allow_redirects=False, allow_list=True,
                on_retry=self.on_retry,
            )
            if isinstance(data, list):
                data = {"data": data}
            items = page_items(data)
            received += len(items)
            signature = tuple(str(item.get("id") or item.get("order_id") or "") for item in items)
            if signature and signature in seen_pages:
                raise AdminApiError("C4PartyPay 返回重复订单页，未推进通道游标")
            seen_pages.add(signature)
            for item in items:
                submitted = normalize_datetime(item.get("create_time"))
                if not submitted or not start_text <= submitted <= end_text:
                    raise AdminApiError("C4PartyPay 返回缺少创建时间或超出请求时间范围的订单，未推进通道游标")
                latest = max(latest, submitted)
                if field_text(item, MERCHANT_FIELDS) not in self.merchants:
                    continue
                selected += 1
                row = channel_row(item, submitted)
                if row:
                    existing = rows.setdefault(row["remote_id"], row)
                    if existing != row:
                        raise AdminApiError("C4PartyPay 返回冲突订单 ID，未保存通道数据")
            if not has_next_page(data, len(items), page, PAGE_SIZE, received):
                if self.on_retry:
                    await self.on_retry(f"C4PartyPay 拉取汇总：平台返回 {received} 行，名单命中 {selected} 行，已过滤 {received-selected} 行，可用于补充通道 {len(rows)} 行")
                return list(rows.values()), page, latest
            page += 1
            await asyncio.sleep(0.3)
