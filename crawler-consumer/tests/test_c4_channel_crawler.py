import unittest
from datetime import datetime
from types import SimpleNamespace
from unittest.mock import AsyncMock, Mock, patch

from consumers.order_channel_cache import source_key
from consumers.order_consumer import OrderConsumer
from crawlers.admin_api_http import AdminApiError
from crawlers.c4_channel_crawler import AsyncC4ChannelCrawler, BASE_URL, BEIJING
from test_admin_api_http import Client, Response


def order(remote_id, merchant="Merchant One", **fields):
    return {"id": remote_id, "tenant_name": merchant, "down_channelName": "downstream-channel",
            "pay_channel_name": "other-channel", "create_time": "2026-11-19 11:00:00",
            "orderSn": "00023", "product_host": "https://WWW.shop.example/checkout", **fields}


class C4ChannelCrawlerTest(unittest.IsolatedAsyncioTestCase):
    async def fetch(self, client, start_date="", since=None, merchants=("Merchant One",)):
        session = AsyncMock()
        session.__aenter__.return_value = client
        with patch("crawlers.c4_channel_crawler.aiohttp.ClientSession", return_value=session), \
             patch("crawlers.c4_channel_crawler.datetime", wraps=datetime) as clock, \
             patch("crawlers.c4_channel_crawler.asyncio.sleep", new_callable=AsyncMock):
            clock.now.return_value = datetime(2026, 11, 19, 12, tzinfo=BEIJING)
            return await AsyncC4ChannelCrawler("fixture-account", "fixture-password", merchants, start_date).run(since=since)

    async def test_pages_by_time_and_only_keeps_exact_platform_merchant_matches(self):
        client = Client(
            Response({"data": {"token": "fixture-token"}}),
            Response({"data": {"lists": [order(2, "Other Merchant", down_tenantName="Merchant One"),
                                         order(4, "", down_tenantName="Merchant One"),
                                         order(5, "merchant one", create_time="2026-11-19 11:15:00")], "count": 5}}),
            Response({"data": {"lists": [order(1, " Merchant One "),
                                         order(3, "Merchant Two", down_tenantName="Other Merchant")], "count": 5}}),
        )
        batch = await self.fetch(client, merchants=("Merchant One", "Merchant Two"))
        self.assertEqual(2, batch.pages)
        self.assertEqual("2026-11-19 11:15:00", batch.watermark)
        self.assertEqual([1, 3], [row["remote_id"] for row in batch.rows])
        self.assertEqual({"remote_id": 1, "submitted_at": "2026-11-19 11:00:00", "domain": "shop.example",
                          "merchant_order_num": "00023", "payment_channel": "downstream-channel",
                          "platform_order_num": ""}, batch.rows[0])
        login_url, login = client.calls[0]
        self.assertTrue(login_url.endswith("/platformapi/login/account"))
        self.assertEqual("fixture-account", login["json"]["account"])
        self.assertFalse(login["allow_redirects"])
        requests = [kwargs for url, kwargs in client.calls[1:] if url.endswith("/platformapi/pay.pay_order/lists")]
        self.assertEqual([1, 2], [request["params"]["page_no"] for request in requests])
        for request in requests:
            self.assertNotIn("down_tenantName", request["params"])
            self.assertEqual("2026-11-19 00:00:00", request["params"]["start_time"])
            self.assertEqual("2026-11-19 12:00:00", request["params"]["end_time"])
            self.assertEqual("fixture-token", request["headers"]["token"])
            self.assertFalse(request["allow_redirects"])

    async def test_incremental_window_does_not_cross_explicit_start_date(self):
        for since, start_date, expected in (("2026-11-19 11:50:00", "", "2026-11-19 11:20:00"),
                                            ("2026-11-19 00:05:00", "2026-11-19", "2026-11-19 00:00:00"),
                                            (None, "2026-11-17", "2026-11-17 00:00:00")):
            with self.subTest(since=since, start_date=start_date):
                client = Client(Response({"token": "fixture-token"}), Response({"data": []}))
                batch = await self.fetch(client, start_date=start_date, since=since)
                self.assertEqual(expected, client.calls[1][1]["params"]["start_time"])
                self.assertEqual(since or expected, batch.watermark)

    async def test_rechecks_window_and_moves_cursor_to_latest_order_even_if_channel_is_blank(self):
        client = Client(Response({"token": "fixture-token"}), Response({"data": [
            order(1, create_time="2026-11-19 11:28:00"),
            order(2, down_channelName="", pay_channel_name="", create_time="2026-11-19 11:55:00"),
        ]}))
        batch = await self.fetch(client, since="2026-11-19 11:50:00")
        self.assertEqual("2026-11-19 11:55:00", batch.watermark)
        self.assertEqual([1], [row["remote_id"] for row in batch.rows])

    async def test_rejects_rows_outside_time_window_or_incomplete_pagination(self):
        for pages, message in (([Response({"data": [order(1, create_time="2026-11-18 23:59:59")]})], "超出请求时间范围"),
                               ([Response({"data": {"lists": [order(1)], "count": 2}}),
                                 Response({"data": {"lists": [], "count": 2}})], "提前返回空列表"),
                               ([Response({"data": {"lists": [order(1)], "count": 2}})] * 2, "重复订单页")):
            client = Client(Response({"data": {"access_token": "fixture-token"}}), *pages)
            with self.assertRaisesRegex(AdminApiError, message):
                await self.fetch(client)

    async def test_window_with_only_other_merchants_still_advances_time_cursor(self):
        client = Client(Response({"token": "fixture-token"}), Response({"data": [order(1, "Other Merchant")]}))
        batch = await self.fetch(client, since="2026-11-19 10:50:00")
        self.assertEqual([], batch.rows)
        self.assertEqual("2026-11-19 11:00:00", batch.watermark)

    async def test_switch_selects_c4_even_when_old_enrichment_is_off_and_failure_keeps_primary_sync(self):
        consumer = OrderConsumer.__new__(OrderConsumer)
        consumer.repo = AsyncMock()
        consumer.repo.get_cursor.return_value = "2026-11-19 11:00:00"
        consumer._save_orders = AsyncMock(return_value=0)
        consumer._publish_result = Mock()
        primary = SimpleNamespace(page_size=100, time_watermark="2026-11-19 12:00:00", run=AsyncMock(return_value=([], "10")))
        message = {"task_id": "fixture", "payload": {"user_group": "A",
                   "platform": {"baseUrl": "https://payment.example", "account": "primary", "password": "fixture"},
                   "strategy": {"enrichPaymentChannel": False, "c4ChannelApi": {"enabled": True,
                                "account": "c4", "password": "fixture", "merchants": [" Merchant One "]}}}}
        with patch("consumers.order_consumer.AsyncOrderCrawler", return_value=primary), \
             patch("consumers.order_consumer.AsyncOrderChannelCrawler") as old_channel, \
             patch("consumers.order_consumer.refresh_channel_cache", side_effect=AdminApiError("接口不可用")) as refresh:
            await consumer.process(message)
            old_channel.assert_not_called()
            self.assertIsInstance(refresh.await_args.args[1], AsyncC4ChannelCrawler)
            self.assertEqual(source_key(BASE_URL, "c4", "c4-platform-tenant-allowlist", "", '["Merchant One"]'),
                             refresh.await_args.args[2])
        consumer._save_orders.assert_awaited_once_with([], "A")
        self.assertEqual("success", consumer._publish_result.call_args.args[1])

    async def test_empty_allowlist_never_requests_platform_or_reads_cache(self):
        consumer = OrderConsumer.__new__(OrderConsumer)
        consumer.repo = AsyncMock()
        consumer.append_task_log = AsyncMock()
        with patch("consumers.order_consumer.AsyncC4ChannelCrawler") as crawler, \
             patch("consumers.order_consumer.refresh_channel_cache") as refresh:
            await consumer._enrich_order_channels("A", {"c4ChannelApi": {"enabled": True, "account": "c4",
                                                  "password": "fixture", "merchants": []}}, "fixture", None)
            crawler.assert_not_called()
            refresh.assert_not_called()
        self.assertIn("配置同步商户", consumer.append_task_log.await_args.args[2])
