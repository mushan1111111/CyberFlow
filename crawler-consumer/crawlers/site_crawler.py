"""
站点爬虫执行器 —— 通过管理平台 API 异步获取站点域名列表与站点映射信息。

本模块使用 aiohttp 实现异步 HTTP 客户端，步骤为：
1. 登录管理平台获取 JWT Bearer Token
2. 分页拉取站点映射（domain → theme_name, product_category）
3. 分页拉取域名列表，合并站点映射信息，过滤超级管理员和已禁用域名
4. 返回域名记录列表供 SiteConsumer 写入数据库

支持增量爬取（通过 since 参数过滤更新日期）。
"""

import aiohttp
from loguru import logger
from crawlers.site_index_crawler import normalize_datetime
from crawlers.admin_api_http import request_admin_json, fetch_admin_pages


class AsyncSiteCrawler:
    """异步站点爬虫 —— 从管理平台 API 获取站点域名和详情。

    通过 HTTP API 登录管理平台，分页获取站点映射和域名列表，
        过滤超级管理员域名，并可按策略只保留已建站域名，返回结构化的站点记录。

    参数:
        username (str): 管理平台用户名
        password (str): 管理平台密码
    """

    def __init__(
        self,
        base_url: str,
        username: str,
        password: str,
        verify_ssl: bool = True,
        page_size: int = 100,
        skip_site_check: bool = True,
        fetch_admin_login_url: bool = False,
        filter_built_only: bool = False,
        site_map_only: bool = False,
        on_retry=None,
    ):
        """初始化 AsyncSiteCrawler。

        参数:
            username (str): 管理平台登录用户名
            password (str): 管理平台登录密码
            site_map_only (bool): 只保留出现在 site/site/list 中的域名。
                site/site/list 受账号权限限制，只返回当前登录账号名下的站点，
                因此开启后即等价于「只处理这个账号自己的站点」。
        """
        self.base_url = base_url.rstrip("/")
        self.username = username
        self.password = password
        self.verify_ssl = verify_ssl
        self.page_size = max(1, int(page_size))
        self.skip_site_check = skip_site_check
        self.fetch_admin_login_url = fetch_admin_login_url
        self.filter_built_only = filter_built_only
        self.site_map_only = site_map_only
        self.on_retry = on_retry
        self.client: aiohttp.ClientSession | None = None
        self.token: str | None = None
        self.retired_domains: list[dict] = []
        # server_name -> server_ip, built from the full site/site/list snapshot.
        # domain/domain/list carries only server_name (no IP), so this map lets
        # us fill the IP for domains the sync account cannot see in site/list
        # and, more importantly, refresh stale IPs after a site is moved to a
        # different server.  Names mapped to more than one IP are ambiguous and
        # deliberately left out so we never guess.
        self.server_ip_by_name: dict[str, str] = {}

    async def login(self) -> str:
        """登录管理平台，获取 JWT Bearer Token。

        向 /adminapi/login 发送 POST 请求，使用用户名/密码认证，
        从响应中提取 access_token。

        返回:
            str: JWT 访问令牌

        异常:
            Exception: 登录失败时抛出，不包含账号密码或响应体
        """
        data = await request_admin_json(self.client, "post",
            f"{self.base_url}/adminapi/login",
            json={"username": self.username, "password": self.password},
            on_retry=self.on_retry,
        )
        payload = data.get("data")
        self.token = (payload.get("access_token") if isinstance(payload, dict) else None) or data.get("access_token")
        if not isinstance(self.token, str) or not self.token.strip():
            raise RuntimeError("站点管理平台登录失败：未返回 access_token，请检查账号和密码")
        logger.success("🔓 Site crawler logged in")
        return self.token

    def _headers(self):
        """构建带 Bearer Token 的请求头字典。

        返回:
            dict: 包含 Authorization 头的字典
        """
        return {"Authorization": f"Bearer {self.token}"}

    async def fetch_site_map(self) -> dict:
        """获取站点映射：domain → {theme_name, product_category, admin_name}。

        分页拉取 /adminapi/site/site/list 接口，构建域名到站点详情的映射字典，
        供后续域名列表查询时关联使用。

        返回:
            dict: 以 domain 为键，站点详情为值的映射字典
        """
        site_map = {}
        server_ips: dict[str, set[str]] = {}
        items = await fetch_admin_pages(
            self.client, f"{self.base_url}/adminapi/site/site/list",
            page_size=self.page_size, headers=self._headers(), on_retry=self.on_retry,
        )
        for item in items:
            server_info = item.get("server_info") if isinstance(item.get("server_info"), dict) else {}
            # Collect the authoritative server name -> IP mapping from every
            # row of the snapshot, including rows whose domain is missing.
            name = str(server_info.get("server_name") or "").strip()
            ip = str(server_info.get("server_ip") or "").strip()
            if name and ip:
                server_ips.setdefault(name, set()).add(ip)
            domain = item.get("site_domain", "").strip()
            if domain:
                admin_info = item.get("admin_info") if isinstance(item.get("admin_info"), dict) else {}
                site_map[domain] = {
                    "theme_name": item.get("theme_name", ""),
                    "product_category": item.get("product_category", ""),
                    "cat_names": item.get("cat_names") or [],
                    "site_tag": self._site_tag(item.get("site_tag")),
                    "builder_username": admin_info.get("username") or "",
                    "admin_name": item.get("admin_name") or admin_info.get("realname") or "",
                    "user_group": item.get("user_group") or item.get("site_group") or "",
                    "server_name": server_info.get("server_name") or item.get("site_fwq_name") or item.get("fwq_name") or "",
                    "server_ip": server_info.get("server_ip") or "",
                    # site/list.adddate is the actual site build time.
                    "created_at": normalize_datetime(
                        item.get("adddate") or item.get("create_data") or item.get("created_at")
                    ),
                }
        # An ambiguous name (two IPs in the same snapshot) is unsafe to use as
        # a fallback; leave it to the per-domain server_info path instead.
        self.server_ip_by_name = {
            name: next(iter(ips)) for name, ips in server_ips.items() if len(ips) == 1
        }
        if len(server_ips) != len(self.server_ip_by_name):
            logger.warning(
                f"⚠️ {len(server_ips) - len(self.server_ip_by_name)} server name(s) map to "
                "multiple IPs; skipped in the IP fallback"
            )
        logger.info(f"📋 Site map built: {len(site_map)} domains, "
                    f"{len(self.server_ip_by_name)} server name→IP mappings")
        return site_map

    async def fetch_domains(self, site_map: dict, since: str | None = None) -> list[dict]:
        """分页获取域名列表，支持增量查询。

        拉取 /adminapi/domain/domain/list 接口，过滤以下域名：
        - admin_name 为 "super" 的超级管理员域名
        - filter_built_only 开启时，只保留 status=2 的已建站域名

        若 site_map 中存在对应域名的信息，则合并 theme_name 和 product_category。

        参数:
            site_map (dict): 域名到站点详情的映射字典
            since (str | None): 增量查询起点（ISO 8601 格式），None 表示全量

        返回:
            list[dict]: 结构化站点记录列表，每条含 site_domain、admin_name、
                       username、theme_name、product_category
        """
        results = []
        self.retired_domains = []
        items = await fetch_admin_pages(
            self.client, f"{self.base_url}/adminapi/domain/domain/list",
            page_size=self.page_size,
            params={"updated_since": since} if since else None,
            headers=self._headers(), on_retry=self.on_retry,
        )
        for item in items:
            domain = item.get("domain", "").strip()
            admin_name = item.get("admin_name", "")
            status = item.get("status", 0)
            # Keep non-built domain ownership separately when historical
            # orders exist; the current-site mirror still contains only status=2.
            if admin_name == "super":
                continue
            if str(status).strip() != "2" or not domain:
                if domain:
                    details = site_map.get(domain, {})
                    self.retired_domains.append({
                        "site_domain": domain,
                        "admin_name": admin_name or details.get("admin_name") or "",
                        "user_group": details.get("user_group") or self._user_group(admin_name),
                        "theme_name": details.get("theme_name") or "",
                        "product_category": details.get("product_category") or "",
                        "cat_names": details.get("cat_names") or [],
                        "site_tag": details.get("site_tag", 0),
                        "domain_applied_at": normalize_datetime(
                            item.get("add_date") or item.get("add_time") or item.get("created_at")
                        ),
                        "created_at": details.get("created_at"),
                    })
                continue
            # The local table is an authoritative mirror of currently built sites.
            applied_at = normalize_datetime(
                item.get("add_date") or item.get("add_time") or item.get("created_at")
            )
            record = {
                "site_domain": domain,
                "admin_name": admin_name,
                "user_group": self._user_group(admin_name),
                "username": self.username,
                "server_name": item.get("server_name") or "",
                "server_ip": "",
                "last_submitted_at": normalize_datetime(item.get("last_submit")),
                # domain/list owns month attribution; site/list owns the
                # later, actual build timestamp displayed in site lists.
                "domain_applied_at": applied_at,
                "created_at": applied_at,
            }
            # 从站点映射中合并主题和分类信息
            mapped = site_map.get(domain)
            if mapped:
                record["theme_name"] = mapped["theme_name"]
                record["product_category"] = mapped["product_category"]
                record["builder_username"] = mapped.get("builder_username") or ""
                record["server_name"] = record.get("server_name") or mapped.get("server_name")
                record["server_ip"] = mapped.get("server_ip") or ""
                record["created_at"] = mapped.get("created_at") or applied_at
                record["cat_names"] = mapped.get("cat_names") or []
                record["site_tag"] = mapped.get("site_tag", 0)
                # The platform only ever returns the category array
                # (cat_names); the single product_category field comes back
                # empty.  Mirror the array into it so exports, filters and
                # the category grouping all have something to work with.
                if not record.get("product_category") and record["cat_names"]:
                    record["product_category"] = "、".join(
                        str(name).strip() for name in record["cat_names"]
                        if str(name).strip()
                    )
                record["user_group"] = (
                    mapped.get("user_group")
                    or self._user_group(record.get("admin_name"))
                )
            elif self.site_map_only:
                # Personal syncs may only touch rows the account can
                # actually see in site/site/list.
                continue
            # domain/list carries server_name but never server_ip.  When the
            # per-domain site/list row is missing (the account cannot see that
            # site), fall back to the server-name mapping built from the same
            # snapshot.  The name here is the *current* server, so this also
            # refreshes a stale IP after a site is moved: site_info's upsert
            # replaces the old IP whenever the incoming value is non-empty.
            if not record.get("server_ip"):
                name = str(record.get("server_name") or "").strip()
                if name and (mapped_ip := self.server_ip_by_name.get(name)):
                    record["server_ip"] = mapped_ip
            results.append(record)
        logger.info(f"📦 Fetched {len(results)} domains (since={since})")
        return results

    @staticmethod
    def _user_group(admin_name: str) -> str | None:
        """Derive an initial group for new sites without assuming A/B/C/D."""
        normalized = str(admin_name or "").strip()
        if "-" not in normalized:
            return None
        prefix = normalized.split("-", 1)[0].strip()
        return prefix if prefix and len(prefix) <= 32 and prefix.replace("_", "").isalnum() else None

    @staticmethod
    def _site_tag(value) -> int:
        try:
            tag = int(value)
        except (TypeError, ValueError):
            return 0
        return tag if tag in {0, 1, 2} else 0

    async def run(self, since: str | None = None) -> tuple[list[dict], str | None]:
        """执行完整的站点爬取流程。

        创建 aiohttp Session（遵循平台 SSL 校验配置，60 秒超时），
        依次执行登录、获取站点映射、获取域名列表。

        参数:
            since (str | None): 增量查询时间戳，None 表示全量爬取

        返回:
            tuple[list[dict], str | None]: (站点记录列表, 新游标值)
                - 站点记录列表在 SiteConsumer 中用于写入数据库
                - 新游标值当前返回 None（由 Consumer 自行生成）
        """
        self.client = aiohttp.ClientSession(
            connector=aiohttp.TCPConnector(ssl=self.verify_ssl, force_close=True),
            timeout=aiohttp.ClientTimeout(total=60, sock_connect=15, sock_read=45),
        )
        try:
            await self.login()
            site_map = await self.fetch_site_map()
            records = await self.fetch_domains(site_map, since)
            return records, None
        finally:
            await self.client.close()
