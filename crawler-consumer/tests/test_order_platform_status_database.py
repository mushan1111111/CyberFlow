"""Opt-in integration tests using a disposable schema and synthetic orders only."""
import json
import os
import re
import unittest
import uuid
import hashlib
from unittest.mock import patch
from pathlib import Path
from contextlib import asynccontextmanager
from types import SimpleNamespace
import aiomysql
from config import DATABASE_URL
from db.repository import _parse_mysql_url
from consumers.order_consumer import OrderConsumer


class Pool:
    def __init__(self, connection): self.connection = connection
    @asynccontextmanager
    async def acquire(self): yield self.connection


@unittest.skipUnless(os.environ.get('CYBERFLOW_ORDER_DB_TEST') == '1', 'opt-in MySQL test')
class OrderPlatformStatusDatabaseTest(unittest.IsolatedAsyncioTestCase):
    async def apply_identity_migration(self):
        path=Path(__file__).resolve().parents[2]/'script/migrations/20261104_merchant_order_identity.sql'
        sql='\n'.join(line for line in path.read_text(encoding='utf-8').splitlines() if not line.lstrip().startswith('--'))
        async with self.connection.cursor() as cur:
            for statement in sql.split(';'):
                if statement.strip():await cur.execute(statement)

    async def asyncSetUp(self):
        settings = _parse_mysql_url(DATABASE_URL)
        source = settings.pop('db')
        if not re.fullmatch(r'[A-Za-z0-9_]+', source): raise ValueError('Unsupported schema')
        self.connection = await aiomysql.connect(**settings, charset='utf8mb4', autocommit=True)
        self.schema = 'cyberflow_order_status_test_' + uuid.uuid4().hex
        self.addAsyncCleanup(self.cleanup)
        async with self.connection.cursor() as cur:
            await cur.execute(f'CREATE DATABASE `{self.schema}` CHARACTER SET utf8mb4')
        await self.connection.select_db(self.schema)
        async with self.connection.cursor() as cur:
            await cur.execute('SELECT DATABASE()')
            self.assertEqual(self.schema, (await cur.fetchone())[0])
            for table in ('orders', 'site_info', 'retired_site_info'):
                await cur.execute(f'CREATE TABLE `{table}` LIKE `{source}`.`{table}`')
            await cur.execute("SHOW COLUMNS FROM orders LIKE 'is_fraud'")
            if not await cur.fetchone(): await cur.execute('ALTER TABLE orders ADD is_fraud TINYINT NULL')
            await cur.execute("SHOW COLUMNS FROM orders LIKE 'is_alarm'")
            if not await cur.fetchone(): await cur.execute('ALTER TABLE orders ADD is_alarm INT NULL')
            await cur.execute("SHOW COLUMNS FROM orders LIKE 'customer_ip'")
            if not await cur.fetchone(): await cur.execute('ALTER TABLE orders ADD customer_ip VARCHAR(45) NULL')
            await cur.execute("SHOW COLUMNS FROM orders LIKE 'transaction_id'")
            if not await cur.fetchone(): await cur.execute("ALTER TABLE orders ADD transaction_id VARCHAR(64) NOT NULL DEFAULT ''")
            await cur.execute("INSERT INTO site_info (username,site_domain,admin_name,user_group) VALUES ('fixture','shop.test','alice','A')")
        await self.apply_identity_migration()
        self.consumer = OrderConsumer.__new__(OrderConsumer)
        self.consumer.repo = SimpleNamespace(pool=Pool(self.connection))

    async def cleanup(self):
        try:
            async with self.connection.cursor() as cur: await cur.execute(f'DROP DATABASE IF EXISTS `{self.schema}`')
        finally: self.connection.close()

    async def row(self):
        async with self.connection.cursor() as cur:
            await cur.execute('SELECT is_fraud,is_valid,amount,shipping_email,dedupe_key,is_alarm FROM orders WHERE id=1 AND user_group=\'A\'')
            return await cur.fetchone()

    async def test_new_order_insert_and_retry_preserve_platform_flags_and_other_order_data(self):
        record = {'id': 1, 'orderSn':'merchant-one', 'product_host': 'shop.test', 'amount': '10.00', 'currency': 'USD',
                  'create_time': '2026-10-27 10:00:00', 'shipping_email': 'first.last.123@gmail.com',
                  'is_fraud': '0', 'is_alarm': '10009', 'is_valid': '0'}
        self.assertEqual(1, await self.consumer._save_orders([record], 'A'))
        self.assertEqual((1, 0), (await self.row())[:2])
        self.assertEqual(10009, (await self.row())[-1])
        await self.consumer._save_orders([{**record, 'is_fraud': 1, 'is_alarm': 0, 'is_valid': 1}], 'A')
        before = await self.row()
        self.assertEqual((0, 1), before[:2])
        self.assertEqual(0, before[-1])
        without_flags = {key: value for key, value in record.items() if key not in ('is_fraud', 'is_alarm', 'is_valid')}
        await self.consumer._save_orders([without_flags], 'A')
        self.assertEqual(before, await self.row())

    async def test_customer_ip_is_normalized_and_missing_replays_preserve_it(self):
        record = {'orderSn':'ip-merchant','product_host':'shop.test','amount':10,
                  'create_time':'2026-10-27 10:00:00','customer_ip':'::ffff:192.0.2.1','is_valid':1}
        await self.consumer._save_orders([record], 'A')
        async with self.connection.cursor() as cur:
            await cur.execute("SELECT customer_ip,is_valid FROM orders WHERE merchant_order_num='ip-merchant'")
            self.assertEqual(('192.0.2.1',1), await cur.fetchone())
        await self.consumer._save_orders([{**record,'customer_ip':None}], 'A')
        async with self.connection.cursor() as cur:
            await cur.execute("SELECT customer_ip,is_valid FROM orders WHERE merchant_order_num='ip-merchant'")
            self.assertEqual(('192.0.2.1',1), await cur.fetchone())

    async def test_source_id_reuse_does_not_overwrite_another_merchant_and_changed_id_updates_same_merchant(self):
        record={'id':7,'orderSn':'0001234567890123456789','product_host':'shop.test','amount':10,
            'create_time':'2026-11-04 12:00:00','shipping_email':'one@test','pay_status_text':'支付失败'}
        await self.consumer._save_orders([record],'A')
        await self.consumer._save_orders([{**record,'id':999,'amount':20,'pay_status_text':'已支付'}],'A')
        await self.consumer._save_orders([{**record,'orderSn':'different-merchant','amount':30}],'A')
        async with self.connection.cursor() as cur:
            await cur.execute('SELECT merchant_order_num,amount,pay_status_text FROM orders ORDER BY id')
            rows=await cur.fetchall()
            self.assertEqual(2,len(rows))
            self.assertEqual(('0001234567890123456789',20,'已支付'),(rows[0][0],int(rows[0][1]),rows[0][2]))
            self.assertEqual('different-merchant',rows[1][0])

    async def test_same_merchant_on_different_sites_is_separate_and_older_replay_cannot_replace_latest(self):
        record={'id':1,'orderSn':'001','product_host':'shop.test','amount':20,'create_time':'2026-11-04 12:00:00'}
        await self.consumer._save_orders([record],'A')
        await self.consumer._save_orders([{**record,'id':2,'amount':1,'create_time':'2026-11-04 11:00:00'}],'A')
        await self.consumer._save_orders([{**record,'product_host':'other.test','amount':30}],'A')
        async with self.connection.cursor() as cur:
            await cur.execute('SELECT product_host,amount FROM orders ORDER BY id')
            self.assertEqual([('shop.test',20),('other.test',30)],[(r[0],int(r[1])) for r in await cur.fetchall()])

    async def test_migration_is_repeatable_preserves_history_and_reuses_one_canonical_record(self):
        async with self.connection.cursor() as cur:
            await cur.execute("INSERT INTO orders(id,user_group,product_host,merchant_order_num,amount,create_time) VALUES "
                "(101,'A','www.shop.test','001',10,'2026-11-04 11:00:00'),"
                "(102,'A','shop.test','001',20,'2026-11-04 12:00:00')")
        await self.apply_identity_migration()
        await self.apply_identity_migration()
        await self.consumer._save_orders([{'id':9999,'orderSn':'001','product_host':'shop.test','amount':30,'create_time':'2026-11-04 12:05:00'}],'A')
        async with self.connection.cursor() as cur:
            await cur.execute('SELECT id,amount,merchant_identity_key IS NOT NULL FROM orders ORDER BY id')
            self.assertEqual([(101,10,0),(102,30,1)],[(r[0],int(r[1]),r[2]) for r in await cur.fetchall()])

    async def test_invalid_order_rolls_back_batch_instead_of_partially_saving_merchants(self):
        record={'id':1,'orderSn':'good','product_host':'shop.test','amount':20,'create_time':'2026-11-04 12:00:00'}
        with self.assertRaises(ValueError):
            await self.consumer._save_orders([record,{**record,'orderSn':'bad','is_valid':'invalid'}],'A')
        async with self.connection.cursor() as cur:
            await cur.execute('SELECT COUNT(*) FROM orders')
            self.assertEqual(0,(await cur.fetchone())[0])

    async def test_merchant_fingerprint_works_when_driver_binary_encoder_is_not_callable(self):
        record={'id':7,'orderSn':'0001234567890123456789','product_host':'shop.test',
            'amount':10,'create_time':'2026-11-04 12:00:00'}
        # PyMySQL 1.2.3 leaves this deprecated aiomysql import as a string.
        # The save path must pass text parameters, never bytes, to the driver.
        with patch('aiomysql.connection.escape_bytes_prefixed','DO NOT IMPORT THIS!!!'):
            await self.consumer._save_orders([record],'A')
            await self.consumer._save_orders([{**record,'id':99,'amount':20}],'A')
            async with self.connection.cursor() as cur:
                await cur.execute('SELECT HEX(merchant_identity_key),amount FROM orders')
                rows=await cur.fetchall()
        self.assertEqual(1,len(rows))
        expected=hashlib.sha256(('shop.test\x1f'+record['orderSn']).encode()).hexdigest().upper()
        self.assertEqual(expected,rows[0][0])
        self.assertEqual(20,int(rows[0][1]))
