"""Persistent, account-scoped channel cache shared by all site-group tasks."""
import hashlib


def source_key(base_url, username, *scope):
    return hashlib.sha256("\x1f".join((base_url.rstrip("/"), username, *scope)).encode()).hexdigest()[:32]


async def refresh_channel_cache(pool, crawler, source, minimum_interval=30):
    """Commit cached rows and the timestamp cursor together; never cache partial fetches."""
    cursor_key = f"order_channel_api_{source}"
    async with pool.acquire() as conn:
        async with conn.cursor() as cur:
            await cur.execute("SELECT DATABASE()")
            database = (await cur.fetchone())[0]
            lock = "order-channels:" + hashlib.sha256((database + source).encode()).hexdigest()[:40]
            await cur.execute("SELECT GET_LOCK(%s,0)", (lock,))
            if (await cur.fetchone())[0] != 1:
                return "其他任务正在更新通道缓存，本次使用已有缓存"
            try:
                await cur.execute("SELECT cursor_value, TIMESTAMPDIFF(SECOND,last_sync_at,NOW()) "
                                  "FROM crawl_cursor WHERE cursor_key=%s", (cursor_key,))
                cursor = await cur.fetchone()
                if cursor and cursor[1] is not None and 0 <= cursor[1] < minimum_interval:
                    return "通道缓存刚刚更新，本次不重复请求接口"
                since = cursor[0] if cursor else None
                batch = await crawler.run(since=since)
                repaired_history = False
                if since and batch.total is not None:
                    await cur.execute("SELECT COUNT(*) FROM order_channel_cache WHERE source_key=%s", (source,))
                    cached_count = (await cur.fetchone())[0]
                    ids = list({row["remote_id"] for row in batch.rows})
                    known_count = 0
                    for start in range(0, len(ids), 500):
                        chunk = ids[start:start+500]
                        placeholders = ",".join(["%s"] * len(chunk))
                        await cur.execute(f"SELECT COUNT(*) FROM order_channel_cache WHERE source_key=%s "
                                          f"AND remote_id IN ({placeholders})", (source,*chunk))
                        known_count += (await cur.fetchone())[0]
                    # submit_date sorting cannot reveal an import of older
                    # orders. A remote-count gap triggers one historical repair.
                    if cached_count + len(ids) - known_count < batch.total:
                        batch = await crawler.run(since=None)
                        batch.watermark = max(since, batch.watermark)
                        repaired_history = True
                await conn.begin()
                try:
                    if batch.rows:
                        await cur.executemany(
                            "INSERT INTO order_channel_cache "
                            "(source_key,remote_id,submitted_at,domain,merchant_order_num,payment_channel,platform_order_num) "
                            "VALUES (%s,%s,%s,%s,%s,%s,%s) ON DUPLICATE KEY UPDATE "
                            "submitted_at=VALUES(submitted_at),domain=VALUES(domain),merchant_order_num=VALUES(merchant_order_num),"
                            "payment_channel=COALESCE(NULLIF(VALUES(payment_channel),''),payment_channel),"
                            "platform_order_num=COALESCE(NULLIF(VALUES(platform_order_num),''),platform_order_num)",
                            [(source,row["remote_id"],row["submitted_at"],row["domain"],row["merchant_order_num"],
                              row["payment_channel"],row["platform_order_num"]) for row in batch.rows])
                    await cur.execute("INSERT INTO crawl_cursor(cursor_key,cursor_value,last_sync_at) VALUES (%s,%s,NOW()) "
                                      "ON DUPLICATE KEY UPDATE cursor_value=VALUES(cursor_value),last_sync_at=NOW()",
                                      (cursor_key,batch.watermark))
                    await conn.commit()
                except BaseException:
                    await conn.rollback()
                    raise
                mode = "历史缺口补齐" if repaired_history else ("增量" if since else "首次基线")
                return f"通道{mode}拉取完成：{batch.pages} 页、{len(batch.rows)} 条，游标={batch.watermark}"
            finally:
                await cur.execute("SELECT RELEASE_LOCK(%s)", (lock,))
