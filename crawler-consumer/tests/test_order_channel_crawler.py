import unittest
from types import SimpleNamespace
from unittest.mock import AsyncMock, Mock, patch

from crawlers.admin_api_http import AdminApiError
from crawlers.order_channel_crawler import AsyncOrderChannelCrawler, channel_matches
from crawlers.order_crawler import AsyncOrderCrawler
from consumers.order_consumer import OrderConsumer
from test_admin_api_http import Client, Response


class OrderChannelCrawlerTest(unittest.IsolatedAsyncioTestCase):
    async def test_completed_number_backfill_is_not_repeated_for_unmatchable_old_rows(self):
        consumer = OrderConsumer.__new__(OrderConsumer)
        consumer.repo = SimpleNamespace(get_cursor=AsyncMock(return_value="done"),
            pool=SimpleNamespace(acquire=Mock(side_effect=AssertionError("unnecessary historical scan"))))
        self.assertFalse(await consumer._needs_order_number_backfill("A"))

    async def test_login_and_match_domain_plus_merchant_number_skipping_conflicting_channels(self):
        rows = [
            {"domain":"www.shop.example","shop_order_num":"001","paymentChannel":"mutiwp","platform_order_num":"p1"},
            {"domain":"other.example","shop_order_num":"001","paymentChannel":"regular"},
            {"domain":"shop.example","shop_order_num":"002","paymentChannel":"a"},
            {"domain":"shop.example","shop_order_num":"002","paymentChannel":"b"},
        ]
        for index, row in enumerate(rows):
            row.update(id=index+1, submit_date="2026-11-03 12:00:00")
        client = Client(Response({"data":{"access_token":"fixture"}}), Response({"data":{"data":rows,"total":4}}))

        class Session:
            async def __aenter__(self): return client
            async def __aexit__(self,*args): return False

        with patch("crawlers.order_channel_crawler.aiohttp.ClientSession",return_value=Session()):
            batch = await AsyncOrderChannelCrawler("https://admin.example","account","password").run()
        result, ambiguous = channel_matches(batch.rows)
        self.assertEqual(("mutiwp","p1"),result[("shop.example","001")])
        self.assertEqual(("regular",""),result[("other.example","001")])
        self.assertNotIn(("shop.example","002"),result)
        self.assertEqual(1,ambiguous)

    async def fetch_incremental(self, pages, since="2026-11-03 12:00:00"):
        client = Client(Response({"data":{"access_token":"fixture"}}), *pages)
        class Session:
            async def __aenter__(self): return client
            async def __aexit__(self,*args): return False
        with patch("crawlers.order_channel_crawler.aiohttp.ClientSession",return_value=Session()), \
             patch("crawlers.order_channel_crawler.asyncio.sleep",new_callable=AsyncMock):
            batch = await AsyncOrderChannelCrawler("https://admin.example","account","password",page_size=2).run(since=since)
        return batch, client

    @staticmethod
    def row(remote_id, submitted):
        return {"id":remote_id,"submit_date":submitted,"domain":"shop.example",
                "shop_order_num":str(remote_id),"paymentChannel":"fixture"}

    async def test_incremental_stops_at_time_boundary_even_when_ids_are_not_sorted(self):
        batch, client = await self.fetch_incremental([
            Response({"data":{"data":[self.row(5,"2026-11-03 12:02:00"),self.row(900,"2026-11-03 12:01:00")],"total":20000}}),
            Response({"data":{"data":[self.row(7,"2026-11-03 12:00:00"),self.row(3,"2026-11-03 11:20:00")],"total":20000}}),
        ])
        self.assertEqual(2,batch.pages)
        self.assertEqual("2026-11-03 12:02:00",batch.watermark)
        self.assertEqual({5,900,7,3},{row["remote_id"] for row in batch.rows})
        self.assertEqual(3,len(client.calls))  # login + two pages, not the 10,000 history pages

    async def test_no_new_data_reads_one_boundary_page_and_keeps_watermark(self):
        batch, client = await self.fetch_incremental([
            Response({"data":{"data":[self.row(10,"2026-11-03 11:50:00"),self.row(20,"2026-11-03 11:10:00")],"total":20000}}),
        ])
        self.assertEqual(1,batch.pages)
        self.assertEqual("2026-11-03 12:00:00",batch.watermark)
        self.assertEqual(2,len(client.calls))

    async def test_boundary_ties_continue_until_strictly_older_rows(self):
        batch,_ = await self.fetch_incremental([
            Response({"data":{"data":[self.row(10,"2026-11-03 11:30:00"),self.row(20,"2026-11-03 11:30:00")],"total":20000}}),
            Response({"data":{"data":[self.row(30,"2026-11-03 11:30:00"),self.row(40,"2026-11-03 11:29:59")],"total":20000}}),
        ])
        self.assertEqual(2,batch.pages)
        self.assertEqual(4,len(batch.rows))

    async def test_unsorted_timestamps_fail_instead_of_advancing_cursor(self):
        with self.assertRaisesRegex(AdminApiError,"未按提交时间倒序"):
            await self.fetch_incremental([
                Response({"data":{"data":[self.row(10,"2026-11-03 12:00:00"),self.row(20,"2026-11-03 12:01:00")],"total":2}}),
            ])

    async def test_backfill_reads_old_pages_without_importing_historical_orders(self):
        crawler = AsyncOrderCrawler("https://payment.example",page_size=1,backfill_order_numbers=True)
        crawler.client = Client(Response({"data":{"lists":[{"id":200,"orderSn":"001"}],"count":2,"page_size":1}}),
                                Response({"data":{"lists":[{"id":100,"orderSn":"002"}],"count":2,"page_size":1}}))
        with patch("crawlers.order_crawler.asyncio.sleep",new_callable=AsyncMock):
            rows, cursor = await crawler.fetch_orders("250")
        self.assertEqual([],rows)
        self.assertEqual("250",cursor)
        self.assertEqual({200:"001",100:"002"},crawler.order_number_rows)

    async def test_secondary_api_failure_does_not_fail_successful_primary_sync_or_cursor(self):
        consumer = OrderConsumer.__new__(OrderConsumer)
        consumer.repo = AsyncMock()
        consumer._save_orders = AsyncMock(return_value=1)
        consumer._needs_order_number_backfill = AsyncMock(return_value=False)
        consumer._save_order_numbers = AsyncMock()
        consumer._enrich_order_channels = AsyncMock(side_effect=AdminApiError("接口不可用"))
        consumer._publish_result = Mock()
        rows=[{"id":10}]
        crawler=SimpleNamespace(page_size=100,order_number_rows={10:"001"},run=AsyncMock(return_value=(rows,"10")))
        with patch("consumers.order_consumer.AsyncOrderCrawler",return_value=crawler):
            await consumer.process({"task_id":"fixture","payload":{"user_group":"A", "platform":{
                "baseUrl":"https://payment.example","account":"account","password":"password"},
                "strategy":{"enrichPaymentChannel":True}}})
        consumer._save_orders.assert_awaited_once_with(rows,"A")
        consumer.repo.update_cursor.assert_awaited_once_with("order_crawler_A","10")
        self.assertEqual("success",consumer._publish_result.call_args.args[1])
