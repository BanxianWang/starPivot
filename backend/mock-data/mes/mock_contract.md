# starPivot · MES Mock 数据集（T03 交付）

由 `scripts/gen_mes_mock.py` 确定性生成并直接重建 MySQL 库，`scripts/verify_mes_mock.py` 独立校验。

## 1. 数据源与文件

**主数据源是一台真实 MySQL 8 实例里的独立库，不是文件数据库。** MES-MCP 用连接串直连该库查询，Mock 模式与后续真实 MES 接入走同一套 SQL 通路，切换时只改连接配置。

| 项 | 值 |
| --- | --- |
| 实例 | `127.0.0.1:3306`（MySQL 8.4.10） |
| 库名 | `starpivot_mes_mock`（utf8mb4 / utf8mb4_unicode_ci） |
| 只读账号 | `starpivot_mock_ro`（仅本库 SELECT，实测写入被拒 1142） |
| 密码 | 不写入本文件；请通过环境变量 `STARPIVOT_MCP_DB_PASSWORD` 配置 |

| 文件 | 说明 |
| --- | --- |
| `schema.mysql.sql` | MySQL 8 建表 DDL（主键列宽固定，数值 DECIMAL） |
| `seed.sql` | 全量种子（`DELETE` + `INSERT`，358 条语句），可重放到任意 MySQL 实例 |
| `mock_contract.md` | 本文件：口径、契约、脏数据清单 |

重建方式：`python gen_mes_mock.py` 会 **DROP + CREATE + 全量灌数**，一次跑完即对齐；只想产出 SQL 文件加 `--no-apply`。

业务记录合计 **228** 条，脏数据 **28** 条（**12.28%**，落在需求 10%–15% 区间）。

| 表 | 行数 | 对应需求规模 |
| --- | --- | --- |
| mes_work_order | 20 | 工单 20 |
| mes_routing | 10 | 工艺路线 10 |
| mes_routing_step | 48 | （路线明细，无硬指标） |
| mes_work_report | 100 | 报工 100 |
| mes_defect_record | 50 | 不良 50 |
| mock_key_contract | 94 | 跨系统键契约 |
| mes_dirty_log | 28 | 脏数据登记 |

## 2. 三条硬口径（贯穿全部表）

1. **时间**：一律 `YYYY-MM-DDTHH:MM:SS+08:00`。裸时间只出现在已登记的脏数据里，工具必须显式标注 `inferred`，不得静默改写。
2. **数量**：数值与单位分列，单位不隐含在字段名里；`plan_qty`/`report_qty`/`defect_qty` 各自配 `qty_unit`。
3. **缺失**：一律 `NULL`，禁止用 `0` 或空串代替；工具返回时必须把缺失字段显式暴露为 `null`，不得补默认值。

## 3. 主数据与工艺路线

| 工艺路线 | 物料 | 版本 | 生效 | 失效 | 状态 | 工序 |
| --- | --- | --- | --- | --- | --- | --- |
| R-01 | SA-1101 | V1 | 2026-01-01 | — | ACTIVE | OP10→OP20→OP30→OP50→OP70 |
| R-02 | SA-1102 | V1 | 2025-06-01 | 2026-09-30 | OBSOLETE | OP10→OP20→OP50→OP60 |
| R-03 | SA-1102 | V2 | 2026-10-01 | — | ACTIVE | OP10→OP20→OP30→OP50→OP60 |
| R-04 | SA-1103 | V1 | 2026-01-01 | — | ACTIVE | OP10→OP20→OP50→OP60 |
| R-05 | SA-1104 | V1 | 2026-02-01 | — | ACTIVE | OP10→OP20→OP30→OP50→OP60 |
| R-06 | SA-1105 | V1 | 2026-01-01 | — | ACTIVE | OP10→OP30→OP40→OP70 |
| R-07 | FG-1201 | V1 | 2026-03-01 | — | ACTIVE | OP10→OP20→OP30→OP40→OP50→OP60 |
| R-08 | FG-1202 | V1 | 2026-03-01 | — | ACTIVE | OP10→OP20→OP30→OP40→OP50→OP60 |
| R-09 | SA-1106 | V1 | 2026-04-01 | — | ACTIVE | OP10→OP20→OP50→OP60 |
| R-10 | FG-1203 | V1 | 2026-05-01 | — | ACTIVE | OP10→OP20→OP30→OP50→OP60 |

**R-02 是刻意保留的失效版本**：SA-1102 的 V1 于 2026-09-30 失效，V2（R-03）自 2026-10-01 生效。工单 `WO-20261116-002` 仍引用 R-02，用于验证 D5 的版本冲突处理。

## 4. 工单清单

| 工单 | 物料 | 路线 | 计划量 | 单位 | 状态 | 备注 |
| --- | --- | --- | --- | --- | --- | --- |
| WO-20261116-001 | SA-1101 | R-01 | 600.00 | PCS | CLOSED |  |
| WO-20261116-002 | SA-1102 | R-02 | 300.00 | PCS | CLOSED | 引用失效路线 V1 |
| WO-20261117-001 | FG-1201 | R-07 | — | — | CLOSED | 计划数量未下达 |
| WO-20261117-002 | SA-1103 | R-04 | 900.00 | PCS | CLOSED |  |
| WO-20261118-001 | SA-1104 | R-05 | 300.00 | SET | CLOSED | CLOSED 但缺完工时间 |
| WO-20261118-002 | SA-1102 | R-03 | 600.00 | PCS | CLOSED |  |
| WO-20261119-001 | FG-1202 | R-08 | 300.00 | PCS | FINISHED |  |
| WO-20261119-002 | SA-1105 | R-06 | 600.00 | PCS | FINISHED |  |
| WO-20261120-001 | SA-1106 | R-09 | 600.00 | PCS | FINISHED | 描述仅英文 |
| WO-20261120-002 | FG-1203 | R-10 | 300.00 | PCS | FINISHED |  |
| WO-20261123-001 | SA-1101 | R-01 | 600.00 | PCS | IN_PROGRESS |  |
| WO-20261123-002 | SA-1102 | R-03 | 900.00 | PCS | IN_PROGRESS | 描述仅中文 |
| WO-20261124-001 | FG-1201 | R-07 | 1.20 | 千件 | IN_PROGRESS | 计划单位千件（与 PCS 混用） |
| WO-20261124-002 | SA-1103 | R-04 | 600.00 | PCS | IN_PROGRESS |  |
| WO-20261125-001 | SA-1104 | R-05 | 600.00 | SET | IN_PROGRESS |  |
| WO-20261125-002 | SA-1102A | R-03 | 300.00 | PCS | IN_PROGRESS | 物料双编码 SA-1102A |
| WO-20261126-001 | FG-1202 | R-08 | 600.00 | PCS | RELEASED | 已下达未开工 |
| WO-20261126-002 | SA-1105 | R-06 | 600.00 | PCS | RELEASED | 计划完工未排定 |
| WO-20261127-001 | SA-1106 | R-09 | 300.00 | PCS | RELEASED |  |
| WO-20261127-002 | FG-1203 | R-10 | 600.00 | PCS | CREATED |  |

## 5. 跨系统契约（D9 / D11 / D13 的落库依据）

`mock_key_contract` 把后续任务必须补齐的键值先固定下来，避免做成孤儿数据。

| 键类型 | 归属系统 | 补齐任务 | 条数 |
| --- | --- | --- | --- |
| batch | WMS / T11 | — | 18 |
| inspection | QMS / T13 | — | 46 |
| material | ERP / T09 | — | 10 |
| sales_order | ERP / T09 | — | 20 |

- **物料**：MES 只持编码，名称/规格/默认供应商由 T09 的 ERP Mock 补；`SA-1102A` 与 `SA-1102` 同物料双编码，留待 T18 共享主数据映射确认唯一编码。
- **销售订单**：20 张工单各对应一个 `SO-2026-01xx`，T09 必须按此编号生成订单头与行项目。
- **批次**：不良记录引用的批次号，T11 的 WMS Mock 必须能反查到库存与冻结状态。
- **检验单**：不良的 `inspection_no`，T13 的 QMS Mock 必须存在对应结论（4 条刻意缺失）。

## 6. 脏数据清单（28 条，每条含预期行为）

| ID | 表 | 记录 | 字段 | 类型 | 原始值 | 预期行为 | 处理任务 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| DT-001 | mes_work_order | WO-20261116-002 | routing_id | stale_routing | R-02 | 引用的工艺路线 V1 已于 2026-09-30 失效：返回该版本并标注 conflict，不得静默替换为 V2 | T05 |
| DT-002 | mes_work_order | WO-20261126-001 | actual_start_time | missing_value | NULL | 已下达未开工：返回 null，禁止用计划开始时间代替 | T04 |
| DT-003 | mes_work_order | WO-20261126-002 | plan_end_time | missing_value | NULL | 计划完工时间未排定：返回 null 并提示缺失 | T04 |
| DT-004 | mes_work_order | WO-20261124-001 | qty_unit | unit_mixed | 千件 | 计划单位为千件、报工单位为 PCS：归一为件(1200)并在输出标注原单位，不得静默换算 | T05 |
| DT-005 | mes_work_order | WO-20261118-001 | actual_end_time | missing_value | NULL | 状态 CLOSED 但缺完工时间：返回 null，禁止用计划完工时间填充 | T04 |
| DT-006 | mes_work_order | WO-20261120-001 | material_desc | zh_en_mixed | EGR Valve Body | 描述只有英文：原样返回并标注缺失中文名，不做机器翻译 | T04 |
| DT-007 | mes_work_order | WO-20261123-002 | material_desc | zh_en_mixed | 喷油器总成 | 描述只有中文：原样返回并标注缺失英文名 | T04 |
| DT-008 | mes_routing_step | R-03/OP30 | standard_time_min | missing_value | NULL | 标准工时未维护：返回 null，不补 0 | T05 |
| DT-009 | mes_work_report | WR-0009 | report_time | timezone_naive | 2026-11-18 09:20:00 | 时间不带时区：按工厂默认 +08:00 归一，并在响应里标注 inferred，不得静默改写 | T05 |
| DT-010 | mes_work_report | WR-0027 | report_time | timezone_naive | 2026-11-19 13:05:00 | 时间不带时区：按工厂默认 +08:00 归一，并在响应里标注 inferred，不得静默改写 | T05 |
| DT-011 | mes_work_report | WR-0058 | report_time | timezone_naive | 2026-11-23 10:40:00 | 时间不带时区：按工厂默认 +08:00 归一，并在响应里标注 inferred，不得静默改写 | T05 |
| DT-012 | mes_work_report | WR-0017 | operator_code | missing_value | NULL | 操作工未记录：返回 null | T05 |
| DT-013 | mes_work_report | WR-0033 | operator_code | missing_value | NULL | 操作工未记录：返回 null | T05 |
| DT-014 | mes_work_report | WR-0005 | qty_unit | unit_mixed | 件 | 与同单其他记录的 PCS 同义不同写法：归一为 PCS 并保留原值 | T05 |
| DT-015 | mes_work_report | WR-0044 | qty_unit | unit_mixed | 件 | 与同单其他记录的 PCS 同义不同写法：归一为 PCS 并保留原值 | T05 |
| DT-016 | mes_work_report | WR-0022 | good_qty+defect_qty | qty_sum_mismatch | good 595.0 + defect 3.0 ≠ report 600.0 | 良品与不良之和不等于报工数：进冲突清单，不自动补齐差额 | T06 |
| DT-017 | mes_defect_record | DF-0003 | disposition | status_pending | PENDING | 处置结论待定：原样返回 PENDING，不得推断为返工或报废 | T06 |
| DT-018 | mes_defect_record | DF-0011 | disposition | status_pending | PENDING | 处置结论待定：原样返回 PENDING，不得推断为返工或报废 | T06 |
| DT-019 | mes_defect_record | DF-0029 | disposition | status_pending | PENDING | 处置结论待定：原样返回 PENDING，不得推断为返工或报废 | T06 |
| DT-020 | mes_defect_record | DF-0040 | disposition | status_pending | PENDING | 处置结论待定：原样返回 PENDING，不得推断为返工或报废 | T06 |
| DT-021 | mes_defect_record | DF-0007 | batch_no | batch_format | 2026-1116-001 | 批次号格式与 B{YYYYMMDD}{seq} 不一致：归一失败则进冲突清单 | T06 |
| DT-022 | mes_defect_record | DF-0018 | batch_no | batch_format | LOT-26111801 | 另一种批次号写法：同上，不得猜测对应批次 | T06 |
| DT-023 | mes_defect_record | DF-0012 | inspection_no | missing_value | NULL | 未关联 QMS 检验单：返回 null 并标注该不良无检验结论可引用 | T06 |
| DT-024 | mes_defect_record | DF-0025 | inspection_no | missing_value | NULL | 未关联 QMS 检验单：返回 null 并标注该不良无检验结论可引用 | T06 |
| DT-025 | mes_defect_record | DF-0036 | inspection_no | missing_value | NULL | 未关联 QMS 检验单：返回 null 并标注该不良无检验结论可引用 | T06 |
| DT-026 | mes_defect_record | DF-0047 | inspection_no | missing_value | NULL | 未关联 QMS 检验单：返回 null 并标注该不良无检验结论可引用 | T06 |
| DT-027 | mes_defect_record | DF-0009 | defect_qty | missing_value | NULL | 不良数量缺失：返回 null，禁止补 0 | T06 |
| DT-028 | mes_work_order | WO-20261125-002 | material_code | dual_code | SA-1102A | 同一物料存在 SA-1102 与 SA-1102A 两个编码：进冲突清单交主数据映射，禁止任选其一 | T18 |

脏数据分七类，对应需求 8.3 的七种失真：空值、单位混用、中英混排、时区不一致、批次号格式不统一、结论待定、同一物料两个编码。**任何一条都不允许被静默补齐**——要么返回 `null` 并标注缺失，要么进冲突清单并列呈现。

## 7. 自测样例（D4/D5 可直接用）

```sql
-- 工单做到第几道工序（追溯主干）
SELECT w.work_order_no, w.status, s.step_no, s.operation_code, s.operation_name, r.report_time
  FROM mes_work_order w
  JOIN mes_routing_step s ON s.routing_id = w.routing_id
  LEFT JOIN mes_work_report r ON r.work_order_no = w.work_order_no AND r.step_no = s.step_no
 WHERE w.work_order_no = 'WO-20261118-002' ORDER BY s.step_no;

-- 不良汇总（含待定与缺失检验单）
SELECT work_order_no, COUNT(*) n, SUM(defect_qty) qty FROM mes_defect_record GROUP BY work_order_no;
```

建议自测工单：
- `WO-20261116-002` 走 V1 失效路线（版本冲突）
- `WO-20261125-002` 物料 SA-1102A 双编码（映射冲突）
- `WO-20261124-001` 单位千件（单位归一）
- `WO-20261126-001` 未开工（应返回 null 而非 0）

## 8. 重建与校验

```powershell
python "scripts\gen_mes_mock.py"
python "scripts\verify_mes_mock.py"
python "scripts\verify_mysql_import.py"  # 建临时库灌一遍再删
```

生成器是确定性的：不依赖随机数，重跑得到逐字节一致的 `.db`（SHA256 可对齐），便于回归比对。

## 9. 已知限制

- 工单号格式为 `WO-{YYYYMMDD}-{NNN}`。需求附录 A 的示例写作 `WO-20261118`，**必须换成完整单号**（如 `WO-20261118-002`）；工具不接受前缀、不接受日期片段、也不做物料名模糊匹配——按 D9 的 4.1 决策（2026-12-05）改为提供只读工具 `mes_list_work_orders`（按日期区间/物料/状态列出工单），由模型先列后取，而不是让它猜编号或让工具做模糊匹配。工具描述中已显式写明该约束。
- 本数据集只覆盖 MES 侧；ERP/WMS/QMS 的 Mock 分别在 T09/T11/T13 建，按第 5 节契约补齐。
- `plan_qty` 刻意用 300/600/900/1200 这类能被 2、3 整除的数，便于分批报工拆分；真实数据不会这么整齐。