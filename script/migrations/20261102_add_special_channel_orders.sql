CREATE TABLE IF NOT EXISTS special_channel_orders (
    order_key VARCHAR(128) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL PRIMARY KEY COMMENT '平台订单号，保留完整文本',
    admin_name VARCHAR(100) NOT NULL COMMENT 'Excel 建站人',
    user_group VARCHAR(32) NOT NULL,
    submitted_at DATETIME NOT NULL COMMENT 'Excel 提交时间，按业务本地时间统计',
    domain VARCHAR(255) NOT NULL DEFAULT '',
    import_token CHAR(36) NOT NULL COMMENT '用于准确反馈本次实际新增笔数',
    imported_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    KEY idx_special_owner_date (admin_name, submitted_at),
    KEY idx_special_group_date (user_group, submitted_at),
    KEY idx_special_import_token (import_token)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
