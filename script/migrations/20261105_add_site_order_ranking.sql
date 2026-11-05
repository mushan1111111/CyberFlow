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
