import socket
import ssl
import unittest
from types import SimpleNamespace
from unittest.mock import AsyncMock, Mock, patch

import aiohttp

from crawlers.admin_api_http import AdminApiError
from crawlers.order_crawler import AsyncOrderCrawler
from test_admin_api_http import Client, Response


class OrderApiHttpTest(unittest.IsolatedAsyncioTestCase):
    async def test_login_retries_connector_reset_and_keeps_credentials_out_of_logs(self):
        key = SimpleNamespace(host="payment.example", port=443, ssl=True)
        error = aiohttp.ClientConnectorError(key, ConnectionResetError())
        crawler = AsyncOrderCrawler("https://payment.example", on_retry=AsyncMock())
        crawler.client = Client(Response(error=error), Response({"data": {"token": "token-secret"}}))
        with patch("crawlers.admin_api_http.asyncio.sleep", new_callable=AsyncMock):
            token = await crawler.login("account-secret", "password-secret")
        self.assertEqual("token-secret", token)
        self.assertEqual(2, len(crawler.client.calls))
        message = crawler.on_retry.await_args.args[0]
        self.assertIn("payment.example:443", message)
        self.assertIn("连接被重置", message)
        self.assertNotIn("secret", message)

    async def test_login_preserves_tenant_to_platform_fallback(self):
        crawler = AsyncOrderCrawler("https://payment.example")
        crawler.client = Client(Response({"code": 400, "msg": "account is not exists"}),
                                Response({"data": {"access_token": "platform-token"}}))
        self.assertEqual("platform-token", await crawler.login("account", "password"))
        self.assertEqual("platformapi", crawler.api_prefix)
        self.assertIn("/tenantapi/", crawler.client.calls[0][0])
        self.assertIn("/platformapi/", crawler.client.calls[1][0])

    async def test_order_page_retry_preserves_incremental_cursor_and_page(self):
        crawler = AsyncOrderCrawler("https://payment.example", on_retry=AsyncMock())
        crawler.client = Client(Response(status=502), Response({"code": 1, "data": {"lists": [
            {"id": 202}, {"id": 199}], "last_page": 1}}))
        with patch("crawlers.admin_api_http.asyncio.sleep", new_callable=AsyncMock):
            rows, cursor = await crawler.fetch_orders("200")
        self.assertEqual([202], [row["id"] for row in rows])
        self.assertEqual("202", cursor)
        self.assertEqual(crawler.client.calls[0], crawler.client.calls[1])
        self.assertIn("第 1 页", crawler.on_retry.await_args.args[0])

    async def test_untrusted_certificate_does_not_retry_or_switch_api_prefix(self):
        crawler = AsyncOrderCrawler("https://payment.example")
        crawler.client = Client(Response(error=ssl.SSLCertVerificationError(1, "CERTIFICATE_VERIFY_FAILED")))
        with patch("crawlers.admin_api_http.asyncio.sleep", new_callable=AsyncMock) as sleep:
            with self.assertRaisesRegex(AdminApiError, "证书校验失败"):
                await crawler.login("account", "password")
        sleep.assert_not_awaited()
        self.assertEqual(1, len(crawler.client.calls))

    async def test_dns_failure_has_specific_diagnostic(self):
        key = SimpleNamespace(host="payment.example", port=443, ssl=True)
        crawler = AsyncOrderCrawler("https://payment.example")
        crawler.client = Client(*(Response(error=aiohttp.ClientConnectorError(
            key, socket.gaierror(-2, "Name not known"))) for _ in range(4)))
        with patch("crawlers.admin_api_http.asyncio.sleep", new_callable=AsyncMock):
            with self.assertRaisesRegex(AdminApiError, "DNS 解析失败.*共尝试 4 次"):
                await crawler.login("account", "password")

    async def test_error_response_never_becomes_empty_order_page(self):
        for payload in ({"code": 0, "msg": "login expired"}, {"data": {"lists": [None]}}):
            crawler = AsyncOrderCrawler("https://payment.example")
            crawler.client = Client(Response(payload))
            with self.assertRaisesRegex(AdminApiError, "缺少有效订单列表"):
                await crawler.fetch_orders("200")

    async def test_failed_order_connection_never_saves_or_advances_cursor(self):
        from consumers.order_consumer import OrderConsumer
        consumer = OrderConsumer.__new__(OrderConsumer)
        consumer.repo = AsyncMock()
        consumer._save_orders = AsyncMock()
        consumer._publish_result = Mock()
        crawler = SimpleNamespace(page_size=100, run=AsyncMock(side_effect=AdminApiError("连接被重置")))
        with patch("consumers.order_consumer.AsyncOrderCrawler", return_value=crawler):
            with self.assertRaises(AdminApiError):
                await consumer.process({"task_id": "connection-failure", "payload": {
                    "user_group": "A", "platform": {"baseUrl": "https://payment.example",
                    "account": "account", "password": "password"}}})
        consumer._save_orders.assert_not_awaited()
        consumer.repo.update_cursor.assert_not_awaited()
        self.assertEqual("failed", consumer._publish_result.call_args.args[1])


if __name__ == "__main__":
    unittest.main()
