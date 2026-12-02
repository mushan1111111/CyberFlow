-- Legacy rows and business tables remain available for a separate Studio migration.
UPDATE sys_menu SET status=0 WHERE id IN (4,5,14,15,41,42,63,70,71) OR
    path IN ('/dashboard/products','/crawler/site-config','/crawler/selector-template','/categories','/new-site') OR
    perms LIKE 'dashboard:product:%' OR perms LIKE 'crawler:site:config:%' OR perms LIKE 'selector:%' OR perms LIKE 'newsite:%' OR perms LIKE 'category:%';
