"""
订单爬虫执行器 —— 通过支付平台 API 异步获取订单数据。

本模块使用 aiohttp 实现异步 HTTP 客户端，步骤为：
1. 登录支付平台获取 JWT Bearer Token
2. 分页拉取订单列表，按 order_id 增量跳过已爬取的订单
3. 过滤测试订单（测试渠道、测试卡号）
4. 返回订单列表和新的最大 order_id 游标

支持增量爬取，通过 since_order_id 参数只获取新增订单。
"""

import asyncio
from datetime import datetime, timedelta
import aiohttp
from loguru import logger
from crawlers.admin_api_http import AdminApiError, request_admin_json
from crawlers.site_index_crawler import normalize_domain, normalize_datetime


def payment_api_token(data) -> str | None:
    if not isinstance(data, dict):
        return None
    payload = data.get("data")
    for source in (payload, data):
        if isinstance(source, dict):
            for key in ("token", "access_token"):
                token = source.get(key)
                if isinstance(token, str) and token.strip():
                    return token.strip()
    return None


class AsyncOrderCrawler:
    """异步订单爬虫 —— 从支付平台 API 获取订单数据。

    通过 HTTP API 登录支付平台，按 order_id 增量分页拉取订单，
    自动过滤测试数据，返回结构化订单列表和最新游标值。
    """

    def __init__(
        self,
        base_url: str,
        verify_ssl: bool = True,
        page_size: int = 100,
        filter_card_number_exclude: list[str] | None = None,
        on_retry=None,
        backfill_order_numbers=False,
        merchant_identity=False,
        since_time=None,
    ):
        """初始化 AsyncOrderCrawler，客户端和令牌初始为空。"""
        self.base_url = base_url.rstrip("/")
        self.verify_ssl = verify_ssl
        self.page_size = page_size
        self.on_retry = on_retry
        self.backfill_order_numbers = backfill_order_numbers
        self.order_number_rows = {}
        self.merchant_identity = merchant_identity
        self.since_time = since_time
        self.time_watermark = since_time or "1970-01-01 00:00:00"
        self.filter_card_number_exclude = filter_card_number_exclude or [
            "400000******0000",
            "411111******1111",
            "411111111111",
        ]
        self.client: aiohttp.ClientSession | None = None
        self.token: str | None = None
        self.api_prefix = "tenantapi"

    async def login(self, username: str, password: str) -> str:
        """登录支付平台，获取 JWT Bearer Token。

        向支付平台登录接口发送 POST 请求，
        使用用户名/密码认证，从响应中提取 access_token。

        参数:
            username (str): 支付平台用户名
            password (str): 支付平台密码

        返回:
            str: JWT 访问令牌

        异常:
            Exception: 登录失败时抛出，不包含账号密码或响应体
        """
        payload = {"account": username, "password": password, "googleCode": "", "terminal": 1}
        last_response = None

        for api_prefix in ("tenantapi", "platformapi"):
            data = await request_admin_json(
                self.client, "post", f"{self.base_url}/{api_prefix}/login/account",
                json=payload, on_retry=self.on_retry, validate_business=False,
            )
            last_response = data
            token = payment_api_token(data)
            if token:
                self.api_prefix = api_prefix
                self.token = token
                logger.success(f"🔓 Order crawler logged in via {api_prefix}")
                return self.token

            if not self._should_try_next_login(last_response):
                break

        raise AdminApiError("支付平台登录失败：未返回有效令牌，请检查账号、密码或平台验证要求")

    def _should_try_next_login(self, data) -> bool:
        if not isinstance(data, dict):
            return False
        msg = str(data.get("msg", "")).lower()
        return "account is not exists" in msg or "account is not exist" in msg

    def _headers(self):
        """构建带 Bearer Token 的请求头字典。

        返回:
            dict: 包含 Authorization 头的字典
        """
        return {"Authorization": f"Bearer {self.token}", "token": self.token}

    def _list_items(self, data) -> list[dict]:
        """兼容支付 API 的不同分页返回结构。"""
        if isinstance(data, list):
            return [item for item in data if isinstance(item, dict)]
        if not isinstance(data, dict):
            return []

        payload = data.get("data", {})
        if isinstance(payload, list):
            return [item for item in payload if isinstance(item, dict)]
        if isinstance(payload, dict):
            for key in ("lists", "items", "data", "list", "rows", "records"):
                value = payload.get(key)
                if isinstance(value, list):
                    return [item for item in value if isinstance(item, dict)]

        for key in ("lists", "items", "data", "list", "rows", "records"):
            value = data.get(key)
            if isinstance(value, list):
                return [item for item in value if isinstance(item, dict)]

        return []

    @staticmethod
    def _has_order_list(data) -> bool:
        if isinstance(data, list):
            return all(isinstance(item, dict) for item in data)
        if not isinstance(data, dict):
            return False
        payload = data.get("data")
        if isinstance(payload, list):
            return all(isinstance(item, dict) for item in payload)
        for source in (payload, data):
            if isinstance(source, dict):
                for key in ("lists", "items", "data", "list", "rows", "records"):
                    if isinstance(source.get(key), list):
                        return all(isinstance(item, dict) for item in source[key])
        return False

    def _has_next_page(self, data, item_count: int, page: int) -> bool:
        if isinstance(data, dict):
            payload = data.get("data", {})
            if isinstance(payload, dict):
                if isinstance(payload.get("has_more"), bool):
                    return payload["has_more"]
                current = payload.get("current_page", page)
                last = payload.get("last_page")
                if isinstance(last, int):
                    return int(current) < last
                count, size = payload.get("count"), payload.get("page_size", self.page_size)
                try:
                    if count is not None and int(size) > 0:
                        return page * int(size) < int(count)
                except (TypeError, ValueError):
                    pass
        return item_count >= self.page_size

    def _order_id(self, item: dict) -> int:
        value = item.get("id") or item.get("order_id") or 0
        try:
            return int(value)
        except (TypeError, ValueError):
            return 0

    async def fetch_orders(self, since_order_id: str = "0") -> tuple[list[dict], str]:
        """增量分页获取订单列表。

        按支付平台返回的分页顺序拉取，跳过 order_id <= since_order_id 的已处理订单。
        过滤规则：
        - 渠道名包含 "测试"、"ig-3"、"test-mutiwp" 的测试订单
        - 卡号为 "400000******0000" 或 "411111******1111" 的测试卡

        参数:
            since_order_id (str): 上次爬取的最大订单 ID（默认 "0"）

        返回:
            tuple[list[dict], str]:
                - list[dict]: 过滤后的新订单记录列表
                - str: 新的最大订单 ID（作为下次增量爬取的起点）
        """
        if self.merchant_identity:
            return await self._fetch_merchant_orders(since_order_id)
        results = []
        page = 1
        current_max_id = int(since_order_id)
        since_id = int(since_order_id)
        skipped_by_cursor = 0
        skipped_by_card = 0
        skipped_by_channel = 0

        logger.info(
            f"🧭 Order crawl request: base={self.base_url}, api={self.api_prefix}, "
            f"page_size={self.page_size}, since_id={since_order_id}"
        )

        while True:
            url = f"{self.base_url}/{self.api_prefix}/pay.pay_order/lists"
            params = {
                "page_no": page,
                "page_size": self.page_size,
            }
            data = await request_admin_json(
                self.client, "get", url, headers=self._headers(), params=params,
                on_retry=self.on_retry, allow_list=True,
            )
            if not self._has_order_list(data):
                raise AdminApiError(f"支付平台第 {page} 页缺少有效订单列表，已停止同步，未推进游标")
            items = self._list_items(data)
            code = data.get("code") if isinstance(data, dict) else None
            msg = data.get("msg") if isinstance(data, dict) else None
            payload = data.get("data") if isinstance(data, dict) else None
            payload_keys = list(payload.keys()) if isinstance(payload, dict) else type(payload).__name__
            logger.info(
                f"📥 Order page {page} response: code={code}, "
                f"msg={msg!r}, data={payload_keys}, items={len(items)}"
            )
            if not items and msg:
                logger.warning(f"⚠️ Order page {page} returned no items: {msg}")
            if not items:
                break

            page_max_id = 0
            for item in items:
                order_id = self._order_id(item)
                page_max_id = max(page_max_id, order_id)
                merchant = str(item.get("orderSn") or "").strip()
                if merchant and order_id:
                    self.order_number_rows[order_id] = merchant

                # 增量游标只负责判断订单是否已经同步。
                # 不要因为历史订单带有 productInfo 就再次加入增量结果，
                # 否则每次任务都会重复保存第一页的旧订单。
                if order_id <= since_id:
                    skipped_by_cursor += 1
                    continue

                # 游标推进到接口返回的最大订单 ID，即使该订单随后被过滤，
                # 避免测试订单或测试卡订单在每次增量任务中重复扫描。
                current_max_id = max(current_max_id, order_id)

                # 跳过测试渠道的订单
                channel = str(item.get("pay_channel_name") or item.get("channel", "")).lower()
                if any(t in channel for t in ["测试", "ig-3", "test-mutiwp"]):
                    skipped_by_channel += 1
                    continue

                # 跳过测试卡号
                card_no = str(item.get("cardNumber") or item.get("card_no", ""))
                if card_no in self.filter_card_number_exclude:
                    skipped_by_card += 1
                    continue

                results.append(item)

            # 支付平台按订单 ID 倒序返回。当前页最大 ID 已不超过游标时，
            # 后续页面只会是更早的历史订单，可以安全停止分页。
            if not self.backfill_order_numbers and since_id > 0 and page_max_id <= since_id:
                break
            if page == 1 or page % 10 == 0:
                logger.info(f"📄 Order page {page}: {len(items)} items, accumulated={len(results)}")
            if not self._has_next_page(data, len(items), page):
                break
            page += 1
            await asyncio.sleep(0.1)  # 温和的请求间隔，避免触发限流

        logger.info(
            f"📦 Fetched {len(results)} orders (since_id={since_order_id}, new_max={current_max_id}, "
            f"skipped_cursor={skipped_by_cursor}, skipped_channel={skipped_by_channel}, "
            f"skipped_card={skipped_by_card})"
        )
        return results, str(current_max_id)

    async def _fetch_merchant_orders(self, legacy_cursor):
        """Read a time window; numeric API IDs never decide order inclusion."""
        cutoff = datetime.fromisoformat(self.since_time) - timedelta(minutes=30) if self.since_time else None
        previous_time = None
        seen_rows, orders = set(), {}
        filtered_out: list[tuple[str,str,str,str]] = []
        page, maximum_id, skipped = 1, max(0,self._order_id({"id":legacy_cursor})), 0
        while True:
            if self.on_retry:
                await self.on_retry(f"商户订单号同步：正在读取第 {page} 页")
            data = await request_admin_json(self.client, "get",
                f"{self.base_url}/{self.api_prefix}/pay.pay_order/lists",
                headers=self._headers(), params={"page_no":page,"page_size":self.page_size},
                on_retry=self.on_retry, allow_list=True)
            if not self._has_order_list(data):
                raise AdminApiError(f"支付平台第 {page} 页缺少有效订单列表，未推进商户订单时间游标")
            items = self._list_items(data)
            if not items and self._has_next_page(data, 0, page):
                raise AdminApiError("支付平台提前返回空订单页，未推进商户订单时间游标")
            times = []
            for item in items:
                submitted = normalize_datetime(item.get("create_time"))
                if not submitted:
                    raise AdminApiError("支付平台缺少有效订单创建时间，未推进商户订单时间游标")
                merchant = str(item.get("orderSn") or "").strip()
                domain = normalize_domain(item.get("product_host"))
                # Repeated rows may shift between live pages; source IDs are
                # deliberately excluded from the business identity.
                signature = (domain, merchant, submitted)
                current = datetime.fromisoformat(submitted)
                if previous_time and current > previous_time and signature not in seen_rows:
                    raise AdminApiError("支付平台未按创建时间倒序返回，未推进商户订单时间游标")
                previous_time = min(previous_time,current) if previous_time else current
                seen_rows.add(signature)
                times.append(current)
                self.time_watermark = max(self.time_watermark,submitted)
                maximum_id = max(maximum_id,self._order_id(item))
                if not merchant or not domain:
                    skipped += 1
                    continue
                if len(merchant)>128 or len(domain)>255:
                    raise AdminApiError("支付平台商户订单号或域名过长，未推进商户订单时间游标")
                channel = str(item.get("pay_channel_name") or item.get("channel") or "").lower()
                card = item.get("cardNumber") or item.get("card_no") or item.get("card_number") or ""
                if any(term in channel for term in ("测试","ig-3","test-mutiwp")) or card in self.filter_card_number_exclude:
                    filtered_out.append((merchant, submitted, channel or "无通道", card or "无卡号"))
                    continue
                if cutoff and current < cutoff:
                    continue
                # A merchant order number may be reused across payment attempts
                # (and even across unrelated orders on the same site).  The
                # platform's transactionId is the only stable per-attempt
                # identity, so include it when present to avoid collapsing a
                # paid order into a later failed retry that shares the number.
                transaction_id = str(item.get("transactionId") or "").strip()
                key = (domain, merchant, transaction_id) if transaction_id else (domain, merchant)
                candidate = {**item,"create_time":submitted,"orderSn":merchant,"product_host":domain,"transactionId":transaction_id}
                if key not in orders or submitted > orders[key]["create_time"]:
                    orders[key] = candidate
            if not items or not self._has_next_page(data,len(items),page) or (cutoff and times and min(times)<cutoff):
                break
            page += 1
            await asyncio.sleep(0.1)
        if filtered_out and self.on_retry:
            preview = "; ".join(f"单号={m} 时间={t} 通道={c} 卡号={k}" for m,t,c,k in filtered_out[:20])
            await self.on_retry(f"已按测试通道/排除卡号过滤 {len(filtered_out)} 笔订单：{preview}")
        logger.info(f"Merchant order sync: pages={page}, unique_orders={len(orders)}, missing_identity={skipped}")
        if skipped and self.on_retry:
            await self.on_retry(f"已跳过 {skipped} 条缺少商户订单号或站点的记录，未使用接口数字 ID 代替")
        return list(orders.values()),str(maximum_id)

    async def run(self, username: str, password: str, since_order_id: str = "0") -> tuple[list[dict], str]:
        """执行完整的订单爬取流程。

        创建 aiohttp Session（遵循平台 SSL 校验配置，60 秒超时），
        依次执行登录、增量拉取订单。

        参数:
            username (str): 支付平台用户名
            password (str): 支付平台密码
            since_order_id (str): 增量爬取起点订单 ID（默认 "0"）

        返回:
            tuple[list[dict], str]: (订单记录列表, 新的最大订单 ID 游标)
        """
        self.client = aiohttp.ClientSession(
            connector=aiohttp.TCPConnector(ssl=self.verify_ssl, force_close=True),
            timeout=aiohttp.ClientTimeout(total=60, sock_connect=15, sock_read=45),
        )
        try:
            await self.login(username, password)
            records, new_cursor = await self.fetch_orders(since_order_id)
            return records, new_cursor
        finally:
            await self.client.close()
