import unittest
from unittest.mock import AsyncMock, patch

from crawlers.admin_api_http import AdminApiError
from crawlers.order_crawler import AsyncOrderCrawler
from test_order_platform_status import Client


def row(source_id, merchant, timestamp, domain='shop.example', amount=10, transaction_id=''):
    return dict(id=source_id,orderSn=merchant,create_time=timestamp,product_host=domain,amount=amount,
                transactionId=transaction_id)


def page(rows,total=20000):
    return {'data':{'lists':rows,'count':total,'page_size':2}}


class MerchantOrderCrawlerTest(unittest.IsolatedAsyncioTestCase):
    async def fetch(self,pages,since='2026-11-04 12:00:00',legacy_cursor='999999'):
        crawler=AsyncOrderCrawler('https://payment.example',page_size=2,merchant_identity=True,since_time=since)
        crawler.client=Client(pages)
        with patch('crawlers.order_crawler.asyncio.sleep',new_callable=AsyncMock):
            rows,cursor=await crawler.fetch_orders(legacy_cursor)
        return crawler,rows,cursor

    async def test_id_reuse_and_low_ids_do_not_skip_new_merchants_or_duplicate_same_merchant(self):
        crawler,rows,cursor=await self.fetch([
            page([row(1,'00001','2026-11-04 12:03:00',amount=30),row(1,'00002','2026-11-04 12:02:00')]),
            page([row(88,'00001','2026-11-04 12:01:00',amount=10),row(9,'old','2026-11-04 11:20:00')]),
        ])
        self.assertEqual(['00001','00002'],[r['orderSn'] for r in rows])
        self.assertEqual(30,rows[0]['amount'])
        self.assertEqual('999999',cursor)
        self.assertEqual('2026-11-04 12:03:00',crawler.time_watermark)
        self.assertEqual([1,2],crawler.client.calls)

    async def test_same_merchant_on_different_sites_is_not_collapsed(self):
        _,rows,_=await self.fetch([page([
            row(1,'00001','2026-11-04 12:03:00'),row(1,'00001','2026-11-04 12:02:00','other.example')],total=2)])
        self.assertEqual(2,len(rows))

    async def test_same_merchant_with_different_transaction_ids_is_not_collapsed(self):
        _,rows,_=await self.fetch([page([
            row(1,'00001','2026-11-04 12:03:00',amount=30,transaction_id='txA'),
            row(2,'00001','2026-11-04 12:02:00',amount=10,transaction_id='txB')],total=2)])
        self.assertEqual(2,len(rows))
        self.assertEqual({'txA','txB'},{r['transactionId'] for r in rows})

    async def test_same_merchant_without_transaction_id_keeps_latest(self):
        _,rows,_=await self.fetch([page([
            row(1,'00001','2026-11-04 12:03:00',amount=30),
            row(2,'00001','2026-11-04 12:02:00',amount=10)],total=2)])
        self.assertEqual(1,len(rows))
        self.assertEqual(30,rows[0]['amount'])

    async def test_boundary_ties_are_read_and_only_one_page_is_read_without_new_data(self):
        crawler,rows,_=await self.fetch([
            page([row(1,'a','2026-11-04 11:30:00'),row(2,'b','2026-11-04 11:30:00')]),
            page([row(3,'c','2026-11-04 11:30:00'),row(4,'d','2026-11-04 11:29:59')]),
        ])
        self.assertEqual(['a','b','c'],[r['orderSn'] for r in rows])
        self.assertEqual([1,2],crawler.client.calls)
        crawler,rows,_=await self.fetch([page([row(1,'a','2026-11-04 11:20:00')])])
        self.assertEqual([],rows)
        self.assertEqual([1],crawler.client.calls)

    async def test_missing_merchant_is_skipped_without_falling_back_to_id(self):
        _,rows,_=await self.fetch([page([row(77,'','2026-11-04 12:01:00')],total=1)])
        self.assertEqual([],rows)

    async def test_invalid_numeric_progress_and_source_id_do_not_block_valid_merchant_order(self):
        _,rows,cursor=await self.fetch([page([row('invalid','00001','2026-11-04 12:01:00')],total=1)],legacy_cursor='invalid')
        self.assertEqual(['00001'],[r['orderSn'] for r in rows])
        self.assertEqual('0',cursor)

    async def test_invalid_time_or_unsorted_time_does_not_return_a_partial_batch(self):
        for rows in ([row(1,'a','bad')],
                     [row(1,'a','2026-11-04 12:01:00'),row(2,'b','2026-11-04 12:02:00')]):
            with self.assertRaises(AdminApiError):
                await self.fetch([page(rows,total=len(rows))])
