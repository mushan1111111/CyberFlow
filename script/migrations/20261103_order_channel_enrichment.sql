-- Enrich existing payment orders only. No order tables are replaced or cleared.
SET @has_channel = (SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='orders' AND COLUMN_NAME='payment_channel');
SET @ddl = IF(@has_channel=0, 'ALTER TABLE orders ADD COLUMN payment_channel VARCHAR(100) NOT NULL DEFAULT ''''', 'SELECT 1');
PREPARE channel_stmt FROM @ddl;
EXECUTE channel_stmt;
DEALLOCATE PREPARE channel_stmt;
SET @has_number = (SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='orders' AND COLUMN_NAME='platform_order_num');
SET @ddl = IF(@has_number=0, 'ALTER TABLE orders ADD COLUMN platform_order_num VARCHAR(128) NOT NULL DEFAULT ''''', 'SELECT 1');
PREPARE number_stmt FROM @ddl;
EXECUTE number_stmt;
DEALLOCATE PREPARE number_stmt;

SET @has_merchant = (SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='orders' AND COLUMN_NAME='merchant_order_num');
SET @ddl = IF(@has_merchant=0, 'ALTER TABLE orders ADD COLUMN merchant_order_num VARCHAR(128) NOT NULL DEFAULT ''''', 'SELECT 1');
PREPARE merchant_stmt FROM @ddl;
EXECUTE merchant_stmt;
DEALLOCATE PREPARE merchant_stmt;

-- Convert an existing per-successful-order price to a direct per-order price.
-- 50% x $60 becomes $30; customized old prices retain the same monetary result.
UPDATE crawler_runtime_config price LEFT JOIN crawler_runtime_config marker
 ON marker.config_group='revenue' AND marker.config_key='specialChannelPricingBasis'
SET price.config_value=CAST(ROUND(CAST(price.config_value AS DECIMAL(18,4))/2,2) AS CHAR)
WHERE price.config_group='revenue' AND price.config_key='specialChannelOrderAmount' AND marker.id IS NULL
  AND price.config_value REGEXP '^[0-9]+([.][0-9]+)?$';

INSERT IGNORE INTO crawler_runtime_config (config_group, config_key, config_value, is_sensitive, remark)
VALUES ('revenue','specialChannelPricingBasis','"PER_ORDER"',0,'特殊通道每笔订单直接计价');
