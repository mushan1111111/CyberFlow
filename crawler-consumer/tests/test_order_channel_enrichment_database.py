"""Opt-in MySQL regression in a random disposable database, never business tables."""
import os
from pathlib import Path
from types import SimpleNamespace
import unittest
from unittest.mock import AsyncMock, patch
import uuid
import aiomysql

from consumers.order_consumer import OrderConsumer
from crawlers.admin_api_http import AdminApiError
from crawlers.order_channel_crawler import ChannelBatch
from consumers.order_channel_cache import source_key, refresh_channel_cache


@unittest.skipUnless(os.environ.get("CYBERFLOW_ADMIN_ORDER_DB_TEST")=="1","opt-in MySQL test")
class OrderChannelEnrichmentDatabaseTest(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        self.conn=await aiomysql.connect(host="127.0.0.1",port=int(os.environ["CYBERFLOW_TEST_DB_PORT"]),
            user="root",password=os.environ["CYBERFLOW_TEST_DB_PASSWORD"],db="cyberflow",autocommit=True,charset="utf8mb4")
        self.schema="cyberflow_enrichment_test_"+uuid.uuid4().hex
        async with self.conn.cursor() as cur:
            await cur.execute(f"CREATE DATABASE `{self.schema}` CHARACTER SET utf8mb4")
            await self.conn.select_db(self.schema)
            await cur.execute("CREATE TABLE orders LIKE cyberflow.orders")
            await cur.execute("CREATE TABLE crawl_cursor LIKE cyberflow.crawl_cursor")
            migration = Path(__file__).resolve().parents[2]/"script/migrations/20261103_incremental_order_channel_cache.sql"
            await cur.execute(migration.read_text(encoding="utf-8"))
            await cur.execute("SHOW COLUMNS FROM orders")
            columns={row[0] for row in await cur.fetchall()}
            for column,kind in (("payment_channel","VARCHAR(100)"),("merchant_order_num","VARCHAR(128)"),("platform_order_num","VARCHAR(128)")):
                if column not in columns: await cur.execute(f"ALTER TABLE orders ADD COLUMN {column} {kind} NOT NULL DEFAULT ''")
            await cur.execute("INSERT INTO orders(id,user_group,amount,currency,product_host,merchant_order_num,pay_status_text,shipping_email,shipping_address,is_valid,is_alarm,is_fraud,dedupe_key) VALUES "
                "(1,'A',12.34,'USD','shop.example','001','支付失败','a@test',JSON_OBJECT('city','city'),0,10009,1,'old-key'),"
                "(2,'A',56.78,'USD','other.example','001','已支付','b@test',JSON_OBJECT('city','city'),0,0,0,'other-key'),"
                "(1,'B',90.12,'USD','shop.example','001','已支付','c@test',JSON_OBJECT('city','city'),0,0,0,'group-key')")
        conn=self.conn
        class Acquire:
            async def __aenter__(self):return conn
            async def __aexit__(self,*args):return False
        self.consumer=OrderConsumer.__new__(OrderConsumer)
        self.consumer.repo=SimpleNamespace(pool=SimpleNamespace(acquire=Acquire))
        self.consumer.append_task_log=AsyncMock()
        self.strategy={"channelPlatform":{"baseUrl":"https://admin.example","username":"fixture","password":"fixture"}}

    async def asyncTearDown(self):
        try:
            assert self.schema.startswith("cyberflow_enrichment_test_")
            async with self.conn.cursor() as cur:await cur.execute(f"DROP DATABASE `{self.schema}`")
        finally:self.conn.close()

    async def snapshot(self):
        async with self.conn.cursor() as cur:
            await cur.execute("SELECT id,user_group,amount,currency,pay_status_text,shipping_email,shipping_address,is_valid,is_alarm,is_fraud,dedupe_key FROM orders ORDER BY user_group,id")
            return await cur.fetchall()

    @staticmethod
    def batch():
        return ChannelBatch([
            {"remote_id":1,"submitted_at":"2026-11-03 12:00:00","domain":"shop.example","merchant_order_num":"001",
             "payment_channel":"mutiwp","platform_order_num":"platform-number"},
            {"remote_id":2,"submitted_at":"2026-11-03 12:00:00","domain":"new.example","merchant_order_num":"999",
             "payment_channel":"mutiwp","platform_order_num":"new-only-order"},
        ], "2026-11-03 12:00:00", 1)

    async def test_pending_matches_survive_cursor_advance_and_groups_share_the_cache(self):
        crawler=SimpleNamespace(run=AsyncMock(return_value=self.batch()))
        with patch("consumers.order_consumer.AsyncOrderChannelCrawler",return_value=crawler):
            await self.consumer._enrich_order_channels("A",self.strategy,"first",AsyncMock())
            async with self.conn.cursor() as cur:
                await cur.execute("INSERT INTO orders(id,user_group,product_host,merchant_order_num,amount) VALUES (3,'A','new.example','999',25)")
            # The remote row was cached before the old payment order arrived.
            await self.consumer._enrich_order_channels("A",self.strategy,"later",AsyncMock())
            await self.consumer._enrich_order_channels("B",self.strategy,"group-b",AsyncMock())
        crawler.run.assert_awaited_once_with(since=None)
        async with self.conn.cursor() as cur:
            await cur.execute("SELECT payment_channel,amount FROM orders WHERE user_group='A' AND id=3")
            channel,amount=await cur.fetchone()
            self.assertEqual("mutiwp",channel)
            self.assertEqual(25,int(amount))
            await cur.execute("SELECT payment_channel FROM orders WHERE user_group='B' AND id=1")
            self.assertEqual("mutiwp",(await cur.fetchone())[0])
            await cur.execute("SELECT COUNT(*) FROM order_channel_cache")
            self.assertEqual(2,(await cur.fetchone())[0])

    async def test_failed_incremental_fetch_keeps_cache_and_timestamp_cursor(self):
        source=source_key("https://admin.example","fixture")
        crawler=SimpleNamespace(run=AsyncMock(return_value=self.batch()))
        await refresh_channel_cache(self.consumer.repo.pool,crawler,source,minimum_interval=0)
        failing=SimpleNamespace(run=AsyncMock(side_effect=AdminApiError("HTTP 502")))
        with self.assertRaises(AdminApiError):
            await refresh_channel_cache(self.consumer.repo.pool,failing,source,minimum_interval=0)
        failing.run.assert_awaited_once_with(since="2026-11-03 12:00:00")
        async with self.conn.cursor() as cur:
            await cur.execute("SELECT cursor_value FROM crawl_cursor WHERE cursor_key=%s",("order_channel_api_"+source,))
            self.assertEqual("2026-11-03 12:00:00",(await cur.fetchone())[0])
            await cur.execute("SELECT COUNT(*) FROM order_channel_cache")
            self.assertEqual(2,(await cur.fetchone())[0])

    async def test_normal_growth_only_fetches_incremental_and_advances_cursor(self):
        source=source_key("https://admin.example","fixture")
        await refresh_channel_cache(self.consumer.repo.pool,
            SimpleNamespace(run=AsyncMock(return_value=self.batch())),source,minimum_interval=0)
        incremental=self.batch()
        incremental.rows.append({"remote_id":3,"submitted_at":"2026-11-03 12:05:00","domain":"latest.example",
            "merchant_order_num":"new-order","payment_channel":"mutiwp","platform_order_num":"new-platform"})
        incremental.watermark="2026-11-03 12:05:00"
        incremental.total=3
        crawler=SimpleNamespace(run=AsyncMock(return_value=incremental))
        report=await refresh_channel_cache(self.consumer.repo.pool,crawler,source,minimum_interval=0)
        self.assertIn("通道增量拉取完成",report)
        crawler.run.assert_awaited_once_with(since="2026-11-03 12:00:00")
        async with self.conn.cursor() as cur:
            await cur.execute("SELECT cursor_value FROM crawl_cursor WHERE cursor_key=%s",("order_channel_api_"+source,))
            self.assertEqual(incremental.watermark,(await cur.fetchone())[0])
            await cur.execute("SELECT COUNT(*) FROM order_channel_cache")
            self.assertEqual(3,(await cur.fetchone())[0])

    async def test_cursor_write_failure_rolls_back_cache_and_releases_refresh_lock(self):
        source=source_key("https://admin.example","fixture")
        async with self.conn.cursor() as cur:
            await cur.execute("CREATE TRIGGER fail_cache_cursor BEFORE INSERT ON crawl_cursor FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='fixture failure'")
        crawler=SimpleNamespace(run=AsyncMock(return_value=self.batch()))
        with self.assertRaises(aiomysql.Error):
            await refresh_channel_cache(self.consumer.repo.pool,crawler,source,minimum_interval=0)
        async with self.conn.cursor() as cur:
            await cur.execute("SELECT COUNT(*) FROM order_channel_cache")
            self.assertEqual(0,(await cur.fetchone())[0])
            await cur.execute("SELECT COUNT(*) FROM crawl_cursor")
            self.assertEqual(0,(await cur.fetchone())[0])
            await cur.execute("DROP TRIGGER fail_cache_cursor")
        # A second refresh can acquire the named lock and commit normally.
        await refresh_channel_cache(self.consumer.repo.pool,crawler,source,minimum_interval=0)
        self.assertEqual(2,crawler.run.await_count)

    async def test_new_historical_import_is_repaired_once_instead_of_missed_by_time_cursor(self):
        source=source_key("https://admin.example","fixture")
        await refresh_channel_cache(self.consumer.repo.pool,
            SimpleNamespace(run=AsyncMock(return_value=self.batch())),source,minimum_interval=0)
        incremental=self.batch()
        incremental.total=3
        full=self.batch()
        full.total=3
        full.rows=[*full.rows,{"remote_id":3,"submitted_at":"2026-10-01 00:00:00","domain":"historical.example",
            "merchant_order_num":"old-import","payment_channel":"mutiwp","platform_order_num":"history"}]
        crawler=SimpleNamespace(run=AsyncMock(side_effect=[incremental,full]))
        report=await refresh_channel_cache(self.consumer.repo.pool,crawler,source,minimum_interval=0)
        self.assertIn("历史缺口补齐",report)
        self.assertEqual([{"since":"2026-11-03 12:00:00"},{"since":None}],
                         [call.kwargs for call in crawler.run.await_args_list])
        next_delta=self.batch()
        next_delta.total=3
        next_crawler=SimpleNamespace(run=AsyncMock(return_value=next_delta))
        await refresh_channel_cache(self.consumer.repo.pool,next_crawler,source,minimum_interval=0)
        next_crawler.run.assert_awaited_once_with(since="2026-11-03 12:00:00")

    async def test_only_matched_channel_changes_and_new_api_never_adds_orders(self):
        before=await self.snapshot()
        crawler=SimpleNamespace(run=AsyncMock(return_value=self.batch()))
        with patch("consumers.order_consumer.AsyncOrderChannelCrawler",return_value=crawler):
            await self.consumer._enrich_order_channels("A",self.strategy,"fixture",AsyncMock())
        self.assertEqual(before,await self.snapshot())
        async with self.conn.cursor() as cur:
            await cur.execute("SELECT user_group,id,payment_channel,platform_order_num FROM orders ORDER BY user_group,id")
            self.assertEqual([("A",1,"mutiwp","platform-number"),("A",2,"",""),("B",1,"","")],list(await cur.fetchall()))

    async def test_failed_secondary_fetch_leaves_all_original_rows_intact(self):
        before=await self.snapshot()
        with patch("consumers.order_consumer.AsyncOrderChannelCrawler",return_value=SimpleNamespace(run=AsyncMock(side_effect=AdminApiError("HTTP 502")))):
            with self.assertRaises(AdminApiError):
                await self.consumer._enrich_order_channels("A",self.strategy,"fixture",AsyncMock())
        self.assertEqual(before,await self.snapshot())

    async def test_migration_keeps_orders_and_converts_legacy_price_only_once(self):
        before=await self.snapshot()
        async with self.conn.cursor() as cur:
            for column in ("payment_channel","merchant_order_num","platform_order_num"):
                await cur.execute(f"ALTER TABLE orders DROP COLUMN {column}")
            await cur.execute("CREATE TABLE crawler_runtime_config LIKE cyberflow.crawler_runtime_config")
            await cur.execute("INSERT INTO crawler_runtime_config(config_group,config_key,config_value,is_sensitive) VALUES ('revenue','specialChannelOrderAmount','60',0)")
            path=Path(__file__).resolve().parents[2]/"script/migrations/20261103_order_channel_enrichment.sql"
            sql="\n".join(line for line in path.read_text(encoding="utf-8").splitlines() if not line.lstrip().startswith("--"))
            for _ in range(2):
                for statement in sql.split(";"):
                    if statement.strip():await cur.execute(statement)
            await cur.execute("SELECT config_value FROM crawler_runtime_config WHERE config_key='specialChannelOrderAmount'")
            self.assertEqual("30.00",(await cur.fetchone())[0])
        self.assertEqual(before,await self.snapshot())
