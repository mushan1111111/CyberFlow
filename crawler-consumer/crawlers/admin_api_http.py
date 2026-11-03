"""Bounded, status-aware requests for the admin API's snapshot crawlers."""

import asyncio
import math
import socket
import ssl
from urllib.parse import parse_qs, urlsplit

import aiohttp
from loguru import logger


class AdminApiError(RuntimeError):
    pass


class AdminApiRetryExhausted(AdminApiError):
    def __init__(self, message, status=None):
        super().__init__(message)
        self.status = status


class _RetryableResponse(Exception):
    def __init__(self, reason, delay=None, status=None):
        self.reason = reason
        self.delay = delay
        self.status = status


def _request_label(method, url, params):
    parsed = urlsplit(url)
    page = (params or {}).get("page") or (params or {}).get("page_no") or parse_qs(parsed.query).get("page", [None])[0]
    return f"{method.upper()} {parsed.path}" + (f"（第 {page} 页）" if page else "")


def _retry_after(response):
    try:
        value = float(response.headers.get("Retry-After", ""))
        return min(30, max(0, value)) if math.isfinite(value) else None
    except (TypeError, ValueError):
        return None


async def request_admin_json(client, method, url, *, on_retry=None, max_attempts=4,
                             validate_business=True, allow_list=False, **kwargs):
    """Retry one request in place; never expose credentials, tokens or response bodies in errors."""
    label = _request_label(method, url, kwargs.get("params"))
    if max_attempts < 1:
        raise ValueError("max_attempts must be positive")
    for attempt in range(1, max_attempts + 1):
        delay = None
        failure_status = None
        try:
            async with getattr(client, method.lower())(url, **kwargs) as response:
                status = response.status
                if status in {408, 425, 429, 500, 502, 503, 504}:
                    raise _RetryableResponse(f"HTTP {status}", _retry_after(response), status)
                if not 200 <= status < 300:
                    raise AdminApiError(f"{label}：HTTP {status}，请检查接口地址、账号和登录权限")
                try:
                    # Some admin gateways omit or mislabel Content-Type even for valid JSON.
                    # HTML/SVG/empty responses still fail JSON decoding and are never accepted as empty pages.
                    data = await response.json(content_type=None)
                except (ValueError, UnicodeError) as error:
                    mime = (response.headers.get("Content-Type") or "未提供")[:120]
                    raise _RetryableResponse(f"HTTP {status} 返回非 JSON 或空内容（Content-Type: {mime}）") from error
                if allow_list and isinstance(data, list):
                    return data
                if not isinstance(data, dict):
                    raise _RetryableResponse("接口响应不是 JSON 对象")
                code = data.get("code")
                if isinstance(code, str) and code.isdigit():
                    code = int(code)
                if isinstance(code, int) and code in {408, 425, 429, 500, 502, 503, 504}:
                    raise _RetryableResponse(f"接口返回错误码 {code}", status=code)
                if validate_business and ((isinstance(code, int) and not isinstance(code, bool) and code >= 400) or data.get("success") is False):
                    raise AdminApiError(f"{label}：接口返回业务错误，请检查平台状态或登录权限")
                return data
        except (aiohttp.ClientConnectorCertificateError, ssl.CertificateError) as error:
            raise AdminApiError(
                f"{label}：SSL 证书校验失败，请检查证书有效期、证书链、系统时间，"
                "并使用与证书匹配的 API 域名"
            ) from error
        except (aiohttp.ClientSSLError, ssl.SSLError) as error:
            reason = str(error).upper()
            if "CERTIFICATE_VERIFY_FAILED" in reason:
                raise AdminApiError(f"{label}：SSL 证书校验失败，请检查证书链和 API 域名") from error
            if "WRONG_VERSION_NUMBER" in reason:
                raise AdminApiError(f"{label}：SSL 协议或端口不匹配，请检查 API 地址的 http/https 协议和端口") from error
            failure = "SSL 握手或连接中断"
        except _RetryableResponse as error:
            failure, delay = error.reason, error.delay
            failure_status = error.status
        except aiohttp.ClientConnectorError as error:
            underlying = error.os_error
            target = urlsplit(url)
            address = f"{target.hostname}:{target.port or (443 if target.scheme == 'https' else 80)}"
            if isinstance(underlying, socket.gaierror):
                reason = "DNS 解析失败，请检查运行消费者的机器或容器的 DNS 配置"
            elif isinstance(underlying, ConnectionRefusedError):
                reason = "连接被拒绝，请检查服务监听端口和防火墙"
            elif isinstance(underlying, ConnectionResetError):
                reason = "连接被重置，请检查网络、代理和 TLS 握手链路"
            else:
                reason = "连接建立失败，请检查网络、代理、DNS 和目标端口"
            failure = f"无法连接 {address}：{reason}（{type(underlying).__name__}，errno={getattr(underlying, 'errno', None)}）"
        except (aiohttp.ClientConnectionError, aiohttp.ClientPayloadError, asyncio.TimeoutError) as error:
            failure = "请求超时" if isinstance(error, asyncio.TimeoutError) else "网络连接或响应传输中断"
        except aiohttp.ClientError as error:
            raise AdminApiError(f"{label}：请求失败（{type(error).__name__}），请检查 API 地址及重定向配置") from error

        if attempt == max_attempts:
            raise AdminApiRetryExhausted(
                f"{label}：{failure}，共尝试 {max_attempts} 次仍失败；本次同步停止，未保存不完整数据",
                status=failure_status,
            )
        wait = delay if delay is not None else min(5 * 2 ** (attempt - 1), 30)
        message = f"{label}：{failure}，{wait:g} 秒后重试（{attempt}/{max_attempts}）"
        logger.warning(message)
        if on_retry is not None:
            await on_retry(message)
        await asyncio.sleep(wait)


async def fetch_admin_pages(client, url, *, page_size=100, params=None, on_retry=None, **kwargs):
    """Return only a complete snapshot, restarting with smaller pages after gateway failures.

    Changing pageSize changes the offset of every page, so discard the earlier
    pages and start at page 1 instead of mixing two different pagination ranges.
    """
    size = max(1, int(page_size))
    minimum = min(size, 20)
    while True:
        records = []
        page = 1
        try:
            while True:
                data = await request_admin_json(
                    client, "get", url,
                    params={**(params or {}), "page": page, "pageSize": size},
                    on_retry=on_retry, **kwargs,
                )
                items = page_items(data)
                records.extend(items)
                if not has_next_page(data, len(items), page, size, len(records)):
                    return records
                page += 1
                await asyncio.sleep(0.3)
        except AdminApiRetryExhausted as error:
            # Smaller payloads can reduce upstream query/serialization load.
            # Authentication, certificate and malformed-data errors must not
            # trigger a new snapshot or be mistaken for an empty page.
            if error.status not in {500, 502, 503, 504} or size <= minimum:
                raise
            smaller = max(minimum, size // 2)
            message = (
                f"{_request_label('get', url, {'page': page})}：网关持续失败，"
                f"分页大小从 {size} 降至 {smaller}，5 秒后从第 1 页重新拉取完整数据"
            )
            logger.warning(message)
            if on_retry is not None:
                await on_retry(message)
            await asyncio.sleep(5)
            size = smaller


def page_items(data):
    """An explicit empty list is valid; a missing list is an invalid snapshot, not end-of-data."""
    payload = data.get("data")
    if isinstance(payload, list):
        if any(not isinstance(item, dict) for item in payload):
            raise AdminApiError("分页列表包含无效记录，本次同步停止，未保存不完整数据")
        return payload
    for source in (payload, data):
        if not isinstance(source, dict):
            continue
        for key in ("items", "data", "list", "lists", "rows", "records"):
            value = source.get(key)
            if isinstance(value, list):
                if any(not isinstance(item, dict) for item in value):
                    raise AdminApiError("分页列表包含无效记录，本次同步停止，未保存不完整数据")
                return value
    raise AdminApiError("接口响应缺少有效分页列表，本次同步停止，未保存不完整数据")


def page_total(data):
    payload = data.get("data")
    for source in (payload, data):
        if isinstance(source, dict) and (source.get("total") is not None or source.get("count") is not None):
            value = source.get("total", source.get("count"))
            if isinstance(value, int) and not isinstance(value, bool) and value >= 0:
                return value
            if isinstance(value, str) and value.isdigit():
                return int(value)
    return None


def has_next_page(data, count, page, page_size, received):
    payload = data.get("data")
    metadata = payload if isinstance(payload, dict) else data
    total = page_total(data)
    more = metadata.get("has_more")
    current, last = metadata.get("current_page", page), metadata.get("last_page")
    page_more = isinstance(current, int) and isinstance(last, int) and current < last
    if count == 0 and ((total is not None and received < total) or more is True or page_more):
        raise AdminApiError(f"第 {page} 页提前返回空列表，但分页信息显示还有数据；本次同步停止，未保存不完整数据")
    if total is not None:
        return received < total
    if isinstance(more, bool):
        return more
    if isinstance(current, int) and isinstance(last, int):
        return page_more
    return count >= page_size
