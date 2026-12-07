-- A merchant order number may be reused across payment attempts, so the
-- platform transactionId must be stored and participate in order identity.
-- This lets multiple attempts sharing the same orderSn coexist instead of
-- collapsing into a single row (which previously dropped paid orders that
-- were followed by a later failed retry).
SET @has_tx = (SELECT COUNT(*) FROM information_schema.columns
    WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='orders' AND COLUMN_NAME='transaction_id');
SET @ddl = IF(@has_tx=0, 'ALTER TABLE orders ADD COLUMN transaction_id VARCHAR(64) NOT NULL DEFAULT '''' AFTER merchant_order_num', 'SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
