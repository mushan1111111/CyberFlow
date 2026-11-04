-- Shared by tasks using the same Admin API account; never creates payment orders.
CREATE TABLE IF NOT EXISTS order_channel_cache (
    source_key CHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    remote_id BIGINT NOT NULL,
    submitted_at DATETIME NOT NULL,
    domain VARCHAR(255) COLLATE utf8mb4_bin NOT NULL DEFAULT '',
    merchant_order_num VARCHAR(128) COLLATE utf8mb4_bin NOT NULL DEFAULT '',
    payment_channel VARCHAR(100) COLLATE utf8mb4_bin NOT NULL DEFAULT '',
    platform_order_num VARCHAR(128) COLLATE utf8mb4_bin NOT NULL DEFAULT '',
    PRIMARY KEY (source_key,remote_id),
    KEY idx_channel_cache_match (source_key,domain,merchant_order_num)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
