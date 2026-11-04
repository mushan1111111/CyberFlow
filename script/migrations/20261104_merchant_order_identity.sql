-- Keep existing local IDs and historical retry rows. New writes identify an
-- order by group + normalized site + the payment platform's merchant number.
SET @has_identity = (SELECT COUNT(*) FROM information_schema.columns
    WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='orders' AND COLUMN_NAME='merchant_identity_key');
SET @ddl = IF(@has_identity=0, 'ALTER TABLE orders ADD COLUMN merchant_identity_key BINARY(32) NULL', 'SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @has_local_index = (SELECT COUNT(*) FROM information_schema.statistics
    WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='orders' AND COLUMN_NAME='id' AND SEQ_IN_INDEX=1);
SET @ddl = IF(@has_local_index=0, 'ALTER TABLE orders ADD INDEX idx_order_local_id (id)', 'SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @is_local_auto = (SELECT COUNT(*) FROM information_schema.columns
    WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='orders' AND COLUMN_NAME='id' AND EXTRA LIKE '%auto_increment%');
SET @ddl = IF(@is_local_auto=0, 'ALTER TABLE orders MODIFY COLUMN id BIGINT NOT NULL AUTO_INCREMENT', 'SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- Pick one existing row for future updates without deleting past attempts or
-- changing their amounts, statuses, recipient data, or deduplication keys.
UPDATE orders target
JOIN (
    SELECT user_group,id AS canonical_id,identity_key FROM (
        SELECT keyed.*, ROW_NUMBER() OVER (
            PARTITION BY user_group,identity_key ORDER BY create_time DESC,id DESC) AS position
        FROM (
            SELECT user_group,id,create_time,
                UNHEX(SHA2(CONCAT(LOWER(CASE WHEN LEFT(TRIM(product_host),4)='www.'
                    THEN SUBSTRING(TRIM(product_host),5) ELSE TRIM(product_host) END), CHAR(31), TRIM(merchant_order_num)),256)) AS identity_key
            FROM orders
            WHERE TRIM(COALESCE(merchant_order_num,''))<>'' AND TRIM(COALESCE(product_host,''))<>''
        ) keyed
    ) ranked WHERE position=1
) canonical ON target.user_group=canonical.user_group AND target.id=canonical.canonical_id
SET target.merchant_identity_key=canonical.identity_key
WHERE target.merchant_identity_key IS NULL;

SET @has_unique_identity = (SELECT COUNT(*) FROM information_schema.statistics
    WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='orders' AND INDEX_NAME='uk_order_merchant_identity');
SET @ddl = IF(@has_unique_identity=0,
    'ALTER TABLE orders ADD UNIQUE INDEX uk_order_merchant_identity (user_group,merchant_identity_key)', 'SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
