SET NAMES utf8mb4;

INSERT INTO sys_menu (parent_id, menu_name, menu_type, perms, path, component, icon, sort_order)
SELECT m.id, 'dashboard:behavior:config', 2, 'dashboard:behavior:config', NULL, NULL, NULL, 0
FROM sys_menu m
WHERE m.path = '/dashboard/site-behavior'
  AND NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'dashboard:behavior:config');

INSERT IGNORE INTO sys_role_menu (role_id, menu_id)
SELECT r.id, m.id
FROM sys_role r
JOIN sys_menu m ON m.perms = 'dashboard:behavior:config'
WHERE r.role_code = 'ROLE_ADMIN';
