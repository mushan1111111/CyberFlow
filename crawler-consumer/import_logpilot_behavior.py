"""Read a local LogPilot inbox and publish its aggregate to the CyberFlow dashboard."""

import argparse
import json
from datetime import date
from time import monotonic
from uuid import uuid4

import pymysql
from dotenv import dotenv_values

from crawlers.logpilot_behavior import LogPilotReportError, analyze_logpilot_inbox
from crawlers.ua_rules import RULE_GROUP, RULE_KEY, UaRuleConfigError, parse_entries


def connect(settings):
    return pymysql.connect(
        host="127.0.0.1", port=int(settings.get("MYSQL_PORT") or 3306),
        user=settings.get("MYSQL_USER") or "root", password=settings.get("MYSQL_ROOT_PASSWORD") or "123456",
        database="cyberflow", charset="utf8mb4", connect_timeout=5,
    )


def load_manual_rules(settings):
    """Manual rules live in the same configuration the consumer reads."""
    connection = connect(settings)
    try:
        with connection.cursor() as cursor:
            cursor.execute(
                "SELECT config_value FROM crawler_runtime_config WHERE config_group=%s AND config_key=%s",
                (RULE_GROUP, RULE_KEY),
            )
            row = cursor.fetchone()
    finally:
        connection.close()
    return parse_entries(row[0] if row else None)


def publish_report(report, start, end, settings, elapsed_ms):
    task_id = str(uuid4())
    connection = connect(settings)
    with connection, connection.cursor() as cursor:
        cursor.execute(
            """INSERT INTO task_history (task_id, type, trigger_type, triggered_by, status, progress,
                                          progress_message, rows_affected, duration_ms, started_at, finished_at)
               VALUES (%s,'site_behavior','manual','LogPilot inbox','SUCCESS',100,'分析完成',%s,%s,NOW(),NOW())""",
            (task_id, len(report["sites"]), elapsed_ms),
        )
        cursor.execute(
            """INSERT INTO site_behavior_report (task_id, start_date, end_date, report_json)
               VALUES (%s,%s,%s,%s)""",
            (task_id, start, end, json.dumps(report, ensure_ascii=False)),
        )
        connection.commit()
    return task_id


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--inbox", required=True, help="LogPilot 中心端下载目录")
    parser.add_argument("--start", required=True, type=date.fromisoformat, help="起始日报日期 YYYY-MM-DD")
    parser.add_argument("--end", type=date.fromisoformat, help="结束日报日期，默认与起始日期相同")
    parser.add_argument("--env-file", required=True, help="本机 CyberFlow Compose 环境文件")
    args = parser.parse_args()
    start, end = args.start, args.end or args.start
    if end < start:
        parser.error("结束日报日期应不早于起始日期")
    settings = dotenv_values(args.env_file)
    started = monotonic()
    try:
        manual_rules = load_manual_rules(settings)
        report = analyze_logpilot_inbox(args.inbox, start.isoformat(), end.isoformat(), manual_rules)
        task_id = publish_report(report, start, end, settings, int((monotonic() - started) * 1000))
    except (LogPilotReportError, UaRuleConfigError) as error:
        parser.exit(1, f"{error}\n")
    except pymysql.MySQLError as error:
        parser.exit(1, f"读取或写入本机 CyberFlow 数据库失败（MySQL {error.args[0]}）\n")
    print(json.dumps({
        "taskId": task_id, "files": report["files"], "sites": len(report["sites"]),
        "requests": report["sourceRows"],
        "cartRequests": sum(row["cartRequests"] for row in report["sites"]),
        "checkoutRequests": sum(row["checkoutRequests"] for row in report["sites"]),
        "orderCompletions": sum(row["orderCompletedRequests"] for row in report["sites"]),
        "manualRules": report["ruleManualEntries"],
    }, ensure_ascii=False))


if __name__ == "__main__":
    main()
