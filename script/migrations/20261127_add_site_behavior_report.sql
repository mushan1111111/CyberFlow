SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS `site_behavior_report` (
  `task_id` varchar(64) NOT NULL,
  `start_date` date NOT NULL,
  `end_date` date NOT NULL,
  `report_json` json DEFAULT NULL,
  PRIMARY KEY (`task_id`),
  CONSTRAINT `fk_site_behavior_report_task` FOREIGN KEY (`task_id`) REFERENCES `task_history` (`task_id`) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

INSERT INTO sys_menu (parent_id, menu_name, menu_type, perms, path, component, icon, sort_order)
SELECT 1, '加购与结算分析', 1, 'dashboard:behavior:view', '/dashboard/site-behavior', 'dashboard/SiteBehavior', 'DataAnalysis', 6
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE path = '/dashboard/site-behavior');

INSERT IGNORE INTO sys_role_menu (role_id, menu_id)
SELECT r.id, m.id FROM sys_role r CROSS JOIN sys_menu m
WHERE r.role_code = 'ROLE_ADMIN' AND m.path = '/dashboard/site-behavior';
