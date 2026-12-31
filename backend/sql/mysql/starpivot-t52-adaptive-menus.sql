-- ----------------------------
-- starPivot T52：AI 报表 / AI 图表 二级菜单与默认角色授权
-- 需求：原始需求 V1.8 FR-43（两菜单入口与双栏布局）、FR-52（菜单权限）
-- 日期：2026-12-23
-- 说明：
--   1. 两个菜单挂在「AI 大模型」下，与「AI 对话」同级；
--      路由为 /ai/report、/ai/chart，视图为 ai/report/index.vue、ai/chart/index.vue。
--   2. 菜单可见性沿用 system_role_menu：无授权的非超管角色在 /get-permission-info 中拿不到菜单与路由；
--      超级管理员（role.code=super_admin）由权限服务自动拥有全部菜单，无需另插授权行。
--   3. 默认把新菜单授予当前已拥有「AI 对话」菜单的非超管角色（现有库中为「普通角色」）。
--      如不希望某角色可见，在「系统管理 → 角色管理 → 菜单权限」取消勾选即可。
--   4. 可重复执行：按 父目录 + path 判重，按 角色 + 菜单 判重。
-- ----------------------------

INSERT INTO system_menu (name, permission, type, sort, parent_id, path, icon, component, component_name, status, visible, keep_alive, always_show, creator, updater, deleted)
SELECT 'AI 报表', '', 2, 8, p.id, 'report', 'ep:document', 'ai/report/index.vue', 'AiReport', 0, b'1', b'1', b'1', '1', '1', b'0'
FROM system_menu p
WHERE p.name = 'AI 大模型' AND p.parent_id = 0 AND p.deleted = b'0'
  AND NOT EXISTS (
    SELECT 1 FROM system_menu c WHERE c.parent_id = p.id AND c.path = 'report' AND c.deleted = b'0'
  );

INSERT INTO system_menu (name, permission, type, sort, parent_id, path, icon, component, component_name, status, visible, keep_alive, always_show, creator, updater, deleted)
SELECT 'AI 图表', '', 2, 9, p.id, 'chart', 'ep:data-analysis', 'ai/chart/index.vue', 'AiChart', 0, b'1', b'1', b'1', '1', '1', b'0'
FROM system_menu p
WHERE p.name = 'AI 大模型' AND p.parent_id = 0 AND p.deleted = b'0'
  AND NOT EXISTS (
    SELECT 1 FROM system_menu c WHERE c.parent_id = p.id AND c.path = 'chart' AND c.deleted = b'0'
  );

-- 默认授权：沿用「AI 对话」已有授权角色（非超管）；仅补充缺失的授权行。
INSERT INTO system_role_menu (role_id, menu_id, creator, updater, deleted, tenant_id)
SELECT DISTINCT rm.role_id, m.id, '1', '1', b'0', rm.tenant_id
FROM system_role_menu rm
JOIN system_menu chat ON chat.id = rm.menu_id
  AND chat.path = 'chat' AND chat.type = 2 AND chat.deleted = b'0'
JOIN system_menu parent ON parent.id = chat.parent_id
  AND parent.name = 'AI 大模型' AND parent.deleted = b'0'
JOIN system_role r ON r.id = rm.role_id
  AND r.deleted = b'0' AND r.code <> 'super_admin'
JOIN system_menu m ON m.parent_id = parent.id
  AND m.path IN ('report', 'chart') AND m.type = 2 AND m.deleted = b'0'
WHERE rm.deleted = b'0'
  AND NOT EXISTS (
    SELECT 1 FROM system_role_menu x
    WHERE x.role_id = rm.role_id AND x.menu_id = m.id AND x.deleted = b'0'
  );
