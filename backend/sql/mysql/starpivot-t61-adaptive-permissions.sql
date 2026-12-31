-- ----------------------------
-- starPivot T61：AI 报表 / AI 图表 菜单权限点（FR-52）
-- 日期：2026-12-25
-- 说明：
--   1. 两个二级菜单的 permission 设为 ai:report:query / ai:chart:query；
--      后端自适应读取/规划/导出的权限守卫按当前登录用户的菜单权限判定。
--   2. 仅当原 permission 为空时写入，不覆盖人工配置；可重复执行。
--   3. 菜单权限缓存（permission_menu_id_list）在首次按新权限查询时自然建立；
--      若库里此前已有同名权限字符串的负缓存，执行后请重启临时基座或清对应缓存。
-- ----------------------------
UPDATE `system_menu`
SET `permission` = 'ai:report:query', `update_time` = NOW()
WHERE `deleted` = b'0' AND `name` = 'AI 报表' AND `path` = 'report'
  AND (`permission` IS NULL OR `permission` = '');

UPDATE `system_menu`
SET `permission` = 'ai:chart:query', `update_time` = NOW()
WHERE `deleted` = b'0' AND `name` = 'AI 图表' AND `path` = 'chart'
  AND (`permission` IS NULL OR `permission` = '');