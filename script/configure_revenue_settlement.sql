-- Optional configuration only. Does not delete orders, sites or related records.
-- Requires the backend version supporting these revenue parameters.
USE cyberflow;
START TRANSACTION;
INSERT INTO crawler_runtime_config (config_group, config_key, config_value, is_sensitive, remark)
VALUES
    ('revenue', 'excludedUserGroups', '["AB","C","D"]', 0, '排除组别（精确匹配）'),
    ('revenue', 'specialChannelOrderAmount', '30', 0, '每笔去重订单金额（美元）'),
    ('revenue', 'specialChannelSettlementMode', '"BEFORE_RECOVERY"', 0, 'BEFORE_RECOVERY 回款前计入；AFTER_RECOVERY 回款后计入')
ON DUPLICATE KEY UPDATE config_value=VALUES(config_value), updated_at=NOW();
COMMIT;

-- To switch to settlement after recovery, change BEFORE_RECOVERY above to AFTER_RECOVERY.
-- To restore all groups, set excludedUserGroups to [].
