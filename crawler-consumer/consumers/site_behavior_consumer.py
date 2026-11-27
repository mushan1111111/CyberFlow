"""Process a date-bounded behavior report on the dedicated analytics queue."""

import asyncio
import json
from time import monotonic

from config import LOGPILOT_INBOX, QUEUE_SITE_BEHAVIOR
from consumers.base_consumer import BaseConsumer
from crawlers.logpilot_behavior import LogPilotReportError, analyze_logpilot_inbox
from crawlers.ua_rules import RULE_GROUP, RULE_KEY, UaRuleConfigError, parse_entries
from db.repository import CursorRepository


class SiteBehaviorConsumer(BaseConsumer):
    def __init__(self, rabbitmq_url):
        super().__init__(QUEUE_SITE_BEHAVIOR, rabbitmq_url)

    async def process(self, message):
        task_id = message["task_id"]
        repo = CursorRepository()
        started = monotonic()
        await repo.connect()
        try:
            async with repo.pool.acquire() as conn, conn.cursor() as cursor:
                await cursor.execute(
                    """SELECT r.start_date, r.end_date FROM site_behavior_report r
                       JOIN task_history t ON t.task_id=r.task_id
                       WHERE r.task_id=%s AND t.type='site_behavior' AND t.status IN ('PENDING','RUNNING')""",
                    (task_id,),
                )
                dates = await cursor.fetchone()
                if dates is None:
                    return
                await cursor.execute(
                    """UPDATE task_history SET status='RUNNING', started_at=COALESCE(started_at, NOW()),
                       progress=10, progress_message='正在读取 LogPilot 压缩日报'
                       WHERE task_id=%s AND status IN ('PENDING','RUNNING')""",
                    (task_id,),
                )
                await cursor.execute(
                    "SELECT config_value FROM crawler_runtime_config WHERE config_group=%s AND config_key=%s",
                    (RULE_GROUP, RULE_KEY),
                )
                rule_row = await cursor.fetchone()

            manual_rules = parse_entries(rule_row[0] if rule_row else None)
            report = await asyncio.to_thread(analyze_logpilot_inbox, LOGPILOT_INBOX,
                                             dates[0].isoformat(), dates[1].isoformat(), manual_rules)
            await self._complete(repo, task_id, report, int((monotonic() - started) * 1000))
        except Exception as error:
            if isinstance(error, LogPilotReportError):
                message = str(error)
            elif isinstance(error, UaRuleConfigError):
                message = f"UA 规则配置无法读取：{error}"
            else:
                message = "行为分析失败，请检查 LogPilot 日报目录、UA 规则库及服务日志"
            async with repo.pool.acquire() as conn, conn.cursor() as cursor:
                await cursor.execute(
                    """UPDATE task_history SET status='FAILED', progress=0, progress_message='分析失败',
                       error_msg=%s, finished_at=NOW() WHERE task_id=%s AND type='site_behavior'
                         AND status IN ('PENDING','RUNNING')""",
                    (message, task_id),
                )
            raise RuntimeError(message) from error
        finally:
            await repo.close()

    @staticmethod
    async def _complete(repo, task_id, report, elapsed):
        content = json.dumps(report, ensure_ascii=False)
        async with repo.pool.acquire() as conn, conn.cursor() as cursor:
            await conn.begin()
            try:
                await cursor.execute(
                    """UPDATE task_history SET status='SUCCESS', progress=100, progress_message='分析完成',
                       rows_affected=%s, duration_ms=%s, finished_at=NOW(), error_msg=NULL
                       WHERE task_id=%s AND type='site_behavior' AND status IN ('PENDING','RUNNING')""",
                    (len(report["sites"]), elapsed, task_id),
                )
                if cursor.rowcount:
                    await cursor.execute("UPDATE site_behavior_report SET report_json=%s WHERE task_id=%s", (content, task_id))
                    if cursor.rowcount != 1:
                        raise RuntimeError("行为报告记录不存在")
                await conn.commit()
            except BaseException:
                await conn.rollback()
                raise
