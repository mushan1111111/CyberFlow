SET NAMES utf8mb4;

SET FOREIGN_KEY_CHECKS=0;

CREATE DATABASE IF NOT EXISTS cyberflow CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;

USE cyberflow;

-- Only a genuinely new installation may mark historical migrations as included.
SET @cyberflow_fresh_baseline = NOT EXISTS (
    SELECT 1 FROM information_schema.tables
    WHERE table_schema = DATABASE() AND table_name = 'sys_user'
);

CREATE TABLE IF NOT EXISTS `sys_user` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `username` varchar(50) NOT NULL COMMENT '登录用户名',
  `password` varchar(255) NOT NULL COMMENT 'BCrypt 加密密码',
  `nickname` varchar(50) DEFAULT NULL COMMENT '显示昵称',
  `data_owner` varchar(1000) DEFAULT NULL COMMENT '外部站点/订单管理员名称列表，用逗号分隔',
  `shared_data_owners` varchar(1000) DEFAULT NULL COMMENT '允许查看的其他成员管理员名称，用逗号分隔',
  `shared_data_fields` text COMMENT '其他成员数据字段权限编码',
  `email` varchar(100) DEFAULT NULL COMMENT '邮箱',
  `status` tinyint NOT NULL DEFAULT '1' COMMENT '0=禁用 1=启用',
  `site_health_notice_date` date DEFAULT NULL COMMENT '最近一次个人站点异常登录提醒日期（北京时间）',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `username` (`username`),
  KEY `idx_username` (`username`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='系统用户';

CREATE TABLE IF NOT EXISTS `sys_role` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `role_name` varchar(50) NOT NULL COMMENT '角色名称',
  `role_code` varchar(50) NOT NULL COMMENT '角色编码 (ROLE_ADMIN, ROLE_OPERATOR)',
  `description` varchar(200) DEFAULT NULL COMMENT '角色描述',
  `status` tinyint NOT NULL DEFAULT '1' COMMENT '0=禁用 1=启用',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `role_name` (`role_name`),
  UNIQUE KEY `role_code` (`role_code`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='系统角色';

CREATE TABLE IF NOT EXISTS `sys_menu` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `parent_id` bigint NOT NULL DEFAULT '0' COMMENT '父菜单ID，0=顶级',
  `menu_name` varchar(50) NOT NULL COMMENT '菜单名称',
  `menu_type` tinyint NOT NULL COMMENT '0=目录 1=菜单 2=按钮/权限',
  `perms` varchar(100) DEFAULT NULL COMMENT '权限标识，如 crawler:site:start',
  `path` varchar(200) DEFAULT NULL COMMENT '前端路由路径',
  `component` varchar(200) DEFAULT NULL COMMENT '前端组件路径',
  `icon` varchar(50) DEFAULT NULL COMMENT 'Element Plus 图标名',
  `sort_order` int NOT NULL DEFAULT '0',
  `status` tinyint NOT NULL DEFAULT '1',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_parent_id` (`parent_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='菜单权限';

CREATE TABLE IF NOT EXISTS `sys_user_role` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL,
  `role_id` bigint NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_user_role` (`user_id`,`role_id`),
  KEY `idx_user_id` (`user_id`),
  KEY `idx_role_id` (`role_id`),
  CONSTRAINT `fk_sys_user_role_role` FOREIGN KEY (`role_id`) REFERENCES `sys_role` (`id`) ON DELETE CASCADE,
  CONSTRAINT `fk_sys_user_role_user` FOREIGN KEY (`user_id`) REFERENCES `sys_user` (`id`) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='用户角色关联';

CREATE TABLE IF NOT EXISTS `sys_role_menu` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `role_id` bigint NOT NULL,
  `menu_id` bigint NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_role_menu` (`role_id`,`menu_id`),
  KEY `idx_role_id` (`role_id`),
  KEY `idx_menu_id` (`menu_id`),
  CONSTRAINT `fk_sys_role_menu_menu` FOREIGN KEY (`menu_id`) REFERENCES `sys_menu` (`id`) ON DELETE CASCADE,
  CONSTRAINT `fk_sys_role_menu_role` FOREIGN KEY (`role_id`) REFERENCES `sys_role` (`id`) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='角色菜单关联';

CREATE TABLE IF NOT EXISTS `sys_operation_log` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint DEFAULT NULL COMMENT '操作用户ID',
  `username` varchar(50) DEFAULT NULL COMMENT '操作用户名（冗余）',
  `operation` varchar(50) NOT NULL COMMENT '操作类型: QUERY/CREATE/UPDATE/DELETE/TRIGGER_CRAWLER/EXPORT',
  `module` varchar(50) DEFAULT NULL COMMENT '模块: SYSTEM/CRAWLER/DASHBOARD',
  `target` varchar(200) DEFAULT NULL COMMENT '操作对象',
  `request_method` varchar(10) DEFAULT NULL COMMENT 'HTTP 方法',
  `request_url` varchar(500) DEFAULT NULL COMMENT '请求 URL',
  `request_params` text COMMENT '请求参数(JSON)',
  `ip` varchar(50) DEFAULT NULL COMMENT '客户端 IP',
  `status` tinyint NOT NULL DEFAULT '1' COMMENT '0=失败 1=成功',
  `error_msg` text COMMENT '错误信息',
  `cost_time` bigint DEFAULT NULL COMMENT '执行耗时(ms)',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_user_id` (`user_id`),
  KEY `idx_created_at` (`created_at`),
  KEY `idx_module` (`module`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='操作审计日志';

CREATE TABLE IF NOT EXISTS `task_history` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `task_id` varchar(64) NOT NULL,
  `type` varchar(30) NOT NULL COMMENT 'site_crawl / order_crawl / product_crawl / site_index',
  `trigger_type` varchar(20) NOT NULL COMMENT 'cron / manual',
  `triggered_by` varchar(64) DEFAULT NULL,
  `status` varchar(20) NOT NULL DEFAULT 'PENDING',
  `progress` tinyint NOT NULL DEFAULT '0' COMMENT '0-100',
  `progress_message` varchar(255) DEFAULT NULL,
  `cursor_before` varchar(255) DEFAULT NULL,
  `cursor_after` varchar(255) DEFAULT NULL,
  `rows_affected` int DEFAULT '0',
  `error_msg` text,
  `crawl_log` longtext COMMENT '兼容旧版本；新日志写入 task_crawl_log',
  `duration_ms` bigint DEFAULT NULL,
  `started_at` datetime DEFAULT NULL,
  `finished_at` datetime DEFAULT NULL,
  `created_at` datetime DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `task_id` (`task_id`),
  KEY `idx_type` (`type`),
  KEY `idx_status` (`status`),
  KEY `idx_created_at` (`created_at`),
  KEY `idx_task_type_status_created` (`type`,`status`,`created_at`),
  KEY `idx_task_status_finished` (`status`,`finished_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `site_behavior_report` (
  `task_id` varchar(64) NOT NULL,
  `start_date` date NOT NULL,
  `end_date` date NOT NULL,
  `report_json` json DEFAULT NULL,
  PRIMARY KEY (`task_id`),
  CONSTRAINT `fk_site_behavior_report_task` FOREIGN KEY (`task_id`) REFERENCES `task_history` (`task_id`) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `task_crawl_log` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `task_id` varchar(64) NOT NULL,
  `content` mediumtext NOT NULL,
  `content_length` int unsigned NOT NULL COMMENT 'Unicode 字符数量，用于增量读取偏移量',
  `created_at` datetime(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  KEY `idx_task_crawl_log_task_id_id` (`task_id`,`id`),
  CONSTRAINT `fk_task_crawl_log_task` FOREIGN KEY (`task_id`) REFERENCES `task_history` (`task_id`) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='追加式爬虫日志分块';

CREATE TABLE IF NOT EXISTS `crawl_cursor` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `cursor_key` varchar(100) NOT NULL,
  `cursor_value` varchar(255) NOT NULL,
  `last_sync_at` datetime NOT NULL,
  `updated_at` datetime DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `cursor_key` (`cursor_key`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `crawler_runtime_config` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `config_group` varchar(50) NOT NULL COMMENT '配置分组',
  `config_key` varchar(100) NOT NULL COMMENT '配置键',
  `config_value` text COMMENT '配置值，复杂结构使用 JSON',
  `is_sensitive` tinyint NOT NULL DEFAULT '0' COMMENT '1=敏感字段，接口返回时脱敏',
  `remark` varchar(255) DEFAULT NULL,
  `created_at` datetime DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_group_key` (`config_group`,`config_key`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='爬虫运行配置';

CREATE TABLE IF NOT EXISTS `crawler_schedule_config` (
  `task_type` varchar(30) NOT NULL COMMENT 'site_crawl / order_crawl',
  `cron_expression` varchar(100) NOT NULL,
  `enabled` tinyint NOT NULL DEFAULT '1',
  `last_triggered_at` datetime DEFAULT NULL,
  `created_at` datetime DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`task_type`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='爬虫定时配置';

CREATE TABLE IF NOT EXISTS `site_info` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `username` varchar(100) DEFAULT NULL COMMENT '电商平台用户名',
  `builder_username` varchar(100) DEFAULT NULL COMMENT '建站者账号',
  `site_domain` varchar(255) NOT NULL COMMENT '站点域名',
  `login_url` varchar(1000) DEFAULT NULL COMMENT 'WordPress 登录地址（site/site/list.login_url）',
  `wp_admin_user` varchar(255) DEFAULT NULL COMMENT 'WordPress 登录账户（site/site/list.wp_admin_user）',
  `wp_admin_user_pwd` varchar(500) DEFAULT NULL COMMENT 'WordPress 登录密码（site/site/list.wp_admin_user_pwd）',
  `server_name` varchar(255) DEFAULT NULL COMMENT '站点所在服务器',
  `server_ip` varchar(45) DEFAULT NULL COMMENT '站点服务器 IP',
  `admin_name` varchar(100) DEFAULT NULL COMMENT '管理员名称',
  `user_group` varchar(32) DEFAULT NULL COMMENT '负责人用户组（来自站点数据）',
  `theme_name` varchar(100) DEFAULT NULL COMMENT '主题名称',
  `product_category` varchar(100) DEFAULT NULL COMMENT '商品分类',
  `cat_names` json DEFAULT NULL COMMENT 'site/site 返回的商品分类数组',
  `site_tag` tinyint NOT NULL DEFAULT '0' COMMENT '0单独建站 1批量建站 2复制站',
  `last_submitted_at` datetime DEFAULT NULL COMMENT '最近提交收录时间',
  `domain_applied_at` datetime DEFAULT NULL COMMENT '域名申请时间，用于站点月份归属',
  `created_at` datetime DEFAULT CURRENT_TIMESTAMP COMMENT 'site/list 建站时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_site_domain` (`site_domain`),
  KEY `idx_site_user_group` (`user_group`),
  KEY `idx_site_builder_username` (`builder_username`),
  KEY `idx_site_domain_applied_at` (`domain_applied_at`),
  KEY `idx_site_server` (`server_name`,`server_ip`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='站点信息';

CREATE TABLE IF NOT EXISTS `retired_site_info` (
  `site_domain` varchar(255) NOT NULL,
  `admin_name` varchar(100) DEFAULT NULL,
  `user_group` varchar(32) DEFAULT NULL,
  `theme_name` varchar(100) DEFAULT NULL,
  `product_category` varchar(100) DEFAULT NULL,
  `cat_names` json DEFAULT NULL,
  `site_tag` tinyint NOT NULL DEFAULT '0',
  `domain_applied_at` datetime DEFAULT NULL,
  `created_at` datetime DEFAULT NULL,
  `retired_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`site_domain`),
  KEY `idx_retired_site_owner` (`admin_name`,`user_group`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `orders` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `amount` decimal(10,2) DEFAULT NULL COMMENT '订单金额',
  `currency` varchar(10) DEFAULT NULL COMMENT '货币',
  `create_time` datetime DEFAULT NULL COMMENT '下单时间',
  `product_host` varchar(255) DEFAULT NULL COMMENT '商品站点域名',
  `pay_status_text` varchar(50) DEFAULT NULL COMMENT '支付状态',
  `card_number` varchar(100) DEFAULT NULL COMMENT '支付卡号（可能为掩码）',
  `customer_ip_country` varchar(100) DEFAULT NULL COMMENT '客户IP国家',
  `customer_ip` varchar(45) DEFAULT NULL COMMENT '支付平台客户IP地址（标准IPv4或IPv6）',
  `shipping_email` varchar(255) DEFAULT NULL COMMENT '收货邮箱',
  `shipping_address` json DEFAULT NULL COMMENT '支付平台原始收货地址',
  `is_valid` tinyint DEFAULT NULL COMMENT '支付平台有效标记；0 为有效',
  `is_fraud` tinyint DEFAULT NULL COMMENT '支付平台风控标记：1风控，0非风控，NULL未同步',
  `is_alarm` int DEFAULT NULL COMMENT '支付平台原始风控返回码；0正常，非0风控',
  `dedupe_key` char(64) DEFAULT NULL COMMENT '邮箱或收货地址关联后的去重键',
  `admin_name` varchar(100) DEFAULT NULL COMMENT '店铺管理员',
  `user_group` varchar(32) NOT NULL COMMENT '订单所属站点分组',
  `theme_name` varchar(100) DEFAULT NULL COMMENT '主题',
  `product_category` varchar(100) DEFAULT NULL COMMENT '商品分类',
  `site_tag` tinyint NOT NULL DEFAULT '0' COMMENT '订单所属站点标签',
  `product_info` json DEFAULT NULL COMMENT '订单爬取结果中的商品详情数组',
  `payment_channel` varchar(100) NOT NULL DEFAULT '',
  `platform_order_num` varchar(128) NOT NULL DEFAULT '',
  `merchant_order_num` varchar(128) NOT NULL DEFAULT '',
  `merchant_identity_key` binary(32) DEFAULT NULL,
  PRIMARY KEY (`user_group`,`id`),
  UNIQUE KEY `uk_order_merchant_identity` (`user_group`,`merchant_identity_key`),
  KEY `idx_create_time` (`create_time`),
  KEY `idx_product_host` (`product_host`),
  KEY `idx_order_user_group` (`user_group`),
  KEY `idx_order_dedupe_key` (`dedupe_key`),
  KEY `idx_order_local_id` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='订单信息';

CREATE TABLE IF NOT EXISTS `order_fraud_reviews` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_group` varchar(32) COLLATE utf8mb4_unicode_ci NOT NULL,
  `order_id` bigint NOT NULL,
  `email` varchar(255) COLLATE utf8mb4_unicode_ci NOT NULL,
  `decision` varchar(16) COLLATE utf8mb4_unicode_ci NOT NULL,
  `reviewer` varchar(100) COLLATE utf8mb4_unicode_ci NOT NULL,
  `note` varchar(500) COLLATE utf8mb4_unicode_ci NOT NULL,
  `reviewed_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_fraud_review_order` (`user_group`,`order_id`,`email`,`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS `site_indexing_history` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `site_domain` varchar(255) NOT NULL COMMENT '站点域名',
  `index_count` int NOT NULL DEFAULT '0' COMMENT '索引数量',
  `product_count` int NOT NULL DEFAULT '0' COMMENT '商品数量',
  `server_name` varchar(255) DEFAULT NULL COMMENT '采集时站点所在服务器',
  `server_ip` varchar(45) DEFAULT NULL COMMENT '采集时站点服务器 IP',
  `last_submitted_at` datetime DEFAULT NULL COMMENT '最近提交收录时间',
  `recorded_at` datetime NOT NULL COMMENT '记录时间',
  PRIMARY KEY (`id`),
  KEY `idx_recorded_at` (`recorded_at`),
  KEY `idx_site_domain` (`site_domain`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='站点索引历史';

CREATE TABLE IF NOT EXISTS `site_health_status` (
  `site_domain` varchar(255) NOT NULL,
  `status` varchar(16) NOT NULL,
  `reason` varchar(500) NOT NULL,
  `http_status` int DEFAULT NULL,
  `final_url` varchar(1000) DEFAULT NULL,
  `server_name` varchar(255) DEFAULT NULL,
  `server_ip` varchar(45) DEFAULT NULL,
  `admin_name` varchar(100) DEFAULT NULL,
  `user_group` varchar(32) DEFAULT NULL,
  `latency_ms` bigint NOT NULL DEFAULT '0',
  `consecutive_failures` int NOT NULL DEFAULT '0',
  `failure_since` datetime DEFAULT NULL,
  `checked_at` datetime NOT NULL,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`site_domain`),
  KEY `idx_health_status_checked` (`status`,`checked_at`),
  KEY `idx_health_group_status` (`user_group`,`status`),
  KEY `idx_health_server` (`server_ip`,`status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='站点最新健康检查状态';

CREATE TABLE IF NOT EXISTS site_quality_latest (
    site_id BIGINT NOT NULL,
    checked_domain VARCHAR(255) COLLATE utf8mb4_0900_bin NOT NULL,
    last_attempt_task_id VARCHAR(64) NOT NULL,
    last_attempt_rule_version VARCHAR(24) NOT NULL,
    last_attempt_at DATETIME(6) NOT NULL,
    last_attempt_result ENUM('SUCCESS', 'FAILED', 'SKIPPED') NOT NULL,
    last_attempt_reason VARCHAR(48) NULL,
    last_attempt_issue JSON NULL,
    last_valid_task_id VARCHAR(64) NULL,
    last_valid_at DATETIME(6) NULL,
    last_valid_rule_version VARCHAR(24) NULL,
    last_valid_grade ENUM('CRITICAL', 'IMPROVE', 'CLEAN', 'REVIEW') NULL,
    last_valid_coverage ENUM('ANALYZED', 'REVIEW') NULL,
    last_valid_review_reason VARCHAR(48) NULL,
    last_valid_issues JSON NULL,
    PRIMARY KEY (site_id),
    UNIQUE KEY uk_quality_latest_identity (site_id, checked_domain),
    KEY idx_quality_latest_attempt (last_attempt_at, site_id),
    CONSTRAINT chk_quality_latest_attempt CHECK (
        (last_attempt_result = 'SUCCESS' AND last_attempt_reason IS NULL) OR
        (last_attempt_result <> 'SUCCESS' AND last_attempt_reason IS NOT NULL)
    ),
    CONSTRAINT chk_quality_latest_valid CHECK (
        (last_valid_task_id IS NULL AND last_valid_at IS NULL
            AND last_valid_rule_version IS NULL AND last_valid_grade IS NULL
            AND last_valid_coverage IS NULL AND last_valid_review_reason IS NULL
            AND last_valid_issues IS NULL) OR
        (last_valid_task_id IS NOT NULL AND last_valid_at IS NOT NULL
            AND last_valid_rule_version IS NOT NULL AND last_valid_grade IS NOT NULL
            AND last_valid_coverage IS NOT NULL AND last_valid_issues IS NOT NULL
            AND last_valid_at <= last_attempt_at
            AND JSON_TYPE(last_valid_issues) = 'ARRAY' AND JSON_LENGTH(last_valid_issues) <= 15)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS site_quality_confirmation (
    site_id BIGINT NOT NULL,
    checked_domain VARCHAR(255) COLLATE utf8mb4_0900_bin NOT NULL,
    rule_code VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    confirmation_type ENUM('ACKNOWLEDGED', 'INTENTIONAL') NOT NULL,
    subject_host VARCHAR(253) NULL,
    confirmed_by BIGINT NOT NULL,
    confirmed_at DATETIME(6) NOT NULL,
    expires_at DATETIME(6) NOT NULL,
    note VARCHAR(500) NULL,
    PRIMARY KEY (site_id, rule_code),
    KEY idx_quality_confirmation_identity (site_id, checked_domain),
    CONSTRAINT fk_quality_confirmation_latest FOREIGN KEY (site_id, checked_domain)
        REFERENCES site_quality_latest (site_id, checked_domain) ON DELETE CASCADE,
    CONSTRAINT chk_quality_confirmation_time CHECK (expires_at > confirmed_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS site_quality_snapshot (
    site_id BIGINT NOT NULL,
    checked_domain VARCHAR(255) COLLATE utf8mb4_0900_bin NOT NULL,
    task_id VARCHAR(64) NOT NULL,
    checked_at DATETIME(6) NOT NULL,
    rule_version VARCHAR(24) NOT NULL,
    grade ENUM('CRITICAL', 'IMPROVE', 'CLEAN', 'REVIEW') NOT NULL,
    coverage ENUM('ANALYZED', 'REVIEW') NOT NULL,
    review_reason VARCHAR(48) NULL,
    issues JSON NOT NULL,
    PRIMARY KEY (site_id, task_id),
    KEY idx_quality_snapshot_identity (site_id, checked_domain),
    KEY idx_quality_snapshot_order (site_id, checked_at DESC, task_id DESC),
    CONSTRAINT fk_quality_snapshot_latest FOREIGN KEY (site_id, checked_domain)
        REFERENCES site_quality_latest (site_id, checked_domain) ON DELETE CASCADE,
    CONSTRAINT chk_quality_snapshot_issues CHECK (JSON_TYPE(issues) = 'ARRAY' AND JSON_LENGTH(issues) <= 15)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `sys_notification_channel` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `name` varchar(100) COLLATE utf8mb4_unicode_ci NOT NULL,
  `platform` varchar(20) COLLATE utf8mb4_unicode_ci NOT NULL,
  `webhook_url` varchar(2000) COLLATE utf8mb4_unicode_ci NOT NULL,
  `signing_secret` varchar(2000) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `message_template` varchar(4000) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `enabled` tinyint NOT NULL DEFAULT '1',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_notification_enabled` (`enabled`,`platform`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS `special_channel_orders` (
  `order_key` varchar(128) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL COMMENT '平台订单号，保留完整文本',
  `admin_name` varchar(100) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT 'Excel 建站人',
  `user_group` varchar(32) COLLATE utf8mb4_unicode_ci NOT NULL,
  `submitted_at` datetime NOT NULL COMMENT 'Excel 提交时间，按业务本地时间统计',
  `domain` varchar(255) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT '',
  `import_token` char(36) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '用于准确反馈本次实际新增笔数',
  `imported_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`order_key`),
  KEY `idx_special_owner_date` (`admin_name`,`submitted_at`),
  KEY `idx_special_group_date` (`user_group`,`submitted_at`),
  KEY `idx_special_import_token` (`import_token`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS `order_channel_cache` (
  `source_key` char(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `remote_id` bigint NOT NULL,
  `submitted_at` datetime NOT NULL,
  `domain` varchar(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL DEFAULT '',
  `merchant_order_num` varchar(128) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL DEFAULT '',
  `payment_channel` varchar(100) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL DEFAULT '',
  `platform_order_num` varchar(128) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL DEFAULT '',
  PRIMARY KEY (`source_key`,`remote_id`),
  KEY `idx_channel_cache_match` (`source_key`,`domain`,`merchant_order_num`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

SET FOREIGN_KEY_CHECKS=1;

INSERT IGNORE INTO sys_role(id,role_name,role_code,status) VALUES (1,'管理员','ROLE_ADMIN',1),(2,'运营人员','ROLE_OPERATOR',1),(3,'普通用户','ROLE_USER',1);

INSERT IGNORE INTO sys_user(id,username,password,nickname,status) VALUES (1,'admin','$2a$10$dTgm6d5qREmehuLVt8T7oe.XUuwjlSbCR4bTEuM1Mc5D9ROTdfw0W','系统管理员',1);

INSERT IGNORE INTO sys_user_role(user_id,role_id) VALUES (1,1);

INSERT IGNORE INTO sys_menu(id,parent_id,menu_name,menu_type,perms,path,component,icon) VALUES
(1,0,'数据看板',0,NULL,NULL,NULL,'DataBoard'),
(11,1,'概览',1,'dashboard:overview','/dashboard/overview','dashboard/Overview','DataBoard'),
(12,1,'站点与收录',1,'dashboard:site:view','/dashboard/sites','dashboard/SiteList','Link'),
(13,1,'订单列表',1,'dashboard:order:view','/dashboard/orders','dashboard/OrderList','Tickets'),
(76,1,'站点健康检查',1,'crawler:health:view','/dashboard/site-health','crawler/SiteHealth','Monitor'),
(2,0,'数据同步',0,NULL,NULL,NULL,'RefreshRight'),
(21,2,'站点、收录与订单同步',1,'crawler:site:start','/crawler/site','crawler/SiteCrawler','RefreshRight'),
(35,2,'收入参数',1,'crawler:revenue:view','/crawler/revenue-config','crawler/RevenueConfig','Money'),
(24,2,'任务历史',1,'crawler:history:view','/crawler/history','crawler/TaskHistory','Tickets'),
(28,2,'计划任务',1,'crawler:schedule:view','/crawler/schedule','crawler/ScheduleTask','Timer'),
(3,0,'系统管理',0,NULL,NULL,NULL,'Setting'),
(31,3,'用户管理',1,'system:user:list','/system/user','system/UserList','User'),
(32,3,'角色管理',1,'system:role:list','/system/role','system/RoleList','UserFilled'),
(33,3,'菜单管理',1,'system:menu:list','/system/menu','system/MenuTree','Menu'),
(73,3,'通知配置',1,'system:notification:view','/system/notification','system/NotificationConfig','Bell'),
(34,3,'操作日志',1,'system:log:view','/system/log','system/OperationLog','Document'),
(2000,21,'crawler:collect:start',2,'crawler:collect:start',NULL,NULL,NULL),
(2001,21,'crawler:order:config',2,'crawler:order:config',NULL,NULL,NULL),
(2002,21,'crawler:order:start',2,'crawler:order:start',NULL,NULL,NULL),
(2003,21,'crawler:order:view',2,'crawler:order:view',NULL,NULL,NULL),
(2004,35,'crawler:revenue:update',2,'crawler:revenue:update',NULL,NULL,NULL),
(2005,21,'crawler:schedule:trigger',2,'crawler:schedule:trigger',NULL,NULL,NULL),
(2006,21,'crawler:schedule:update',2,'crawler:schedule:update',NULL,NULL,NULL),
(2007,21,'crawler:site:config:update',2,'crawler:site:config:update',NULL,NULL,NULL),
(2008,21,'crawler:task:control',2,'crawler:task:control',NULL,NULL,NULL),
(2009,21,'crawler:task:delete',2,'crawler:task:delete',NULL,NULL,NULL),
(2010,3,'system:menu:create',2,'system:menu:create',NULL,NULL,NULL),
(2011,3,'system:menu:delete',2,'system:menu:delete',NULL,NULL,NULL),
(2012,3,'system:menu:update',2,'system:menu:update',NULL,NULL,NULL),
(2013,3,'system:notification:manage',2,'system:notification:manage',NULL,NULL,NULL),
(2014,3,'system:notification:test',2,'system:notification:test',NULL,NULL,NULL),
(2015,3,'system:role:assign',2,'system:role:assign',NULL,NULL,NULL),
(2016,3,'system:role:create',2,'system:role:create',NULL,NULL,NULL),
(2017,3,'system:role:delete',2,'system:role:delete',NULL,NULL,NULL),
(2018,3,'system:role:update',2,'system:role:update',NULL,NULL,NULL),
(2019,3,'system:user:assign',2,'system:user:assign',NULL,NULL,NULL),
(2020,3,'system:user:create',2,'system:user:create',NULL,NULL,NULL),
(2021,3,'system:user:delete',2,'system:user:delete',NULL,NULL,NULL),
(2022,3,'system:user:update',2,'system:user:update',NULL,NULL,NULL);

SET NAMES utf8mb4;

INSERT INTO sys_menu (parent_id, menu_name, menu_type, perms, path, component, icon, sort_order)
SELECT 1, '站点订单排行', 1, 'dashboard:order:view', '/dashboard/site-order-ranking', 'dashboard/SiteOrderRanking', 'Histogram', 4
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE path = '/dashboard/site-order-ranking');

-- Inherit access from the existing order-list menu, including custom roles.
INSERT IGNORE INTO sys_role_menu (role_id, menu_id)
SELECT DISTINCT rm.role_id, ranking.id
FROM sys_role_menu rm
JOIN sys_menu orders ON orders.id = rm.menu_id AND orders.path = '/dashboard/orders'
CROSS JOIN sys_menu ranking
WHERE ranking.path = '/dashboard/site-order-ranking';

INSERT INTO sys_menu (parent_id, menu_name, menu_type, perms, path, component, icon, sort_order)
SELECT 1, '加购与结算分析', 1, 'dashboard:behavior:view', '/dashboard/site-behavior', 'dashboard/SiteBehavior', 'DataAnalysis', 6
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE path = '/dashboard/site-behavior');

INSERT INTO sys_menu (parent_id, menu_name, menu_type, perms, path, component, icon, sort_order)
SELECT m.id, 'dashboard:behavior:config', 2, 'dashboard:behavior:config', NULL, NULL, NULL, 0
FROM sys_menu m
WHERE m.path = '/dashboard/site-behavior'
  AND NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'dashboard:behavior:config');

INSERT IGNORE INTO sys_role_menu(role_id,menu_id) SELECT 1,id FROM sys_menu WHERE status=1;

INSERT IGNORE INTO crawler_schedule_config(task_type,cron_expression,enabled) VALUES ('site_crawl','0 0 */6 * * ?',1),('site_index','0 0 0 * * ?',1),('order_crawl','0 0 */6 * * ?',1);

-- Legacy rows and business tables remain available for a separate Studio migration.
UPDATE sys_menu SET status=0 WHERE id IN (4,5,14,15,41,42,63,70,71) OR
    path IN ('/dashboard/products','/crawler/site-config','/crawler/selector-template','/categories','/new-site') OR
    perms LIKE 'dashboard:product:%' OR perms LIKE 'crawler:site:config:%' OR perms LIKE 'selector:%' OR perms LIKE 'newsite:%' OR perms LIKE 'category:%';


CREATE TABLE IF NOT EXISTS schema_migrations(version VARCHAR(255) PRIMARY KEY,applied_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

INSERT IGNORE INTO schema_migrations(version)
SELECT version FROM (
SELECT '20260726_add_task_progress.sql' AS version
UNION ALL
SELECT '20260812_expand_product_engines.sql'
UNION ALL
SELECT '20260812_split_crawler_navigation.sql'
UNION ALL
SELECT '20260813_add_task_crawl_log.sql'
UNION ALL
SELECT '20260813_add_user_group.sql'
UNION ALL
SELECT '20260813_split_order_platforms.sql'
UNION ALL
SELECT '20260814_add_normal_user_permissions.sql'
UNION ALL
SELECT '20260814_normalize_product_category_labels.sql'
UNION ALL
SELECT '20260814_optimize_product_queries.sql'
UNION ALL
SELECT '20260814_rename_data_source_navigation.sql'
UNION ALL
SELECT '20260816_add_user_data_scope.sql'
UNION ALL
SELECT '20260816_fix_system_management.sql'
UNION ALL
SELECT '20260817_add_order_product_info.sql'
UNION ALL
SELECT '20260817_add_schedule_task_menu.sql'
UNION ALL
SELECT '20260817_fix_sys_menu_encoding.sql'
UNION ALL
SELECT '20260817_normalize_crawler_schedules.sql'
UNION ALL
SELECT '20260817_restore_product_collection_menu.sql'
UNION ALL
SELECT '20260818_add_product_dedupe_key.sql'
UNION ALL
SELECT '20260818_add_product_role_and_product_filters.sql'
UNION ALL
SELECT '20260818_expand_user_scope_and_revenue.sql'
UNION ALL
SELECT '20260818_restore_dashboard_navigation.sql'
UNION ALL
SELECT '20260819_add_new_site_module.sql'
UNION ALL
SELECT '20260819_extend_new_site_ai_config.sql'
UNION ALL
SELECT '20260819_extend_new_site_categories.sql'
UNION ALL
SELECT '20260826_add_order_card_number.sql'
UNION ALL
SELECT '20260826_add_site_domain_applied_at.sql'
UNION ALL
SELECT '20260826_add_site_server_ip_builder.sql'
UNION ALL
SELECT '20260826_extend_site_index_metadata.sql'
UNION ALL
SELECT '20260827_add_new_site_delete_permission.sql'
UNION ALL
SELECT '20260827_fix_product_site_identity.sql'
UNION ALL
SELECT '20260827_product_quality.sql'
UNION ALL
SELECT '20260827_product_workspace_indexes.sql'
UNION ALL
SELECT '20260827_shared_categories_indexing.sql'
UNION ALL
SELECT '20260827_utf8_category_repair.sql'
UNION ALL
SELECT '20260901_add_new_site_assets.sql'
UNION ALL
SELECT '20260901_split_task_crawl_logs.sql'
UNION ALL
SELECT '20260909_add_order_shipping_identity.sql'
UNION ALL
SELECT '20260909_fix_new_site_asset_permission.sql'
UNION ALL
SELECT '20260911_add_site_classification_and_batch_commission.sql'
UNION ALL
SELECT '20260912_optimize_data_sync_tasks.sql'
UNION ALL
SELECT '20260917_consolidate_site_workspaces.sql'
UNION ALL
SELECT '20260918_integrate_order_sync.sql'
UNION ALL
SELECT '20260918_make_commission_rules_fixed.sql'
UNION ALL
SELECT '20260919_harden_system_management.sql'
UNION ALL
SELECT '20260920_add_notification_channels.sql'
UNION ALL
SELECT '20260921_add_notification_templates.sql'
UNION ALL
SELECT '20260921_move_custom_category.sql'
UNION ALL
SELECT '20260922_add_site_login_credentials.sql'
UNION ALL
SELECT '20260924_add_shared_field_scope.sql'
UNION ALL
SELECT '20260925_add_site_health_monitor.sql'
UNION ALL
SELECT '20260925_add_site_health_user_notice.sql'
UNION ALL
SELECT '20260927_move_site_health_to_dashboard.sql'
UNION ALL
SELECT '20261001_manual_admin_site_health.sql'
UNION ALL
SELECT '20261008_preserve_retired_site_orders.sql'
UNION ALL
SELECT '20261019_add_order_fraud_reviews.sql'
UNION ALL
SELECT '20261027_add_order_platform_risk.sql'
UNION ALL
SELECT '20261027_add_order_risk_alarm_code.sql'
UNION ALL
SELECT '20261102_add_special_channel_orders.sql'
UNION ALL
SELECT '20261103_discard_special_channel_domains.sql'
UNION ALL
SELECT '20261103_incremental_order_channel_cache.sql'
UNION ALL
SELECT '20261103_order_channel_enrichment.sql'
UNION ALL
SELECT '20261104_merchant_order_identity.sql'
UNION ALL
SELECT '20261106_add_order_customer_ip.sql'
) included_migrations WHERE @cyberflow_fresh_baseline = 1;
