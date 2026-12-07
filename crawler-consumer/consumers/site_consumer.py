"""
站点信息消费者 —— 监听 site.crawl 队列，执行站点信息增量爬取。

处理流程:
1. 从 RabbitMQ 消费任务消息（包含 task_id 和 payload）
2. 将任务状态更新为 RUNNING
3. 调用 AsyncSiteCrawler 登录管理平台，获取域名列表和站点映射
4. 将爬取的站点信息 UPSERT 到 site_info 表
5. 更新爬取游标（当前 UTC 时间），标记增量位置
6. 将任务状态更新为 SUCCESS 或 FAILED
7. 将执行结果发布到 task.result 交换机，供 Spring Boot 回调
"""

import time
from datetime import datetime, timezone
from loguru import logger
from consumers.base_consumer import BaseConsumer
from consumers.account_merge import (
    account_group,
    build_account_merge_lookup,
    canonical_account,
    canonical_data_owners,
)
from consumers.order_dedupe import refresh_dedupe_keys
from crawlers.site_crawler import AsyncSiteCrawler
from crawlers.site_index_crawler import AsyncSiteIndexCrawler, normalize_domain
from db.repository import CursorRepository, TaskCancelledError
from config import (
    ADMIN_API_BASE_URL,
    ADMIN_API_USERNAME,
    ADMIN_API_PASSWORD,
    VERIFY_SSL,
    QUEUE_SITE_CRAWL,
    EXCHANGE_TASKS,
)
import pika
import json


class SiteConsumer(BaseConsumer):
    """站点信息爬取消费者 —— 继承自 BaseConsumer。

    监听 RabbitMQ 的 site.crawl 队列，执行站点信息的增量爬取。
    包括登录管理平台、获取域名列表与站点映射、将结果写入 site_info 表。

    参数:
        rabbitmq_url (str): RabbitMQ AMQP 连接 URL
    """

    def __init__(self, rabbitmq_url: str):
        """初始化 SiteConsumer。

        参数:
            rabbitmq_url (str): RabbitMQ AMQP 连接 URL
        """
        super().__init__(QUEUE_SITE_CRAWL, rabbitmq_url)
        self.repo = CursorRepository()

    async def process(self, message: dict):
        """处理站点爬取任务的核心逻辑。

        参数:
            message (dict): 任务消息，格式为:
                {
                    "task_id": "任务ID",
                    "payload": {
                        "username": "管理员用户名",
                        "password": "管理员密码",
                        "cursor": {
                            "last_updated_at": "增量时间戳（可选）"
                        }
                    }
                }

        异常:
            Exception: 任意异常均会记录失败状态并重新抛出
        """
        task_id = message["task_id"]
        payload = message["payload"]
        if message.get("type") == "site_index":
            await self._process_site_index(task_id, payload)
            return
        if message.get("type") == "site_account":
            await self._process_site_account(task_id, payload)
            return

        # 从 payload 中提取增量游标——上次更新时间
        requested_since = payload.get("cursor", {}).get("last_updated_at")

        await self.repo.connect()
        start = time.monotonic()

        try:
            await self.repo.reset_task_log(task_id)
            await self.append_task_log(
                self.repo, task_id,
                f"站点爬取开始：执行已建站全量镜像（原游标={requested_since or '无'}）",
            )
            await self.repo.wait_for_task_control(task_id)
            await self.repo.update_task_status(task_id, "RUNNING", progress=10, progress_message="正在连接站点管理平台")

            platform = payload.get("platform", {})
            strategy = payload.get("strategy", {})
            base_url = platform.get("baseUrl") or platform.get("base_url") or ADMIN_API_BASE_URL
            username = platform.get("username") or ADMIN_API_USERNAME
            password = platform.get("password") or ADMIN_API_PASSWORD
            verify_ssl = _as_bool(platform.get("verifySsl", VERIFY_SSL))
            page_size = int(strategy.get("pageSize", 100))

            async def on_retry(message):
                await self.repo.wait_for_task_control(task_id)
                await self.append_task_log(self.repo, task_id, message)

            crawler = AsyncSiteCrawler(
                base_url,
                username,
                password,
                verify_ssl=verify_ssl,
                page_size=page_size,
                skip_site_check=_as_bool(strategy.get("skipSiteCheck", True)),
                fetch_admin_login_url=_as_bool(strategy.get("fetchAdminLoginUrl", False)),
                filter_built_only=_as_bool(strategy.get("filterBuiltOnly", False)),
                on_retry=on_retry,
            )
            await self.append_task_log(self.repo, task_id, f"已连接站点管理平台，分页大小={page_size}")
            await self.repo.update_task_progress(task_id, 35, "正在拉取站点与域名数据")
            # Deleting domains abandoned upstream requires a complete remote
            # snapshot; an incremental response cannot safely drive deletion.
            records, _ = await crawler.run(since=None)
            await self.append_task_log(self.repo, task_id, f"站点数据拉取完成：获取 {len(records)} 条")

            # 将爬取结果批量 UPSERT 到 site_info 表
            await self.repo.update_task_progress(task_id, 75, f"正在保存 {len(records)} 条站点记录")
            await self.append_task_log(self.repo, task_id, f"开始保存 {len(records)} 条站点记录")
            deleted_sites, deleted_history = await self._upsert_site_info(
                records, payload.get("user_merge_map", {}), crawler.retired_domains
            )
            await self.append_task_log(
                self.repo, task_id,
                f"镜像清理完成：删除废弃站点 {deleted_sites} 个、历史收录 {deleted_history} 条",
            )

            # 以当前 UTC 时间作为新的游标值
            new_cursor = datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
            await self.repo.update_cursor("site_crawler", new_cursor)

            duration_ms = int((time.monotonic() - start) * 1000)
            await self.repo.update_task_status(
                task_id, "SUCCESS", rows_affected=len(records), duration_ms=duration_ms
            )

            self._publish_result(task_id, "success", len(records),
                                {"last_updated_at": new_cursor}, duration_ms)
            await self.append_task_log(self.repo, task_id, f"站点爬取成功：保存 {len(records)} 条，耗时 {duration_ms} ms")
            logger.success(f"✅ Site crawl done: {len(records)} records")

        except TaskCancelledError as e:
            await self.append_task_log(self.repo, task_id, f"站点爬取已取消：{e}")
            logger.info(f"⏹️ Site crawl cancelled by operator: {task_id} ({e})")
            return
        except Exception as e:
            duration_ms = int((time.monotonic() - start) * 1000)
            await self.append_task_log(self.repo, task_id, f"站点爬取失败：{e}")
            await self.repo.update_task_status(
                task_id, "FAILED", error_msg=str(e), duration_ms=duration_ms
            )
            self._publish_result(task_id, "failed", 0, None, duration_ms, str(e))
            logger.error(f"❌ Site crawl failed: {e}")
            raise
        finally:
            await self.repo.close()

    async def _process_site_account(self, task_id: str, payload: dict):
        """Merge theme/category for one member's own sites.

        site/site/list only returns theme_name / product_category for the
        account that is currently logged in, so the global crawl cannot fill
        those fields for everybody.  This job logs in with the member's own
        credentials and merges only the rows that account can see.  It never
        deletes anything: site_info stays an authoritative mirror owned by the
        full site crawl.
        """
        await self.repo.connect()
        start = time.monotonic()
        try:
            await self.repo.reset_task_log(task_id)
            platform = payload.get("platform", {})
            strategy = payload.get("strategy", {})
            username = str(platform.get("username") or "").strip()
            password = str(platform.get("password") or "").strip()
            await self.append_task_log(self.repo, task_id, f"个人站点同步开始：账号={username or '未配置'}")
            if not username or not password:
                raise RuntimeError("未配置个人站点账号或密码，无法同步")
            await self.repo.wait_for_task_control(task_id)
            await self.repo.update_task_status(
                task_id, "RUNNING", progress=10, progress_message="正在用个人账号连接站点管理平台"
            )

            async def on_retry(message):
                await self.repo.wait_for_task_control(task_id)
                await self.append_task_log(self.repo, task_id, message)

            crawler = AsyncSiteCrawler(
                platform.get("baseUrl") or platform.get("base_url") or ADMIN_API_BASE_URL,
                username,
                password,
                verify_ssl=_as_bool(platform.get("verifySsl", VERIFY_SSL)),
                page_size=int(strategy.get("pageSize", 100)),
                site_map_only=True,
                on_retry=on_retry,
            )
            await self.append_task_log(self.repo, task_id, "个人账号登录成功，正在拉取可见站点")
            await self.repo.update_task_progress(task_id, 35, "正在拉取本人站点数据")
            records, _ = await crawler.run(since=None)

            owner_name = str(payload.get("owner_name") or "").strip()
            if owner_name:
                scoped = [r for r in records if str(r.get("admin_name") or "").strip() == owner_name]
                # A stale owner mapping must not silently discard a working sync.
                if scoped:
                    records = scoped
                else:
                    await self.append_task_log(
                        self.repo, task_id,
                        f"未匹配到负责人「{owner_name}」的站点，按平台返回的可见站点处理",
                    )

            if not records:
                raise RuntimeError("该账号未返回任何站点数据，请确认账号密码是否正确、账号下是否有已建站站点")
            await self.append_task_log(self.repo, task_id, f"站点数据拉取完成：获取 {len(records)} 条")

            await self.repo.update_task_progress(task_id, 75, f"正在合并 {len(records)} 条站点记录")
            await self.append_task_log(self.repo, task_id, f"开始合并 {len(records)} 条站点记录")
            rows_affected = await self._merge_site_info(records)
            await self.append_task_log(self.repo, task_id, f"合并完成：处理 {rows_affected} 个站点（仅更新，不删除）")

            duration_ms = int((time.monotonic() - start) * 1000)
            await self.repo.update_task_status(
                task_id, "SUCCESS", rows_affected=rows_affected, duration_ms=duration_ms
            )
            self._publish_result(task_id, "success", rows_affected, None, duration_ms)
            await self.append_task_log(
                self.repo, task_id, f"个人站点同步成功：处理 {rows_affected} 个站点，耗时 {duration_ms} ms"
            )
            logger.success(f"✅ Site account sync done: {rows_affected} records")
        except TaskCancelledError as e:
            await self.append_task_log(self.repo, task_id, f"个人站点同步已取消：{e}")
            logger.info(f"⏹️ Site account sync cancelled by operator: {task_id} ({e})")
            return
        except Exception as e:
            duration_ms = int((time.monotonic() - start) * 1000)
            await self.append_task_log(self.repo, task_id, f"个人站点同步失败：{e}")
            await self.repo.update_task_status(
                task_id, "FAILED", error_msg=str(e), duration_ms=duration_ms
            )
            self._publish_result(task_id, "failed", 0, None, duration_ms, str(e))
            logger.error(f"❌ Site account sync failed: {e}")
            raise
        finally:
            await self.repo.close()

    async def _merge_site_info(self, records: list[dict]) -> int:
        """Upsert the member's own rows without touching anyone else's data.

        Only non-empty remote values overwrite local ones, so a partial
        personal response can never blank out fields the global crawl filled.
        """
        normalized = {
            normalize_domain(r.get("site_domain")): r
            for r in records if normalize_domain(r.get("site_domain"))
        }
        if not normalized:
            return 0

        async with self.repo.pool.acquire() as conn:
            async with conn.cursor() as cur:
                for domain, r in normalized.items():
                    pc = _clean_category(r.get("product_category"))
                    cats = _clean_cat_names(r.get("cat_names"))
                    await cur.execute(
                        """INSERT INTO site_info (username, builder_username, site_domain, server_name, server_ip, admin_name, user_group,
                           theme_name, product_category, cat_names, site_tag, last_submitted_at, domain_applied_at, created_at)
                           VALUES (%s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s)
                           ON DUPLICATE KEY UPDATE
                             builder_username=COALESCE(NULLIF(VALUES(builder_username), ''), builder_username),
                             server_name=COALESCE(NULLIF(VALUES(server_name), ''), server_name),
                             server_ip=COALESCE(NULLIF(VALUES(server_ip), ''), server_ip),
                             admin_name=COALESCE(NULLIF(VALUES(admin_name), ''), admin_name),
                             user_group=COALESCE(NULLIF(site_info.user_group, ''), NULLIF(VALUES(user_group), '')),
                             theme_name=COALESCE(NULLIF(VALUES(theme_name), ''), theme_name),
                             product_category=COALESCE(NULLIF(VALUES(product_category), ''), product_category),
                             cat_names=COALESCE(NULLIF(VALUES(cat_names), CAST('[]' AS JSON)), cat_names),
                             -- A personal response may omit the tag; only upgrade
                             -- it, never downgrade a known batch/copy site to 0.
                             site_tag=CASE WHEN VALUES(site_tag) > 0 THEN VALUES(site_tag) ELSE site_tag END,
                             last_submitted_at=COALESCE(VALUES(last_submitted_at), last_submitted_at),
                             domain_applied_at=COALESCE(VALUES(domain_applied_at), domain_applied_at),
                             created_at=COALESCE(VALUES(created_at), created_at)""",
                        (r.get("username"), r.get("builder_username"), domain, r.get("server_name"),
                         r.get("server_ip"), r.get("admin_name"),
                         r.get("user_group"), r.get("theme_name"), pc,
                         cats, r.get("site_tag", 0),
                         r.get("last_submitted_at"), r.get("domain_applied_at"), r.get("created_at")),
                    )
                await cur.executemany(
                    """UPDATE orders o
                       JOIN site_info s ON LOWER(CASE WHEN LEFT(TRIM(o.product_host), 4)='www.'
                           THEN SUBSTRING(TRIM(o.product_host), 5) ELSE TRIM(o.product_host) END)
                           = LOWER(CASE WHEN LEFT(TRIM(s.site_domain), 4)='www.'
                           THEN SUBSTRING(TRIM(s.site_domain), 5) ELSE TRIM(s.site_domain) END)
                       SET o.admin_name=s.admin_name,
                           o.theme_name=s.theme_name,
                           o.product_category=s.product_category,
                           o.site_tag=s.site_tag
                       WHERE LOWER(CASE WHEN LEFT(TRIM(s.site_domain), 4)='www.'
                           THEN SUBSTRING(TRIM(s.site_domain), 5) ELSE TRIM(s.site_domain) END)=%s""",
                    [(domain,) for domain in normalized],
                )
        return len(normalized)

    async def _process_site_index(self, task_id: str, payload: dict):
        """Fetch and persist today's indexing snapshot for every remote site."""
        await self.repo.connect()
        start = time.monotonic()
        try:
            await self.repo.reset_task_log(task_id)
            await self.append_task_log(self.repo, task_id, "收录统计开始")
            await self.repo.wait_for_task_control(task_id)
            await self.repo.update_task_status(
                task_id, "RUNNING", progress=10, progress_message="正在连接收录统计平台"
            )
            platform = payload.get("platform", {})
            strategy = payload.get("strategy", {})
            async def on_retry(message):
                await self.repo.wait_for_task_control(task_id)
                await self.append_task_log(self.repo, task_id, message)

            crawler = AsyncSiteIndexCrawler(
                platform.get("baseUrl") or platform.get("base_url") or ADMIN_API_BASE_URL,
                platform.get("username") or ADMIN_API_USERNAME,
                platform.get("password") or ADMIN_API_PASSWORD,
                verify_ssl=_as_bool(platform.get("verifySsl", VERIFY_SSL)),
                page_size=int(strategy.get("pageSize", 100)),
                on_retry=on_retry,
            )
            await self.append_task_log(self.repo, task_id, f"已连接收录统计平台，分页大小={crawler.page_size}")
            await self.repo.update_task_progress(task_id, 35, "正在拉取站点收录统计")
            records = await crawler.run()
            await self.append_task_log(self.repo, task_id, f"收录数据拉取完成：获取 {len(records)} 条")
            await self.repo.update_task_progress(task_id, 80, f"正在保存 {len(records)} 条收录记录")
            await self.append_task_log(self.repo, task_id, f"开始保存 {len(records)} 条收录记录")
            rows_affected, skipped_records, deleted_history = await self._upsert_index_history(records)
            await self.append_task_log(
                self.repo, task_id,
                f"收录关联校验完成：跳过未匹配已建站主数据 {skipped_records} 条、"
                f"清理孤立收录历史 {deleted_history} 条",
            )
            new_cursor = datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
            await self.repo.update_cursor("site_index_crawler", new_cursor)

            duration_ms = int((time.monotonic() - start) * 1000)
            await self.repo.update_task_status(
                task_id, "SUCCESS", rows_affected=rows_affected, duration_ms=duration_ms
            )
            self._publish_result(
                task_id, "success", rows_affected,
                {"last_recorded_at": new_cursor}, duration_ms,
            )
            await self.append_task_log(self.repo, task_id, f"收录统计成功：保存 {rows_affected} 条，耗时 {duration_ms} ms")
            logger.success(f"✅ Site index crawl done: {rows_affected} records")
        except TaskCancelledError as e:
            await self.append_task_log(self.repo, task_id, f"收录统计已取消：{e}")
            logger.info(f"⏹️ Site index crawl cancelled by operator: {task_id} ({e})")
            return
        except Exception as e:
            duration_ms = int((time.monotonic() - start) * 1000)
            await self.append_task_log(self.repo, task_id, f"收录统计失败：{e}")
            await self.repo.update_task_status(
                task_id, "FAILED", error_msg=str(e), duration_ms=duration_ms
            )
            self._publish_result(task_id, "failed", 0, None, duration_ms, str(e))
            logger.error(f"❌ Site index crawl failed: {e}")
            raise
        finally:
            await self.repo.close()

    async def _upsert_index_history(self, records: list[dict]) -> tuple[int, int, int]:
        """Refresh indexing only for sites present in the built-site master."""
        normalized = {
            normalize_domain(r.get("site_domain")): r
            for r in records if normalize_domain(r.get("site_domain"))
        }
        if not normalized:
            raise RuntimeError("远端未返回任何已建站收录数据，已停止镜像清理")
        remote_count = len(normalized)

        async with self.repo.pool.acquire() as conn:
            async with conn.cursor() as cur:
                await cur.execute(
                    """SELECT LOWER(CASE WHEN LEFT(TRIM(site_domain), 4)='www.'
                           THEN SUBSTRING(TRIM(site_domain), 5) ELSE TRIM(site_domain) END)
                       FROM site_info"""
                )
                built_domains = {row[0] for row in await cur.fetchall()}
                normalized = {
                    domain: item for domain, item in normalized.items()
                    if domain in built_domains
                }
                if not normalized:
                    raise RuntimeError("收录数据未匹配到已建站主数据，已停止入库")
                for item in normalized.values():
                    if not item.get("recorded_at"):
                        raise RuntimeError("收录数据缺少有效的 ymd 更新时间，已停止入库")
                    item["recorded_date"] = str(item["recorded_at"])[:10]
                earliest_date = min(item["recorded_date"] for item in normalized.values())
                latest_date = max(item["recorded_date"] for item in normalized.values())
                await cur.execute(
                    """SELECT LOWER(CASE WHEN LEFT(TRIM(site_domain), 4)='www.'
                           THEN SUBSTRING(TRIM(site_domain), 5) ELSE TRIM(site_domain) END),
                              DATE_FORMAT(recorded_at, '%%Y-%%m-%%d')
                       FROM site_indexing_history
                       WHERE recorded_at >= %s
                         AND recorded_at < DATE_ADD(%s, INTERVAL 1 DAY)""",
                    (earliest_date, latest_date),
                )
                existing = {(row[0], row[1]) for row in await cur.fetchall()}
                updates = [
                    (item["index_count"], item["product_count"], item.get("server_name"),
                     item.get("server_ip"), item.get("last_submitted_at"), item["recorded_at"],
                     domain, item["recorded_date"], item["recorded_date"])
                    for domain, item in normalized.items()
                    if (domain, item["recorded_date"]) in existing
                ]
                inserts = [
                    (domain, item["index_count"], item["product_count"], item.get("server_name"),
                     item.get("server_ip"), item.get("last_submitted_at"), item["recorded_at"])
                    for domain, item in normalized.items()
                    if (domain, item["recorded_date"]) not in existing
                ]
                if updates:
                    await cur.executemany(
                        """UPDATE site_indexing_history
                           SET index_count=%s, product_count=%s, server_name=%s, server_ip=%s,
                               last_submitted_at=%s, recorded_at=%s
                           WHERE LOWER(CASE WHEN LEFT(TRIM(site_domain), 4)='www.'
                               THEN SUBSTRING(TRIM(site_domain), 5) ELSE TRIM(site_domain) END)=%s
                             AND recorded_at >= %s
                             AND recorded_at < DATE_ADD(%s, INTERVAL 1 DAY)""",
                        updates,
                    )
                if inserts:
                    await cur.executemany(
                        """INSERT INTO site_indexing_history
                           (site_domain, index_count, product_count, server_name, server_ip, last_submitted_at, recorded_at)
                           VALUES (%s, %s, %s, %s, %s, %s, %s)""",
                        inserts,
                    )

                await cur.executemany(
                    """UPDATE site_info
                       SET builder_username=COALESCE(NULLIF(builder_username, ''), NULLIF(%s, '')),
                           server_name=COALESCE(NULLIF(server_name, ''), NULLIF(%s, '')),
                           server_ip=COALESCE(NULLIF(server_ip, ''), NULLIF(%s, '')),
                           admin_name=COALESCE(NULLIF(admin_name, ''), NULLIF(%s, '')),
                           user_group=COALESCE(NULLIF(user_group, ''), NULLIF(%s, '')),
                           theme_name=COALESCE(NULLIF(theme_name, ''), NULLIF(%s, '')),
                           last_submitted_at=COALESCE(%s, last_submitted_at)
                       WHERE LOWER(CASE WHEN LEFT(TRIM(site_domain), 4)='www.'
                           THEN SUBSTRING(TRIM(site_domain), 5) ELSE TRIM(site_domain) END)=%s""",
                    [
                        (item.get("builder_username"), item.get("server_name"),
                         item.get("server_ip"), item.get("admin_name"), item.get("user_group"),
                         item.get("theme_name"), item.get("last_submitted_at"), domain)
                        for domain, item in normalized.items()
                    ],
                )
                deleted_history = await self._delete_orphan_history(cur)
        return len(normalized), remote_count - len(normalized), deleted_history

    @staticmethod
    async def _delete_orphan_history(cur) -> int:
        """Remove index history for domains no longer in the built-site master."""
        await cur.execute(
            """DELETE h FROM site_indexing_history h
               LEFT JOIN site_info s
                 ON LOWER(CASE WHEN LEFT(TRIM(h.site_domain), 4)='www.'
                     THEN SUBSTRING(TRIM(h.site_domain), 5) ELSE TRIM(h.site_domain) END)
                    COLLATE utf8mb4_unicode_ci
                  = LOWER(CASE WHEN LEFT(TRIM(s.site_domain), 4)='www.'
                     THEN SUBSTRING(TRIM(s.site_domain), 5) ELSE TRIM(s.site_domain) END)
                    COLLATE utf8mb4_unicode_ci
               WHERE s.id IS NULL"""
        )
        return max(0, cur.rowcount)

    @staticmethod
    async def _prepare_active_domain_table(cur, domains) -> None:
        """Create a connection-local set used for safe authoritative deletion."""
        await cur.execute("DROP TEMPORARY TABLE IF EXISTS tmp_active_site_domains")
        await cur.execute(
            """CREATE TEMPORARY TABLE tmp_active_site_domains (
                   site_domain VARCHAR(255) PRIMARY KEY
               ) ENGINE=MEMORY
                 DEFAULT CHARACTER SET utf8mb4
                 COLLATE utf8mb4_unicode_ci"""
        )
        await cur.executemany(
            "INSERT IGNORE INTO tmp_active_site_domains (site_domain) VALUES (%s)",
            [(domain,) for domain in domains],
        )

    @staticmethod
    async def _delete_inactive_sites(cur) -> tuple[int, int]:
        """Delete current-site data absent from the latest built-site snapshot."""
        normalized_history = (
            "LOWER(CASE WHEN LEFT(TRIM(h.site_domain), 4)='www.' "
            "THEN SUBSTRING(TRIM(h.site_domain), 5) ELSE TRIM(h.site_domain) END) "
            "COLLATE utf8mb4_unicode_ci"
        )
        normalized_site = (
            "LOWER(CASE WHEN LEFT(TRIM(s.site_domain), 4)='www.' "
            "THEN SUBSTRING(TRIM(s.site_domain), 5) ELSE TRIM(s.site_domain) END) "
            "COLLATE utf8mb4_unicode_ci"
        )
        await cur.execute(
            f"""INSERT INTO retired_site_info
                   (site_domain, admin_name, user_group, theme_name, product_category,
                    cat_names, site_tag, domain_applied_at, created_at)
                SELECT {normalized_site}, s.admin_name, s.user_group, s.theme_name,
                       s.product_category, s.cat_names, s.site_tag,
                       s.domain_applied_at, s.created_at
                FROM site_info s
                LEFT JOIN tmp_active_site_domains active
                  ON active.site_domain={normalized_site}
                WHERE active.site_domain IS NULL
                ON DUPLICATE KEY UPDATE
                    admin_name=VALUES(admin_name), user_group=VALUES(user_group),
                    theme_name=VALUES(theme_name), product_category=VALUES(product_category),
                    cat_names=VALUES(cat_names), site_tag=VALUES(site_tag),
                    domain_applied_at=COALESCE(VALUES(domain_applied_at), retired_site_info.domain_applied_at),
                    created_at=COALESCE(VALUES(created_at), retired_site_info.created_at)"""
        )
        await cur.execute(
            f"""DELETE h FROM site_indexing_history h
                LEFT JOIN tmp_active_site_domains active
                  ON active.site_domain={normalized_history}
                WHERE active.site_domain IS NULL"""
        )
        deleted_history = max(0, cur.rowcount)
        await cur.execute(
            f"""DELETE s FROM site_info s
                LEFT JOIN tmp_active_site_domains active
                  ON active.site_domain={normalized_site}
                WHERE active.site_domain IS NULL"""
        )
        deleted_sites = max(0, cur.rowcount)
        return deleted_history, deleted_sites

    async def _upsert_site_info(self, records: list[dict], user_merge_map: dict,
                                retired_records: list[dict] | None = None) -> tuple[int, int]:
        """将最新已建站集合写入 site_info，并删除远端已废弃站点。

        使用 INSERT ... ON DUPLICATE KEY UPDATE 确保幂等性：
        若 (username, site_domain) 组合已存在则更新 admin_name、theme_name 和
        product_category 字段，否则插入新行。

        参数:
            records (list[dict]): 站点记录列表，每条记录包含:
                username, site_domain, admin_name, theme_name, product_category
        """
        merge_lookup = build_account_merge_lookup(user_merge_map)
        normalized = {}
        for record in records:
            domain = normalize_domain(record.get("site_domain"))
            if not domain:
                continue
            normalized_record = dict(record)
            canonical_admin = canonical_account(record.get("admin_name"), merge_lookup)
            normalized_record["admin_name"] = canonical_admin
            normalized_record["user_group"] = account_group(canonical_admin) or record.get("user_group")
            normalized[domain] = normalized_record
        if not normalized:
            raise RuntimeError("远端未返回任何已建站数据，已停止镜像清理")

        # site/site/list hides theme/category for sites the sync account does not
        # own; those rows keep their stored values instead of being blanked.
        missing_theme = [
            domain for domain, r in normalized.items()
            if not str(r.get("theme_name") or "").strip()
            and not str(r.get("product_category") or "").strip()
        ]
        if missing_theme:
            logger.info(
                f"🛡️ {len(missing_theme)} 个站点本次未返回主题/分类，保留库中原有值"
                f"（示例：{', '.join(missing_theme[:3])}）"
            )

        async with self.repo.pool.acquire() as conn:
            async with conn.cursor() as cur:
                await self._prepare_active_domain_table(cur, normalized.keys())
                for domain, r in normalized.items():
                    pc = _clean_category(r.get("product_category"))
                    cats = _clean_cat_names(r.get("cat_names"))
                    await cur.execute(
                        """INSERT INTO site_info (username, builder_username, site_domain, server_name, server_ip, admin_name, user_group,
                           theme_name, product_category, cat_names, site_tag, last_submitted_at, domain_applied_at, created_at)
                           VALUES (%s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s)
                           ON DUPLICATE KEY UPDATE
                             builder_username=COALESCE(NULLIF(VALUES(builder_username), ''), builder_username),
                             -- site/site/list is permission scoped: the sync account only
                             -- sees theme/category for its own sites.  An empty value
                             -- means "not visible", never "cleared", so keep whatever
                             -- the personal sync already stored for that site.
                             server_name=COALESCE(NULLIF(VALUES(server_name), ''), server_name),
                             server_ip=COALESCE(NULLIF(VALUES(server_ip), ''), server_ip),
                             admin_name=VALUES(admin_name),
                             user_group=COALESCE(NULLIF(VALUES(user_group), ''), site_info.user_group),
                             theme_name=COALESCE(NULLIF(VALUES(theme_name), ''), theme_name),
                             product_category=COALESCE(NULLIF(VALUES(product_category), ''), product_category),
                             cat_names=COALESCE(NULLIF(VALUES(cat_names), CAST('[]' AS JSON)), cat_names),
                             -- Never downgrade a manually corrected batch/copy
                             -- site back to standalone (0) on a global resync.
                             site_tag=CASE WHEN VALUES(site_tag) > 0 THEN VALUES(site_tag) ELSE site_tag END,
                             last_submitted_at=COALESCE(VALUES(last_submitted_at), last_submitted_at),
                             domain_applied_at=COALESCE(VALUES(domain_applied_at), domain_applied_at),
                             created_at=COALESCE(VALUES(created_at), created_at)""",
                        (r["username"], r.get("builder_username"), domain, r.get("server_name"),
                         r.get("server_ip"), r.get("admin_name"),
                         r.get("user_group"), r.get("theme_name"), pc,
                         cats, r.get("site_tag", 0),
                         r.get("last_submitted_at"), r.get("domain_applied_at"), r.get("created_at")),
                    )
                await cur.executemany(
                    "DELETE FROM retired_site_info WHERE site_domain=%s",
                    [(domain,) for domain in normalized],
                )
                order_domains = set()
                if retired_records:
                    await cur.execute(
                        """SELECT DISTINCT LOWER(CASE
                               WHEN LEFT(TRIM(product_host), 4)='www.'
                               THEN SUBSTRING(TRIM(product_host), 5)
                               ELSE TRIM(product_host) END)
                           FROM orders WHERE TRIM(COALESCE(product_host, ''))<>''"""
                    )
                    order_domains = {row[0] for row in await cur.fetchall()}
                for record in retired_records or []:
                    domain = normalize_domain(record.get("site_domain"))
                    if not domain or domain in normalized or domain not in order_domains:
                        continue
                    owner = canonical_account(record.get("admin_name"), merge_lookup)
                    if not owner:
                        continue
                    categories = _json_array(record.get("cat_names"))
                    # MySQL can invalidate VALUES(cat_names)'s binary JSON after
                    # a self-assignment, so do not read it twice in update clauses.
                    # Empty upstream categories must preserve both existing fields.
                    category_updates = (
                        "cat_names=VALUES(cat_names), site_tag=VALUES(site_tag),"
                        if json.loads(categories) else ""
                    )
                    await cur.execute(
                        f"""INSERT INTO retired_site_info
                           (site_domain, admin_name, user_group, theme_name,
                            product_category, cat_names, site_tag, domain_applied_at, created_at)
                           VALUES (%s, %s, %s, %s, %s, %s, %s, %s, %s)
                           ON DUPLICATE KEY UPDATE
                               admin_name=COALESCE(NULLIF(VALUES(admin_name), ''), admin_name),
                               user_group=COALESCE(NULLIF(VALUES(user_group), ''), user_group),
                               theme_name=COALESCE(NULLIF(VALUES(theme_name), ''), theme_name),
                               product_category=COALESCE(NULLIF(VALUES(product_category), ''), product_category),
                               {category_updates}
                               domain_applied_at=COALESCE(VALUES(domain_applied_at), domain_applied_at),
                               created_at=COALESCE(VALUES(created_at), created_at)""",
                        (domain, owner, account_group(owner) or record.get("user_group"),
                         record.get("theme_name"), record.get("product_category"),
                         categories, record.get("site_tag", 0),
                         record.get("domain_applied_at"), record.get("created_at")),
                    )
                if retired_records:
                    await cur.execute(
                        """UPDATE orders o JOIN retired_site_info r
                           ON LOWER(CASE WHEN LEFT(TRIM(o.product_host), 4)='www.'
                               THEN SUBSTRING(TRIM(o.product_host), 5)
                               ELSE TRIM(o.product_host) END)=r.site_domain
                           SET o.admin_name=r.admin_name,
                               o.theme_name=COALESCE(NULLIF(o.theme_name, ''), r.theme_name),
                               o.product_category=COALESCE(NULLIF(o.product_category, ''), r.product_category),
                               o.site_tag=CASE WHEN o.site_tag=0 THEN r.site_tag ELSE o.site_tag END
                           WHERE TRIM(COALESCE(o.admin_name, ''))=''"""
                    )
                if merge_lookup:
                    placeholders = ",".join(["%s"] * len(merge_lookup))
                    await cur.execute(
                        f"""SELECT admin_name, user_group, DATE(create_time)
                            FROM orders
                            WHERE admin_name IN ({placeholders}) AND create_time IS NOT NULL
                            GROUP BY admin_name, user_group, DATE(create_time)""",
                        tuple(merge_lookup),
                    )
                    affected_order_days = set()
                    for alias, old_group, order_day in await cur.fetchall():
                        new_group = account_group(merge_lookup[alias]) or old_group
                        if old_group:
                            affected_order_days.add((old_group, order_day))
                        if new_group:
                            affected_order_days.add((new_group, order_day))
                    await cur.executemany(
                        "UPDATE orders SET admin_name=%s, user_group=COALESCE(%s, user_group) WHERE admin_name=%s",
                        [
                            (primary, account_group(primary), alias)
                            for alias, primary in merge_lookup.items()
                        ],
                    )
                else:
                    affected_order_days = set()
                await cur.execute(
                    """SELECT o.user_group, s.user_group, DATE(o.create_time)
                       FROM orders o
                       JOIN site_info s ON LOWER(CASE WHEN LEFT(TRIM(o.product_host), 4)='www.'
                           THEN SUBSTRING(TRIM(o.product_host), 5) ELSE TRIM(o.product_host) END)
                           COLLATE utf8mb4_unicode_ci
                           = LOWER(CASE WHEN LEFT(TRIM(s.site_domain), 4)='www.'
                           THEN SUBSTRING(TRIM(s.site_domain), 5) ELSE TRIM(s.site_domain) END)
                           COLLATE utf8mb4_unicode_ci
                       JOIN tmp_active_site_domains active ON active.site_domain=LOWER(CASE
                           WHEN LEFT(TRIM(s.site_domain), 4)='www.' THEN SUBSTRING(TRIM(s.site_domain), 5)
                           ELSE TRIM(s.site_domain) END) COLLATE utf8mb4_unicode_ci
                       WHERE o.user_group COLLATE utf8mb4_unicode_ci
                           <> s.user_group COLLATE utf8mb4_unicode_ci
                         AND o.create_time IS NOT NULL
                       GROUP BY o.user_group, s.user_group, DATE(o.create_time)"""
                )
                for old_group, new_group, order_day in await cur.fetchall():
                    if old_group:
                        affected_order_days.add((old_group, order_day))
                    if new_group:
                        affected_order_days.add((new_group, order_day))
                await cur.executemany(
                    """UPDATE orders o
                       JOIN site_info s ON LOWER(CASE WHEN LEFT(TRIM(o.product_host), 4)='www.'
                           THEN SUBSTRING(TRIM(o.product_host), 5) ELSE TRIM(o.product_host) END)
                           COLLATE utf8mb4_unicode_ci
                           = LOWER(CASE WHEN LEFT(TRIM(s.site_domain), 4)='www.'
                           THEN SUBSTRING(TRIM(s.site_domain), 5) ELSE TRIM(s.site_domain) END)
                           COLLATE utf8mb4_unicode_ci
                       SET o.admin_name=s.admin_name,
                           o.user_group=s.user_group,
                           o.theme_name=s.theme_name,
                           o.product_category=s.product_category,
                           o.site_tag=s.site_tag
                       WHERE LOWER(CASE WHEN LEFT(TRIM(s.site_domain), 4)='www.'
                           THEN SUBSTRING(TRIM(s.site_domain), 5) ELSE TRIM(s.site_domain) END)
                           COLLATE utf8mb4_unicode_ci=%s""",
                    [(domain,) for domain in normalized],
                )
                for group, order_day in sorted(affected_order_days):
                    await refresh_dedupe_keys(cur, group, order_day)
                if merge_lookup:
                    await cur.execute(
                        """SELECT id, data_owner, shared_data_owners FROM sys_user
                           WHERE TRIM(COALESCE(data_owner, '')) <> ''
                              OR TRIM(COALESCE(shared_data_owners, '')) <> ''"""
                    )
                    owner_updates = []
                    for user_id, data_owner, shared_data_owners in await cur.fetchall():
                        canonical_owner = canonical_account(data_owner, merge_lookup)
                        canonical_shared = canonical_data_owners(shared_data_owners, merge_lookup)
                        if (canonical_owner != str(data_owner or "").strip()
                                or canonical_shared != str(shared_data_owners or "").strip()):
                            owner_updates.append((canonical_owner, canonical_shared, user_id))
                    if owner_updates:
                        await cur.executemany(
                            "UPDATE sys_user SET data_owner=%s, shared_data_owners=%s WHERE id=%s",
                            owner_updates,
                        )

                # Fill every order from its site, not only the domains touched by this
                # run: an incremental sync returns a subset, so orders whose site was
                # synced in an earlier run would otherwise keep a stale theme/category.
                await cur.execute(
                    """UPDATE orders o
                       JOIN site_info s ON LOWER(CASE WHEN LEFT(TRIM(o.product_host), 4)='www.'
                           THEN SUBSTRING(TRIM(o.product_host), 5) ELSE TRIM(o.product_host) END)
                           COLLATE utf8mb4_unicode_ci
                           = LOWER(CASE WHEN LEFT(TRIM(s.site_domain), 4)='www.'
                           THEN SUBSTRING(TRIM(s.site_domain), 5) ELSE TRIM(s.site_domain) END)
                           COLLATE utf8mb4_unicode_ci
                       SET o.admin_name=s.admin_name,
                           o.theme_name=s.theme_name,
                           o.product_category=s.product_category,
                           o.site_tag=s.site_tag"""
                )
                deleted_history, deleted_sites = await self._delete_inactive_sites(cur)
        return deleted_sites, deleted_history

    def _publish_result(self, task_id, status, rows_affected, new_cursor, duration_ms, error=None):
        """将任务执行结果发布到 RabbitMQ task.result 队列。

        使用同步的 BlockingConnection 发布结果消息（简化的 fire-and-forget 模式），
        供 Spring Boot 端监听 task.result 队列以更新 UI 状态。

        参数:
            task_id (str): 任务唯一 ID
            status (str): 执行状态，"success" 或 "failed"
            rows_affected (int): 影响的数据库行数
            new_cursor (dict | None): 新的游标信息（成功时）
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


def _json_array(value) -> str:
    if isinstance(value, str):
        text = value.strip()
        if not text:
            value = []
        else:
            try:
                value = json.loads(text)
            except json.JSONDecodeError:
                value = [part.strip() for part in text.split(",") if part.strip()]
    if value is None:
        value = []
    if not isinstance(value, list):
        value = [value]
    return json.dumps(value, ensure_ascii=False)


def _is_unknown_text(text: str) -> bool:
    """判断是否为『未知』类无效分类（兼容顿号/逗号/空格等乱码形态）。"""
    if not text:
        return True
    compact = (str(text).replace("、", "").replace("，", "")
               .replace(",", "").replace(" ", "").strip())
    return compact in {"", "未知"}


def _dedun(text: str) -> str:
    """去掉分类名中的顿号/逗号乱码（如『艺、术、与、娱、乐』→『艺术与娱乐』）。"""
    return str(text).replace("、", "").replace("，", "").replace(",", "").strip()


def _clean_category(value):
    """远端分类归一化：去顿号/逗号乱码；『未知』归 None 使 upsert 保留本地已有分类。"""
    if value is None:
        return None
    text = _dedun(value)
    if _is_unknown_text(text):
        return None
    return text


def _clean_cat_names(value):
    """远端 cat_names 归一化：去顿号乱码；空数组或『未知』分类归空，避免覆盖本地已分类结果。"""
    cats = _json_array(value)
    try:
        items = json.loads(cats)
    except Exception:
        return cats
    if not isinstance(items, list):
        items = [items]
    cleaned = []
    for item in items:
        if _is_unknown_text(item):
            continue
        cleaned.append(_dedun(item))
    return json.dumps(cleaned, ensure_ascii=False)
