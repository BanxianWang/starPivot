# Mock 数据

本目录提供四个相互独立的制造业务 Mock 库，供 starPivot 的 MCP 查询包进行只读演示与验收：

| 数据集 | 目标数据库 | 文件目录 |
| --- | --- | --- |
| MES（工单、工艺路线、报工、不良） | `starpivot_mes_mock` | `mes/` |
| ERP（销售、采购、BOM、物料、供应商/客户） | `starpivot_erp_mock` | `erp/` |
| WMS（批次、库存、出入库履历、冻结） | `starpivot_wms_mock` | `wms/` |
| QMS（来料/制程检验、不良、NCR、CAPA、冲突登记） | `starpivot_qms_mock` | `qms/` |

每个数据集目录包含：

- `schema.mysql.sql`：MySQL 8 建表脚本；
- `seed.sql`：可重放的示例数据；
- `mock_contract.md`：字段口径、跨系统键契约、脏数据说明与自测 SQL。

## 导入示例

以下命令中的 `<root_user>`、`<your_password>` 为占位符，请替换为本机 MySQL 的凭据：

```bash
for db in starpivot_mes_mock starpivot_erp_mock starpivot_wms_mock starpivot_qms_mock; do
  mysql -h 127.0.0.1 -P 3306 -u <root_user> -p -e "CREATE DATABASE IF NOT EXISTS \`$db\` DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;"
done

for pair in "mes:starpivot_mes_mock" "erp:starpivot_erp_mock" "wms:starpivot_wms_mock" "qms:starpivot_qms_mock"; do
  dir="${pair%%:*}"; db="${pair##*:}"
  mysql -h 127.0.0.1 -P 3306 -u <root_user> -p "$db" < "backend/mock-data/$dir/schema.mysql.sql"
  mysql -h 127.0.0.1 -P 3306 -u <root_user> -p "$db" < "backend/mock-data/$dir/seed.sql"
done
```

> 注意：`qms/schema.mysql.sql` 与 `qms/seed.sql` 内部包含 `CREATE DATABASE` / `USE` 语句，按上面方式在仓库根目录执行即可。

## 只读账号

MCP 查询包应使用仅具 `SELECT` 权限的账号。请在数据库中自行创建强口令并授权，口令不要写入仓库：

```sql
CREATE USER IF NOT EXISTS 'starpivot_mock_ro'@'%' IDENTIFIED BY '<YOUR_READONLY_PASSWORD>';
GRANT SELECT ON starpivot_mes_mock.* TO 'starpivot_mock_ro'@'%';
GRANT SELECT ON starpivot_erp_mock.* TO 'starpivot_mock_ro'@'%';
GRANT SELECT ON starpivot_wms_mock.* TO 'starpivot_mock_ro'@'%';
GRANT SELECT ON starpivot_qms_mock.* TO 'starpivot_mock_ro'@'%';
FLUSH PRIVILEGES;
```

然后在启动 MCP 服务前设置：

```bash
export STARPIVOT_MCP_DB_USERNAME=starpivot_mock_ro
export STARPIVOT_MCP_DB_PASSWORD="<YOUR_READONLY_PASSWORD>"
```

## 口径摘要

- 时间优先使用带时区的 ISO 8601 字符串，缺失字段使用 `NULL`；
- 数量/金额与单位分列，不把单位隐含在字段名里；
- 跨系统只靠业务键关联，不建跨库外键；
- 数据集中的“脏数据”用于验证空值、单位混用、冲突并列、来源可追溯等场景，各契约文件列有预期行为；
- 生成与校验脚本属于开发期辅助工具，未随本展示仓库提供；可直接导入本目录的 SQL 文件复现数据。
