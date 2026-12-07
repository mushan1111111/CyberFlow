"""
订单数据消费者 —— 监听 order.crawl 队列，执行订单数据增量爬取。

处理流程:
1. 从 RabbitMQ 消费任务消息（包含 task_id 和 payload）
2. 将任务状态更新为 RUNNING
3. 调用 AsyncOrderCrawler 登录支付平台，按时间增量拉取商户订单
4. 每条订单关联 site_info 表获取 admin_name、theme_name、product_category
5. 将订单数据 UPSERT 到 orders 表
6. 保存时间游标，数字 ID 只保留为兼容进度
7. 将任务状态更新为 SUCCESS 或 FAILED
8. 将执行结果发布到 task.result 交换机
"""

import time
import hashlib
from contextlib import asynccontextmanager
from urllib.parse import urlparse
from datetime import datetime, timezone
from loguru import logger
from consumers.base_consumer import BaseConsumer
from crawlers.order_crawler import AsyncOrderCrawler
from crawlers.order_channel_crawler import AsyncOrderChannelCrawler, channel_matches
from crawlers.c4_channel_crawler import AsyncC4ChannelCrawler, BASE_URL as C4_BASE_URL
from consumers.order_channel_cache import source_key, refresh_channel_cache
from crawlers.admin_api_http import AdminApiError
from crawlers.site_index_crawler import normalize_domain, normalize_datetime
from db.repository import CursorRepository, TaskCancelledError
from config import QUEUE_ORDER_CRAWL, EXCHANGE_TASKS
from config import VERIFY_SSL
import pika
import json

from consumers.order_identity import (
    parse_shipping_address,
    shipping_address_json,
)
from consumers.order_dedupe import refresh_dedupe_keys
from consumers.order_ip_card_identity import customer_ip_from_order


@asynccontextmanager
async def merchant_order_transaction(pool):
    async with pool.acquire() as conn:
        await conn.begin()
        try:
            yield conn
            await conn.commit()
        except BaseException:
            await conn.rollback()
            raise


class OrderConsumer(BaseConsumer):
    """订单数据爬取消费者 —— 继承自 BaseConsumer。

    监听 RabbitMQ 的 order.crawl 队列，执行订单数据的增量爬取。
    登录支付平台后按时间增量拉取订单，用站点与商户号识别记录并补全站点上下文，
    最后将结果写入 orders 表。

    参数:
        rabbitmq_url (str): RabbitMQ AMQP 连接 URL
    """

    def __init__(self, rabbitmq_url: str):
        """初始化 OrderConsumer。

        参数:
            rabbitmq_url (str): RabbitMQ AMQP 连接 URL
        """
        super().__init__(QUEUE_ORDER_CRAWL, rabbitmq_url)
        self.repo = CursorRepository()

    async def process(self, message: dict):
        """处理订单爬取任务的核心逻辑。

        参数:
            message (dict): 任务消息，格式为:
                {
                    "task_id": "任务ID",
                    "payload": {
                        "cursor": {
                            "max_order_id": "上一次爬取的最大订单ID"
                        }
                    }
                }

        异常:
            Exception: 任意异常均会记录失败状态并重新抛出
        """
        task_id = message["task_id"]
        payload = message["payload"]
        user_group = str(payload.get("user_group") or payload.get("userGroup") or "").strip()
        if not user_group or len(user_group) > 32 or not user_group.replace("_", "").replace("-", "").isalnum():
            raise ValueError("Order crawl task requires an existing site group")
        # 提取增量游标——上次爬取的最大订单 ID，默认为 "0"
        since_order_id = payload.get("cursor", {}).get("max_order_id", "0")

        await self.repo.connect()
        start = time.monotonic()

        try:
            await self.repo.reset_task_log(task_id)
            await self.append_task_log(
                self.repo, task_id,
                f"订单爬取开始：用户组={user_group}，按商户订单号识别订单",
            )
            await self.repo.wait_for_task_control(task_id)
            await self.repo.update_task_status(task_id, "RUNNING", progress=10, progress_message=f"正在连接 {user_group} 组支付平台")

            platform = payload.get("platform", {})
            strategy = payload.get("strategy", {})
            base_url = str(platform.get("baseUrl") or platform.get("base_url") or "").strip()
            username = str(platform.get("account") or platform.get("username") or "").strip()
            password = str(platform.get("password") or "").strip()
            if not base_url or not username or not password or password == "******":
                raise ValueError(f"{user_group} 组 Payment API 配置不完整")
            verify_ssl = _as_bool(platform.get("verifySsl", VERIFY_SSL))
            excluded_cards = strategy.get("filterCardNumberExclude") or []

            async def on_retry(message):
                await self.repo.wait_for_task_control(task_id)
                await self.append_task_log(self.repo, task_id, message)

            enrich_channels = (_as_bool(strategy.get("enrichPaymentChannel", False))
                               or (strategy.get("c4ChannelApi") or {}).get("enabled") is True)
            time_cursor_key = f"order_merchant_time_{user_group}"
            since_time = await self.repo.get_cursor(time_cursor_key)
            await self.append_task_log(self.repo,task_id,f"订单时间游标={since_time or '首次历史基线'}")
            if not since_time:
                await self.append_task_log(self.repo, task_id, "首次建立商户订单号基线：按组别、域名和商户号更新已有订单，数字 ID 不参与识别")
            crawler = AsyncOrderCrawler(
                base_url,
                verify_ssl=verify_ssl,
                page_size=int(strategy.get("pageSize", 100)),
                filter_card_number_exclude=excluded_cards,
                on_retry=on_retry,
                merchant_identity=True,
                since_time=since_time,
            )
            await self.append_task_log(
                self.repo, task_id,
                f"已连接支付平台，分页大小={crawler.page_size}，开始拉取订单",
            )
            await self.repo.update_task_progress(task_id, 35, "正在拉取增量订单")
            records, new_cursor = await crawler.run(username, password, since_order_id)
            await self.repo.wait_for_task_control(task_id)
            await self.append_task_log(self.repo, task_id,
                f"订单拉取完成：获取 {len(records)} 笔商户订单，时间游标={crawler.time_watermark}")

            # 将订单写入数据库，同时关联 site_info 表
            await self.repo.update_task_progress(task_id, 75, f"正在保存 {len(records)} 条订单")
            await self.append_task_log(self.repo, task_id, f"开始保存 {len(records)} 条订单及商品详情")
            saved_count = await self._save_orders(records, user_group)
            await self.repo.update_cursor(f"order_crawler_{user_group}", new_cursor)
            await self.repo.update_cursor(time_cursor_key, crawler.time_watermark)
            if enrich_channels:
                await self.repo.update_task_progress(task_id, 85, "旧订单已保存，正在按商户订单号补充支付通道")
                try:
                    await self._enrich_order_channels(user_group, strategy, task_id, on_retry)
                except AdminApiError as error:
                    await self.append_task_log(self.repo, task_id, f"旧接口订单已同步；通道补充未完成，下次重试：{error}")

            duration_ms = int((time.monotonic() - start) * 1000)
            await self.repo.update_task_status(
                task_id, "SUCCESS", rows_affected=saved_count, duration_ms=duration_ms
            )

            self._publish_result(task_id, "success", saved_count,
                                {"max_order_id": new_cursor}, duration_ms)
            await self.append_task_log(
                self.repo, task_id,
                f"订单同步成功：保存或更新 {saved_count} 笔商户订单，耗时 {duration_ms} ms",
            )
            logger.success(f"✅ Order crawl done: fetched={len(records)}, saved={saved_count}, cursor={new_cursor}")

        except TaskCancelledError as e:
            await self.append_task_log(self.repo, task_id, f"订单爬取已取消：{e}")
            logger.info(f"⏹️ Order crawl cancelled by operator: {task_id} ({e})")
            return
        except Exception as e:
            duration_ms = int((time.monotonic() - start) * 1000)
            await self.append_task_log(self.repo, task_id, f"订单爬取失败：{e}")
            await self.repo.update_task_status(
                task_id, "FAILED", error_msg=str(e), duration_ms=duration_ms
            )
            self._publish_result(task_id, "failed", 0, None, duration_ms, str(e))
            logger.error(f"❌ Order crawl failed: {e}")
            raise
        finally:
            await self.repo.close()

    async def _enrich_order_channels(self, user_group, strategy, task_id, on_retry):
        c4_platform = strategy.get("c4ChannelApi") or {}
        use_c4 = c4_platform.get("enabled") is True
        if use_c4:
            account, password = c4_platform.get("account"), c4_platform.get("password")
            if not account or not password or password == "******":
                await self.append_task_log(self.repo, task_id, "C4PartyPay 通道补充已跳过：请配置平台账号和密码")
                return
            configured_merchants = c4_platform.get("merchants")
            merchants = sorted({name.strip() for name in configured_merchants if isinstance(name, str) and name.strip()}) \
                if isinstance(configured_merchants, list) else []
            if not merchants:
                await self.append_task_log(self.repo, task_id, "C4PartyPay 通道补充已跳过：请在收入参数配置同步商户")
                return
            start_date = c4_platform.get("startDate") or ""
            crawler = AsyncC4ChannelCrawler(account, password, merchants, start_date, on_retry=on_retry)
            source = source_key(C4_BASE_URL, account, "c4-platform-tenant-allowlist", start_date, json.dumps(merchants, ensure_ascii=False))
        else:
            platform = strategy.get("channelPlatform", {})
            base_url = str(platform.get("baseUrl") or "").strip()
            username, password = platform.get("username"), platform.get("password")
            if not base_url or not username or not password or password == "******":
                await self.append_task_log(self.repo, task_id, "通道补充已跳过：请配置站点 Admin API 账号及通道接口地址")
                return
            crawler = AsyncOrderChannelCrawler(base_url, username, password,
                        verify_ssl=_as_bool(platform.get("verifySsl", True)),
                        page_size=int(strategy.get("pageSize", 100)), on_retry=on_retry, on_page=on_retry)
            source = source_key(base_url, username)
        message = await refresh_channel_cache(self.repo.pool, crawler, source)
        await self.append_task_log(self.repo, task_id, message)
        updates = []
        async with self.repo.pool.acquire() as conn:
            async with conn.cursor() as cur:
                await cur.execute(
                    "SELECT c.domain,c.merchant_order_num,c.payment_channel,c.platform_order_num FROM order_channel_cache c "
                    "WHERE c.source_key=%s AND EXISTS (SELECT 1 FROM orders o WHERE o.user_group=%s "
                    "AND o.merchant_order_num COLLATE utf8mb4_bin=c.merchant_order_num "
                    "AND LOWER(CASE WHEN LEFT(TRIM(o.product_host),4)='www.' THEN SUBSTRING(TRIM(o.product_host),5) "
                    "ELSE TRIM(o.product_host) END) COLLATE utf8mb4_bin=c.domain)", (source,user_group))
                cached = [dict(zip(("domain","merchant_order_num","payment_channel","platform_order_num"), row))
                          for row in await cur.fetchall()]
                matches, ambiguous = channel_matches(cached)
                await cur.execute("SELECT product_host,merchant_order_num,payment_channel,platform_order_num FROM orders "
                                  "WHERE user_group=%s AND merchant_order_num<>''", (user_group,))
                rows = await cur.fetchall()
                matched = 0
                for domain, merchant, old_channel, old_number in rows:
                    match = matches.get((normalize_domain(domain), merchant))
                    if match:
                        channel, number = match
                        matched += 1
                        if channel != old_channel or (number and number != old_number):
                            updates.append((channel, number, user_group, normalize_domain(domain), merchant))
                if updates:
                    await cur.executemany("UPDATE orders SET payment_channel=%s, "
                        "platform_order_num=COALESCE(NULLIF(%s,''),platform_order_num) "
                        "WHERE user_group=%s AND LOWER(CASE WHEN LEFT(TRIM(product_host),4)='www.' "
                        "THEN SUBSTRING(TRIM(product_host),5) ELSE TRIM(product_host) END) COLLATE utf8mb4_bin=%s "
                        "AND merchant_order_num COLLATE utf8mb4_bin=%s", list(dict.fromkeys(updates)))
        fields = "通道" if use_c4 else "通道与平台编号"
        await self.append_task_log(self.repo, task_id,
            f"通道补充完成：本组历史订单中缓存匹配 {matched} 笔，实际更新 {len(updates)} 笔，未命中缓存 {len(rows)-matched} 笔，歧义匹配键 {ambiguous} 个；仅更新{fields}")

    async def _save_orders(self, records: list[dict], user_group: str) -> int:
        """批量写入订单数据，关联 site_info 表补全站点上下文。

        对每条订单记录：
        1. 根据 product_host（域名）查询 site_info 表获取 admin_name、
           theme_name 和 product_category
        2. 使用 INSERT ... ON DUPLICATE KEY UPDATE 实现幂等写入，
           已存在的订单更新 amount 和 pay_status_text

        参数:
            records (list[dict]): 订单记录列表
        """
        logger.info(f"💾 Saving {len(records)} order records")
        saved_count = 0
        site_matched = 0
        affected_days: set[tuple[str, str]] = set()
        async with merchant_order_transaction(self.repo.pool) as conn:
            async with conn.cursor() as cur:
                for r in records:
                    # 根据订单的 product_host 查询站点上下文信息
                    product_host = self._normalize_domain(r.get("product_host"))
                    merchant = str(r.get("orderSn") or "").strip()
                    if not merchant or not product_host:
                        logger.warning(f"⚠️ 跳过缺少商户单号或域名的订单: orderSn={r.get('orderSn')!r} "
                                       f"product_host={r.get('product_host')!r} create_time={r.get('create_time')!r} "
                                       f"pay_channel={r.get('pay_channel_name') or r.get('channel')!r}")
                        continue
                    if len(merchant)>128 or len(product_host)>255:
                        raise ValueError("支付平台商户订单号或域名过长")
                    # A merchant order number may be reused across payment
                    # attempts, so the platform transactionId must participate
                    # in the identity; otherwise a paid order can be overwritten
                    # by a later failed retry sharing the same orderSn.
                    transaction_id = str(r.get("transactionId") or "").strip()
                    identity_material = product_host + "\x1f" + merchant
                    if transaction_id:
                        identity_material += "\x1f" + transaction_id
                    # aiomysql 0.2 calls a removed PyMySQL byte encoder. Pass
                    # hex text and let MySQL decode it into the BINARY key.
                    identity = hashlib.sha256(identity_material.encode()).hexdigest()
                    admin_name = ""
                    theme_name = ""
                    product_category = ""
                    site_tag = 0
                    site_user_group = ""
                    if product_host:
                        await cur.execute(
                            """SELECT admin_name, user_group, theme_name, product_category, site_tag
                               FROM site_info
                               WHERE LOWER(CASE WHEN LEFT(site_domain, 4) = 'www.'
                                   THEN SUBSTRING(site_domain, 5) ELSE site_domain END)=%s
                               LIMIT 1""",
                            (product_host.lower(),),
                        )
                        site_row = await cur.fetchone()
                        if not site_row:
                            await cur.execute(
                                """SELECT admin_name, user_group, theme_name, product_category, site_tag
                                   FROM retired_site_info WHERE site_domain=%s""",
                                (product_host.lower(),),
                            )
                            site_row = await cur.fetchone()
                        if site_row:
                            admin_name, site_user_group, theme_name, product_category, site_tag = site_row
                            site_matched += 1

                    # The site master table is the source of truth for group display.
                    # The task group is only a fallback for an order whose site has not
                    # yet been mirrored locally.
                    effective_user_group = site_user_group or user_group
                    await cur.execute("SELECT create_time FROM orders WHERE user_group=%s AND merchant_identity_key=UNHEX(%s) FOR UPDATE",
                                      (effective_user_group,identity))
                    previous = await cur.fetchone()
                    incoming_time = normalize_datetime(r.get("create_time"))
                    if previous and previous[0]:
                        previous_time = normalize_datetime(previous[0])
                        if incoming_time and previous_time and incoming_time < previous_time:
                            continue
                        if previous_time:
                            affected_days.add((effective_user_group,previous_time[:10]))
                    product_info = self._product_info_json(r.get("productInfo", r.get("product_info")))
                    raw_shipping_address = r.get("shippingAddress", r.get("shipping_address"))
                    shipping_address = shipping_address_json(raw_shipping_address)
                    address = parse_shipping_address(raw_shipping_address)
                    shipping_email = r.get("shipping_email") or address.get("email")
                    customer_country = (
                        r.get("customer_ip_country")
                        or r.get("billing_address_country")
                        or address.get("country")
                    )
                    order_day = self._order_day(r.get("create_time"))
                    if order_day:
                        affected_days.add((effective_user_group, order_day))

                    await cur.execute(
                        """INSERT INTO orders (id, amount, currency, create_time, product_host,
                           pay_status_text, card_number, customer_ip_country, shipping_email,
                           shipping_address, is_valid, admin_name, user_group, theme_name,
                           product_category, site_tag, product_info, payment_channel, merchant_order_num, platform_order_num, transaction_id, merchant_identity_key, is_alarm, is_fraud, customer_ip)
                           VALUES (%s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, UNHEX(%s), %s, %s, %s)
                           ON DUPLICATE KEY UPDATE
                           amount=VALUES(amount), currency=VALUES(currency),
                           create_time=VALUES(create_time), product_host=VALUES(product_host),
                           pay_status_text=VALUES(pay_status_text),
                           card_number=VALUES(card_number),
                           customer_ip_country=VALUES(customer_ip_country),
                           customer_ip=COALESCE(VALUES(customer_ip),customer_ip),
                           shipping_email=VALUES(shipping_email),
                           shipping_address=CASE
                               WHEN JSON_LENGTH(VALUES(shipping_address)) > 0 THEN VALUES(shipping_address)
                               ELSE shipping_address
                           END,
                           payment_channel=COALESCE(NULLIF(VALUES(payment_channel),''),payment_channel),
                           merchant_order_num=COALESCE(NULLIF(VALUES(merchant_order_num),''),merchant_order_num),
                           platform_order_num=COALESCE(NULLIF(VALUES(platform_order_num),''),platform_order_num),
                           transaction_id=COALESCE(NULLIF(VALUES(transaction_id),''),transaction_id),
                           is_valid=COALESCE(VALUES(is_valid), is_valid),
                           is_alarm=COALESCE(VALUES(is_alarm), is_alarm),
                           is_fraud=COALESCE(VALUES(is_fraud), is_fraud),
                           admin_name=COALESCE(NULLIF(VALUES(admin_name), ''), admin_name),
                           user_group=VALUES(user_group),
                           theme_name=COALESCE(NULLIF(VALUES(theme_name), ''), theme_name),
                           product_category=COALESCE(NULLIF(VALUES(product_category), ''), product_category),
                           site_tag=CASE WHEN NULLIF(VALUES(admin_name), '') IS NOT NULL
                               THEN VALUES(site_tag) ELSE site_tag END,
                           product_info=CASE
                               WHEN JSON_LENGTH(VALUES(product_info)) > 0 THEN VALUES(product_info)
                               ELSE product_info
                           END""",
                        (None, r.get("amount"), r.get("currency"),
                         incoming_time, product_host,
                         r.get("pay_status_text"),
                         r.get("cardNumber") or r.get("card_no") or r.get("card_number"),
                         customer_country, shipping_email, shipping_address,
                         self._platform_flag(r.get("is_valid")), admin_name, effective_user_group,
                         theme_name, product_category, site_tag, product_info,
                         r.get("payment_channel") or r.get("pay_channel_name") or "",
                         merchant, r.get("platform_order_num") or "", transaction_id, identity,
                         self._platform_alarm_code(r.get("is_alarm")),
                         self._risk_flag(r.get("is_alarm")), customer_ip_from_order(r)),
                    )
                    saved_count += 1
                for group, order_day in sorted(affected_days):
                    await refresh_dedupe_keys(cur, group, order_day)
        logger.info(f"💾 Order save complete: saved={saved_count}, site_matched={site_matched}")
        return saved_count

    @staticmethod
    def _platform_alarm_code(value):
        if value is None or value == "":
            return None
        text = str(value).strip()
        if not text.isascii() or not text.isdigit() or int(text) > 2147483647:
            raise ValueError("支付平台风控返回码必须为非负整数或空值")
        return int(text)

    @staticmethod
    def _risk_flag(value):
        """is_alarm is the platform risk signal; is_fraud in the API is unrelated.

        For example, 10009 carries 'Risk Control limit Type-#9'. Store the raw
        code and normalize nonzero codes to the existing local risk flag.
        """
        code = OrderConsumer._platform_alarm_code(value)
        return None if code is None else int(code != 0)

    @staticmethod
    def _platform_flag(value):
        if value is None or value == "":
            return None
        if isinstance(value, bool):
            return int(value)
        if str(value).strip() in ("0", "1"):
            return int(str(value).strip())
        raise ValueError("支付平台风控/有效标记必须为 0、1 或空值")

    @staticmethod
    def _normalize_domain(value) -> str:
        raw = str(value or "").strip()
        if not raw:
            return ""
        parsed = urlparse(raw if "://" in raw else f"//{raw}")
        domain = (parsed.netloc or parsed.path).split("/")[0].split(":")[0].lower()
        return domain[4:] if domain.startswith("www.") else domain

    @staticmethod
    def _product_info_json(value) -> str:
        """Keep productInfo as a JSON array while tolerating absent/malformed API fields."""
        if isinstance(value, str):
            try:
                value = json.loads(value)
            except json.JSONDecodeError:
                value = []
        if isinstance(value, dict):
            value = [value]
        if not isinstance(value, list):
            value = []
        return json.dumps(value, ensure_ascii=False)

    @staticmethod
    def _order_day(value) -> str:
        if isinstance(value, datetime):
            return value.date().isoformat()
        text = str(value or "").strip()
        return text[:10] if len(text) >= 10 else ""

    @staticmethod
    def _optional_int(value):
        if value is None or value == "":
            return None
        try:
            return int(value)
        except (TypeError, ValueError):
            return None

    def _publish_result(self, task_id, status, rows_affected, new_cursor, duration_ms, error=None):
        """将任务执行结果发布到 RabbitMQ task.result 队列。

        参数:
            task_id (str): 任务唯一 ID
            status (str): 执行状态，"success" 或 "failed"
            rows_affected (int): 影响的数据库行数
            new_cursor (dict | None): 新的游标信息（成功时包含 max_order_id）
            duration_ms (int): 任务耗时（毫秒）
            error (str | None): 错误信息（失败时）
        """
        params = pika.URLParameters(self.rabbitmq_url)
        conn = pika.BlockingConnection(params)
        ch = conn.channel()
        result = {
            "task_id": task_id,
            "status": status,
            "rows_affected": rows_affected,
            "new_cursor": new_cursor,
            "duration_ms": duration_ms,
            "error": error,
            "finished_at": datetime.now(timezone.utc).isoformat(),
        }
        ch.basic_publish(
            exchange=EXCHANGE_TASKS,
            routing_key="crawler.task.result",
            body=json.dumps(result),
            properties=pika.BasicProperties(content_type="application/json"),
        )
        conn.close()


def _as_bool(value) -> bool:
    if isinstance(value, bool):
        return value
    if value is None:
        return False
    return str(value).lower() in {"1", "true", "yes", "on"}
