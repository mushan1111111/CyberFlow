import asyncio
from datetime import datetime, timedelta, timezone
import ipaddress
import json
from pathlib import Path
import ssl
import tempfile
import unittest
from unittest.mock import AsyncMock, Mock, patch

import aiohttp
from aiohttp import web
from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import rsa
from cryptography.x509.oid import NameOID

from crawlers.admin_api_http import AdminApiError, request_admin_json, fetch_admin_pages, page_items, has_next_page
from crawlers.site_crawler import AsyncSiteCrawler
from crawlers.site_index_crawler import AsyncSiteIndexCrawler


class Response:
    def __init__(self, payload=None, status=200, mime="application/json", error=None, headers=None):
        self.payload, self.status, self.error = payload, status, error
        self.headers = {"Content-Type": mime, **(headers or {})}
        self.json_calls = []

    async def __aenter__(self):
        if isinstance(self.error, aiohttp.ClientConnectionError) or isinstance(self.error, ssl.SSLError):
            raise self.error
        return self

    async def __aexit__(self, *_args):
        return False

    async def json(self, **kwargs):
        self.json_calls.append(kwargs)
        if self.error:
            raise self.error
        return self.payload


class Client:
    def __init__(self, *responses):
        self.responses = iter(responses)
        self.calls = []

    def get(self, url, **kwargs):
        self.calls.append((url, kwargs))
        return next(self.responses)

    post = get


class AdminApiHttpTest(unittest.IsolatedAsyncioTestCase):
    async def test_502_is_checked_before_json_and_retried_in_place(self):
        failed = Response(status=502, mime="image/svg+xml")
        client = Client(failed, Response({"data": {"data": []}}))
        callback = AsyncMock()
        with patch("crawlers.admin_api_http.asyncio.sleep", new_callable=AsyncMock) as sleep:
            result = await request_admin_json(client, "get", "https://user:secret@api.example/adminapi/site/site/list?page=19&token=secret", on_retry=callback)
        self.assertEqual([], result["data"]["data"])
        self.assertEqual([], failed.json_calls)
        self.assertEqual(client.calls[0][0], client.calls[1][0])
        self.assertIn("第 19 页", callback.await_args.args[0])
        self.assertNotIn("secret", callback.await_args.args[0])
        sleep.assert_awaited_once_with(5)

    async def test_actual_http_accepts_json_with_wrong_mime_after_a_gateway_error(self):
        calls = 0

        async def handler(_request):
            nonlocal calls
            calls += 1
            if calls == 1:
                return web.Response(status=502, text="<svg>gateway error</svg>", content_type="image/svg+xml")
            return web.Response(text=json.dumps({"data": {"data": []}}), content_type="text/plain")

        app = web.Application()
        app.router.add_get("/adminapi/site/site/list", handler)
        runner = web.AppRunner(app)
        await runner.setup()
        try:
            site = web.TCPSite(runner, "127.0.0.1", 0)
            await site.start()
            port = site._server.sockets[0].getsockname()[1]
            async with aiohttp.ClientSession() as client:
                with patch("crawlers.admin_api_http.asyncio.sleep", new_callable=AsyncMock):
                    data = await request_admin_json(client, "get", f"http://127.0.0.1:{port}/adminapi/site/site/list?page=19")
            self.assertEqual([], page_items(data))
            self.assertEqual(2, calls)
        finally:
            await runner.cleanup()

    async def test_svg_empty_and_truncated_json_never_become_an_empty_page(self):
        client = Client(*(Response(mime="", error=ValueError("<svg>SECRET</svg>")) for _ in range(4)))
        with patch("crawlers.admin_api_http.asyncio.sleep", new_callable=AsyncMock) as sleep:
            with self.assertRaisesRegex(AdminApiError, "非 JSON.*共尝试 4 次") as caught:
                await request_admin_json(client, "get", "https://api.example/list?page=19")
        self.assertNotIn("SECRET", str(caught.exception))
        self.assertEqual([5, 10, 20], [call.args[0] for call in sleep.await_args_list])
        with self.assertRaisesRegex(AdminApiError, "缺少有效分页列表"):
            page_items({"message": "upstream error"})

    async def test_transient_ssl_and_timeout_retry_without_disabling_verification(self):
        for error in (ssl.SSLError(8, "unexpected EOF during handshake"), asyncio.TimeoutError()):
            client = Client(Response(error=error), Response({"data": []}))
            with patch("crawlers.admin_api_http.asyncio.sleep", new_callable=AsyncMock):
                await request_admin_json(client, "get", "https://api.example/list")
            self.assertEqual(2, len(client.calls))
            self.assertTrue(all("ssl" not in kwargs for _, kwargs in client.calls))

    async def test_certificate_and_protocol_errors_fail_with_actionable_messages(self):
        for error, expected in ((ssl.SSLCertVerificationError(1, "CERTIFICATE_VERIFY_FAILED"), "证书校验失败"),
                                (ssl.SSLError(1, "WRONG_VERSION_NUMBER"), "协议或端口不匹配")):
            client = Client(Response(error=error))
            with patch("crawlers.admin_api_http.asyncio.sleep", new_callable=AsyncMock) as sleep:
                with self.assertRaisesRegex(AdminApiError, expected):
                    await request_admin_json(client, "get", "https://api.example/list")
            sleep.assert_not_awaited()
            self.assertEqual(1, len(client.calls))

    async def test_actual_tls_rejects_untrusted_certificate_and_accepts_trusted_ca(self):
        key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
        subject = x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, "localhost")])
        now = datetime.now(timezone.utc)
        certificate = (
            x509.CertificateBuilder().subject_name(subject).issuer_name(subject)
            .public_key(key.public_key()).serial_number(x509.random_serial_number())
            .not_valid_before(now - timedelta(minutes=1)).not_valid_after(now + timedelta(days=1))
            .add_extension(x509.SubjectAlternativeName([x509.IPAddress(ipaddress.ip_address("127.0.0.1"))]), critical=False)
            .add_extension(x509.BasicConstraints(ca=True, path_length=None), critical=True)
            .sign(key, hashes.SHA256())
        )

        async def handler(_request):
            return web.json_response({"data": {"data": []}})

        with tempfile.TemporaryDirectory() as folder:
            cert_path, key_path = Path(folder) / "cert.pem", Path(folder) / "key.pem"
            cert_path.write_bytes(certificate.public_bytes(serialization.Encoding.PEM))
            key_path.write_bytes(key.private_bytes(serialization.Encoding.PEM,
                                                   serialization.PrivateFormat.PKCS8,
                                                   serialization.NoEncryption()))
            server_ssl = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
            server_ssl.load_cert_chain(cert_path, key_path)
            app = web.Application()
            app.router.add_get("/list", handler)
            runner = web.AppRunner(app)
            await runner.setup()
            try:
                site = web.TCPSite(runner, "127.0.0.1", 0, ssl_context=server_ssl)
                await site.start()
                port = site._server.sockets[0].getsockname()[1]
                url = f"https://127.0.0.1:{port}/list"
                async with aiohttp.ClientSession() as client:
                    with patch("crawlers.admin_api_http.asyncio.sleep", new_callable=AsyncMock) as sleep:
                        with self.assertRaisesRegex(AdminApiError, "SSL 证书校验失败"):
                            await request_admin_json(client, "get", url)
                    sleep.assert_not_awaited()
                trusted_ssl = ssl.create_default_context(cafile=str(cert_path))
                async with aiohttp.ClientSession(connector=aiohttp.TCPConnector(ssl=trusted_ssl)) as client:
                    data = await request_admin_json(client, "get", url)
                self.assertEqual([], page_items(data))
            finally:
                await runner.cleanup()

    async def test_unauthorized_is_not_retried_and_rate_limit_honors_bounded_delay(self):
        client = Client(Response(status=401))
        with self.assertRaisesRegex(AdminApiError, "HTTP 401"):
            await request_admin_json(client, "get", "https://api.example/list")
        client = Client(Response(status=429, headers={"Retry-After": "999"}), Response({"data": []}))
        with patch("crawlers.admin_api_http.asyncio.sleep", new_callable=AsyncMock) as sleep:
            await request_admin_json(client, "get", "https://api.example/list")
        sleep.assert_awaited_once_with(30)

    async def test_page_retry_does_not_skip_or_duplicate_items_and_total_prevents_truncation(self):
        crawler = AsyncSiteCrawler("https://api.example", "admin", "secret", page_size=100)
        crawler.client = Client(
            Response({"data": {"data": [{"site_domain": "first.example"}], "total": "2"}}),
            Response(status=502),
            Response({"data": {"data": [{"site_domain": "second.example"}], "total": 2}}),
        )
        with patch("crawlers.admin_api_http.asyncio.sleep", new_callable=AsyncMock):
            result = await crawler.fetch_site_map()
        self.assertEqual({"first.example", "second.example"}, set(result))
        self.assertEqual(1, crawler.client.calls[0][1]["params"]["page"])
        self.assertEqual(2, crawler.client.calls[1][1]["params"]["page"])
        self.assertEqual(crawler.client.calls[1], crawler.client.calls[2])
        with self.assertRaisesRegex(AdminApiError, "提前返回空列表"):
            has_next_page({"data": {"data": [], "total": 2}}, 0, 2, 100, 1)

    async def test_page_48_gateway_failure_restarts_smaller_snapshot_without_gaps(self):
        requests = []

        async def handler(request):
            page, size = int(request.query["page"]), int(request.query["pageSize"])
            requests.append((page, size))
            if page == 48 and size == 100:
                return web.Response(status=502, text="<html>upstream failed</html>")
            start = (page - 1) * size
            rows = [{"site_domain": f"site-{i}.example", "theme_name": str(size)}
                    for i in range(start, min(start + size, 4750))]
            return web.json_response({"data": {"data": rows, "total": 4750}})

        app = web.Application()
        app.router.add_get("/adminapi/site/site/list", handler)
        runner = web.AppRunner(app)
        await runner.setup()
        try:
            site = web.TCPSite(runner, "127.0.0.1", 0)
            await site.start()
            port = site._server.sockets[0].getsockname()[1]
            crawler = AsyncSiteCrawler(f"http://127.0.0.1:{port}", "admin", "secret", on_retry=AsyncMock())
            async with aiohttp.ClientSession() as client:
                crawler.client = client
                with patch("crawlers.admin_api_http.asyncio.sleep", new_callable=AsyncMock):
                    result = await crawler.fetch_site_map()
            self.assertEqual({f"site-{i}.example" for i in range(4750)}, set(result))
            self.assertEqual({"50"}, {row["theme_name"] for row in result.values()})
            self.assertEqual(4, requests.count((48, 100)))
            self.assertEqual((1, 50), requests[51])
            self.assertEqual((95, 50), requests[-1])
            self.assertTrue(any("从第 1 页重新拉取" in call.args[0]
                                for call in crawler.on_retry.await_args_list))
        finally:
            await runner.cleanup()

    async def test_gateway_fallback_is_bounded_and_still_fails_closed(self):
        client = Client(*(Response(status=502) for _ in range(16)))
        with patch("crawlers.admin_api_http.asyncio.sleep", new_callable=AsyncMock):
            with self.assertRaisesRegex(AdminApiError, "HTTP 502.*未保存不完整数据"):
                await fetch_admin_pages(client, "https://api.example/list", page_size=100)
        self.assertEqual([100] * 4 + [50] * 4 + [25] * 4 + [20] * 4,
                         [kwargs["params"]["pageSize"] for _, kwargs in client.calls])

    async def test_certificate_unauthorized_and_invalid_json_do_not_restart_snapshot(self):
        for responses in (
            [Response(error=ssl.SSLCertVerificationError(1, "CERTIFICATE_VERIFY_FAILED"))],
            [Response(status=401)],
            [Response(error=ValueError("bad JSON")) for _ in range(4)],
        ):
            client = Client(*responses)
            with patch("crawlers.admin_api_http.asyncio.sleep", new_callable=AsyncMock):
                with self.assertRaises(AdminApiError):
                    await fetch_admin_pages(client, "https://api.example/list")
            self.assertEqual(len(responses), len(client.calls))
            self.assertTrue(all(kwargs["params"]["pageSize"] == 100 for _, kwargs in client.calls))

    async def test_both_crawler_sessions_close_connections_and_keep_ssl_configuration(self):
        connector_factory = aiohttp.TCPConnector
        for verify in (True, False):
            for crawler in (AsyncSiteCrawler("https://api.example", "admin", "secret", verify_ssl=verify),
                            AsyncSiteIndexCrawler("https://api.example", "admin", "secret", verify_ssl=verify)):
                crawler.login = AsyncMock()
                if isinstance(crawler, AsyncSiteCrawler):
                    crawler.fetch_site_map = AsyncMock(return_value={})
                    crawler.fetch_domains = AsyncMock(return_value=[])
                else:
                    crawler.fetch = AsyncMock(return_value=[])
                with patch("aiohttp.TCPConnector", wraps=connector_factory) as factory:
                    await crawler.run()
                factory.assert_called_once_with(ssl=verify, force_close=True)
                self.assertTrue(crawler.client.closed)

    async def test_indexing_uses_the_same_retry_and_snapshot_validation(self):
        crawler = AsyncSiteIndexCrawler("https://api.example", "admin", "secret")
        crawler.client = Client(Response(status=503), Response({"data": {"data": [{
            "site_domain": "built.example", "site_status": 2, "ymd": "20261102", "google_count": 42,
        }], "total": 1}}))
        with patch("crawlers.admin_api_http.asyncio.sleep", new_callable=AsyncMock):
            records = await crawler.fetch()
        self.assertEqual(1, len(records))
        self.assertEqual(42, records[0]["index_count"])

    async def test_failed_snapshot_never_reaches_site_writes_or_advances_cursor(self):
        from consumers.site_consumer import SiteConsumer
        consumer = SiteConsumer.__new__(SiteConsumer)
        consumer.repo = AsyncMock()
        consumer._upsert_site_info = AsyncMock()
        consumer._publish_result = Mock()
        crawler = Mock()
        crawler.run = AsyncMock(side_effect=AdminApiError("第 19 页 HTTP 502，重试失败"))
        with patch("consumers.site_consumer.AsyncSiteCrawler", return_value=crawler):
            with self.assertRaises(AdminApiError):
                await consumer.process({"task_id": "failure-test", "payload": {"platform": {"baseUrl": "https://api.example"}}})
        consumer._upsert_site_info.assert_not_awaited()
        consumer.repo.update_cursor.assert_not_awaited()
        consumer._publish_result.assert_called_once()
        self.assertEqual("failed", consumer._publish_result.call_args.args[1])


if __name__ == "__main__":
    unittest.main()
