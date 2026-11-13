SET NAMES utf8mb4;
-- Keep the upstream validity flag untouched. Local IP/card comparisons are separate.
SET @customer_ip_exists = (SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='orders' AND COLUMN_NAME='customer_ip');
SET @customer_ip_sql = IF(@customer_ip_exists=0,
    'ALTER TABLE orders ADD COLUMN customer_ip VARCHAR(45) NULL COMMENT ''支付平台客户IP地址（标准IPv4或IPv6）'' AFTER customer_ip_country',
    'SELECT 1');
PREPARE customer_ip_stmt FROM @customer_ip_sql;
EXECUTE customer_ip_stmt;
DEALLOCATE PREPARE customer_ip_stmt;
