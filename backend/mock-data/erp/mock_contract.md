# starPivot · ERP Mock 数据集（T09 交付）

由 `scripts/gen_erp_mock.py` 确定性生成并直接重建 MySQL 库，`scripts/verify_erp_mock.py` 独立校验（含与 MES Mock 的跨系统核对）。

## 1. 数据源与文件

**主数据源是一台真实 MySQL 8 实例里的独立库，不是文件数据库。** ERP-MCP 用连接串直连该库查询，Mock 模式与后续真实 ERP 接入走同一套 SQL 通路，切换时只改连接配置。

| 项 | 值 |
| --- | --- |
| 实例 | `127.0.0.1:3306`（MySQL 8.4.10） |
| 库名 | `starpivot_erp_mock`（utf8mb4 / utf8mb4_unicode_ci） |
| 只读账号 | `starpivot_mock_ro`（仅 `starpivot_mes_mock`、`starpivot_erp_mock` 的 SELECT，实测写入与跨库读取均被拒 1142） |
| 密码 | 不写入本文件；请通过环境变量 `STARPIVOT_MCP_DB_PASSWORD` 配置 |

| 文件 | 说明 |
| --- | --- |
| `schema.mysql.sql` | MySQL 8 建表 DDL（主键列宽固定，数量/金额/单价用 DECIMAL，时间用带时区 ISO8601 字符串） |
| `seed.sql` | 全量种子（`DELETE` + `INSERT`），可重放到任意 MySQL 实例 |
| `mock_contract.md` | 本文件：口径、契约、脏数据清单、孤儿数据判定规则 |

重建方式：`python scripts/gen_erp_mock.py` 会 **DROP + CREATE + 全量灌数**，一次跑完即对齐；只想产出 SQL 文件加 `--no-apply`。
生成器会先读 `starpivot_mes_mock.mes_work_order` 的 20 张工单（`so_no`、物料、数量、状态），再派生销售订单——**ERP 的 20 张销售订单不是另写一份，而是与 MES 契约同源**，这是 D9 验收「每张工单都能反查到销售订单与物料」的落库方式。

业务记录合计 **208** 条，脏数据 **26** 条（**12.50%**，落在需求 10%–15% 区间）。

| 表 | 行数 | 对应需求规模 |
| --- | --- | --- |
| erp_customer | 8 | （无硬指标） |
| erp_supplier | 8 | （无硬指标） |
| erp_material | 50 | 物料主数据 50 |
| erp_bom | 11 | BOM 10 套（10 个父项）+ SA-1102 的历史版本 V1 |
| erp_bom_item | 51 | （BOM 明细，无硬指标） |
| erp_sales_order | 20 | 需求建议 10 张；按 MES 契约的 20 张工单一一对应取 20 张（见第 6 节） |
| erp_sales_order_line | 20 | 一单一行的简化结构 |
| erp_purchase_order | 20 | 采购订单 20 |
| erp_purchase_order_line | 20 | 一单一行的简化结构 |
| erp_dirty_log | 26 | 脏数据登记 |

## 2. 三条硬口径（与 MES Mock 完全一致）

1. **时间**：一律 `YYYY-MM-DDTHH:MM:SS+08:00`。裸时间只出现在已登记的脏数据里，工具必须显式标注 `inferred`，不得静默改写。
2. **数量/金额**：数值与单位分列，单位不隐含在字段名里；`order_qty`、`received_qty`、`in_transit_qty` 均配 `qty_unit`；金额与单价用 DECIMAL。
3. **缺失**：一律 `NULL`，禁止用 `0` 或空串代替；工具返回时必须把缺失字段显式暴露为 `null`，不得补默认值。

## 3. 物料编码主线（全局主键）

`erp_material.material_code` 是四个系统共用主数据的主键。共 50 条：

| 分组 | 编码 | 类型 | 说明 |
| --- | --- | --- | --- |
| MES 引用 | `SA-1101`…`SA-1106`、`FG-1201`…`FG-1203` | SF / FG | 与 MES 工单、工艺路线引用的编码逐字一致；名称/规格/默认供应商以 ERP 为准 |
| MES 引用（双编码） | `SA-1102A` | SF | 与 `SA-1102` 同物料的第二个编码，`remark` 注明「待 T18 主数据映射确认唯一编码」，**不得任选其一** |
| 采购件 | `RM-0001`…`RM-0040` | RM | BOM 子件与采购订单使用；单位含 PCS / KG / M / L |

关键映射（MES 只持编码，名称/规格/单位由 ERP 补）：

| 物料 | ERP 名称 | 规格 | 单位 | 类型 |
| --- | --- | --- | --- | --- |
| SA-1101 | 高压泵体 / HP Pump Housing | *(DT-001 缺失)* | PCS | SF |
| SA-1102 | 喷油器总成 / Injector Assembly | INJ-2200 / 组件 | PCS | SF |
| SA-1102A | 喷油器总成 / Injector Assembly | INJ-2200 / 组件 | PCS | SF |
| SA-1103 | *(DT-002 仅中文「电磁阀组件」)* | SV-3300 / 组件 | PCS | SF |
| SA-1104 | 柱塞偶件 / Plunger Assembly | PL-4400 / 偶件 | SET | SF |
| SA-1105 | 共轨管 / Common Rail | CR-5500 / 无缝钢管 | PCS | SF |
| SA-1106 | *(DT-003 仅英文「EGR Valve Body」)* | EGR-6600 / 铸铝 | PCS | SF |
| FG-1201 | 电控喷油器 / Electronic Injector | EI-7200 / 总成 | PCS | FG |
| FG-1202 | 高压油泵 / High Pressure Pump | HPP-7300 / 总成 | PCS | FG |
| FG-1203 | SCR混合器 / SCR Mixer | SCR-7400 / 总成 | PCS | FG |

## 4. BOM（10 套 / 11 个版本）

| 父项 | 版本 | 生效 | 失效 | 状态 | 子件数 |
| --- | --- | --- | --- | --- | --- |
| FG-1201 | V1 | 2026-01-01 | — | ACTIVE | 5 |
| FG-1202 | V1 | 2026-01-01 | — | ACTIVE | 5 |
| FG-1203 | V1 | 2026-01-01 | — | ACTIVE | 5 |
| SA-1101 | V1 | 2026-01-01 | — | ACTIVE | 5 |
| **SA-1102** | **V1** | 2025-06-01 | **2026-09-30** | **OBSOLETE** | 5 |
| **SA-1102** | **V2** | **2026-10-01** | — | **ACTIVE** | 5 |
| SA-1102A | V1 | 2026-10-01 | — | ACTIVE | 5（与 SA-1102 同结构，待 T18） |
| SA-1103 | V1 | 2026-01-01 | — | ACTIVE | 4 |
| SA-1104 | V1 | 2026-02-01 | — | ACTIVE | 4 |
| SA-1105 | V1 | 2026-01-01 | — | ACTIVE | 4 |
| SA-1106 | V1 | 2026-04-01 | — | ACTIVE | 4 |

**SA-1102 是刻意保留的跨生效期版本对**：V1 用到 `RM-0031`，V2 把该子件换成 `RM-0040`。按生效日期取数必须得到不同结果：

- as-of `2026-09-15` → 只能取到 V1（OBSOLETE）
- as-of `2026-11-18` → 只能取到 V2（ACTIVE）

这是 T10「BOM 可按版本与生效日期返回」的直接验收样本。

## 5. 采购订单（20 张，单行）

全部 `RM-*` 采购件，`received_qty + in_transit_qty = order_qty` 除非登记为冲突（`PO-2026-0009` 少 100）。
状态取值：`OPEN` / `PARTIAL` / `RECEIVED` / `CANCELLED`，本次数据以 `PARTIAL` 为主，另有一条 `PENDING`（DT-020）。
`expected_arrival_date` 为预计到货日，未维护时为 `NULL`（DT-019）。

## 6. 销售订单（20 张，与 MES 工单一一对应）

工单 → 销售订单 → 物料的对照表（`SO-2026-0101`…`0120` 与 MES `mock_key_contract` 中 `filled_by_task=T09` 的 20 个 `sales_order` 键逐一对应）：

| 销售订单 | 客户 | 物料 | 数量 | 状态 | 交期 |
| --- | --- | --- | --- | --- | --- |
| SO-2026-0101 | C-1001 | SA-1101 | 600 PCS | CLOSED | 2026-11-23 |
| SO-2026-0102 | C-1002 | SA-1102 | 300 PCS | CLOSED | 2026-11-23 |
| SO-2026-0103 | C-1003 | FG-1201 | 600 PCS | CLOSED | *(DT-012 缺失)* |
| SO-2026-0104 | C-1004 | SA-1103 | 900 PCS | CLOSED | 2026-11-24 |
| SO-2026-0105 | C-1005 | SA-1104 | 300 SET | CLOSED | 2026-11-25 |
| SO-2026-0106 | C-1006 | SA-1102 | 600 PCS | CLOSED | 2026-11-25 |
| SO-2026-0107 | C-1007 | FG-1202 | 300 PCS | DELIVERED | 2026-11-26 |
| SO-2026-0108 | C-1008 | SA-1105 | 600 PCS | DELIVERED | 2026-11-26 |
| SO-2026-0109 | C-1001 | SA-1106 | 600 PCS | DELIVERED | *(DT-016 行交期缺失)* |
| SO-2026-0110 | C-1002 | FG-1203 | 300 PCS | DELIVERED | 2026-11-27 |
| SO-2026-0111 | C-1003 | SA-1101 | 600 PCS | *(DT-013 待复核)* | 2026-11-30 |
| SO-2026-0112 | C-1004 | SA-1102 | 900 PCS | IN_PRODUCTION | 2026-11-30 |
| SO-2026-0113 | C-1005 | FG-1201 | 1200 PCS | IN_PRODUCTION | 2026-12-01 |
| SO-2026-0114 | C-1006 | SA-1103 | 600 PCS | IN_PRODUCTION | 2026-12-01 |
| SO-2026-0115 | C-1007 | SA-1104 | 600 SET | IN_PRODUCTION | 2026-12-02 |
| SO-2026-0116 | C-1008 | SA-1102A | 300 PCS | IN_PRODUCTION | 2026-12-02 |
| SO-2026-0117 | C-1001 | FG-1202 | 600 PCS | CONFIRMED | 2026-12-03 |
| SO-2026-0118 | C-1002 | SA-1105 | 600 PCS | CONFIRMED | 2026-12-03 |
| SO-2026-0119 | C-1003 | SA-1106 | 300 PCS | CONFIRMED | 2026-12-04 |
| SO-2026-0120 | C-1004 | FG-1203 | 600 PCS | OPEN | 2026-12-04 |

状态口径：`OPEN`（已开单未确认）/ `CONFIRMED`（已确认）/ `IN_PRODUCTION`（生产中）/ `DELIVERED`（已交付）/ `CLOSED`（已关闭）。与 MES 工单状态的人工映射为 CREATED→OPEN、RELEASED→CONFIRMED、IN_PROGRESS→IN_PRODUCTION、FINISHED→DELIVERED、CLOSED→CLOSED；**这是演示数据的映射约定，不是源系统自动同步逻辑**。

## 7. 跨系统契约与「孤儿数据」判定口径

MES 的 `mock_key_contract` 已经先固定了键值；本数据集负责把 `filled_by_task=T09` 的两类键补齐：

| 键类型 | 条数 | ERP 落点 | 校验口径 |
| --- | --- | --- | --- |
| material | 10 | `erp_material.material_code` | 10/10 必须存在（含 `SA-1102A`） |
| sales_order | 20 | `erp_sales_order.so_no` + `erp_sales_order_line.material_code` | 20/20 必须存在，且行物料 = MES 工单物料 |

**孤儿数据判定（硬规则，全部由 `verify_erp_mock.py` 机器判定）**：

1. 任一 MES 工单的 `so_no` 在 `erp_sales_order` 中不存在 → 孤儿；
2. 任一销售订单行的 `material_code` 在 `erp_material` 中不存在 → 孤儿；
3. 任一 MES 工单的 `material_code` 在 `erp_material` 中不存在 → 孤儿；
4. 任一 BOM 的父项/子件、采购订单行物料、供应商、客户引用对不上 → 孤儿；
5. **不允许把孤儿引用登记进 `erp_dirty_log` 了事**——脏数据只允许落在非键字段；键与引用必须 100% 自洽。

跨系统口径差异（不是孤儿，已登记、需在回答中并列呈现）：

- `WO-20261117-001`：MES `plan_qty`/`qty_unit` 为 `NULL`，ERP 销售订单为 `600 PCS`。MES 侧是缺失，不得用 ERP 值回填 MES；工具应答时分别说明。
- `WO-20261124-001`：MES 计划量 `1.2 千件`，ERP 订单行 `1200 PCS`。归一后数量一致，但单位写法不同，必须标注原单位，不得静默换算。

## 8. 脏数据清单（26 条，每条含预期行为）

| ID | 表 | 记录 | 字段 | 类型 | 原始值 | 预期行为 | 处理任务 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| DT-001 | erp_material | SA-1101 | spec | missing_value | NULL | 规格未维护：返回 null 并标注缺失，禁止用名称或型号代替 | T10 |
| DT-002 | erp_material | SA-1103 | material_name | zh_en_mixed | 电磁阀组件 | 只有中文：原样返回并标注缺失英文名，不做机器翻译 | T10 |
| DT-003 | erp_material | SA-1106 | material_name | zh_en_mixed | EGR Valve Body | 只有英文：原样返回并标注缺失中文名 | T10 |
| DT-004 | erp_material | SA-1105 | default_supplier_code | missing_value | NULL | 默认供应商未维护：返回 null，禁止取任一供应商兜底 | T10 |
| DT-005 | erp_material | RM-0012 | unit | unit_mixed | 件 | 写作「件」而同物料其它记录用 PCS：归一为 PCS 并保留原值 | T10 |
| DT-006 | erp_material | RM-0024 | spec | missing_value | NULL | 规格未维护：返回 null | T10 |
| DT-007 | erp_material | SA-1102A | material_code | dual_code | SA-1102A | 同一物料两个编码：进冲突清单交主数据映射，禁止任选其一 | T18 |
| DT-008 | erp_material | RM-0033 | status | status_doubtful | PENDING | 状态待定：原样返回 PENDING，不得推断为 ACTIVE | T10 |
| DT-009 | erp_bom_item | BOM-FG-1201-V1/20 | qty_per | missing_value | NULL | BOM 用量未维护：返回 null，禁止补 1 或按金额推算 | T10 |
| DT-010 | erp_bom_item | BOM-FG-1202-V1/30 | scrap_rate | missing_value | NULL | 损耗率未维护：返回 null，禁止补 0 | T10 |
| DT-011 | erp_bom_item | BOM-SA-1103-V1/20 | qty_unit | unit_mixed | 件 | 子件单位写作「件」而同 BOM 用 PCS：归一为 PCS 并保留原值 | T10 |
| DT-012 | erp_sales_order | SO-2026-0103 | delivery_date | missing_value | NULL | 交期未维护：返回 null，禁止用下单日加固定天数推算 | T10 |
| DT-013 | erp_sales_order | SO-2026-0111 | status | status_doubtful | PENDING_REVIEW | 状态待复核：原样返回，不得映射为 CONFIRMED | T10 |
| DT-014 | erp_sales_order | SO-2026-0115 | order_date | timezone_naive | 2026-11-20 09:00:00 | 不带时区：按 +08:00 归一并标注 inferred，不得静默改写 | T10 |
| DT-015 | erp_sales_order | SO-2026-0117 | currency | currency_alias | RMB | 币种别名：视为与 CNY 同币种，原样返回并标注，不做汇率换算 | T10 |
| DT-016 | erp_sales_order_line | SO-2026-0109/1 | delivery_date | missing_value | NULL | 行交期未维护：返回 null，禁止继承订单头交期 | T10 |
| DT-017 | erp_sales_order_line | SO-2026-0113/1 | unit_price | missing_value | NULL | 行单价未维护：返回 null；金额属受限字段 | T26 |
| DT-018 | erp_sales_order | SO-2026-0107 | total_amount | missing_value | NULL | 订单金额未维护：返回 null；金额属受限字段 | T26 |
| DT-019 | erp_purchase_order | PO-2026-0004 | expected_arrival_date | missing_value | NULL | 预计到货未维护：返回 null，禁止用下单日推算 | T10 |
| DT-020 | erp_purchase_order | PO-2026-0013 | status | status_pending | PENDING | 采购单状态待定：原样返回，不得推断为 OPEN/PARTIAL | T10 |
| DT-021 | erp_purchase_order | PO-2026-0016 | order_date | timezone_naive | 2026-11-15 10:00:00 | 不带时区：按 +08:00 归一并标注 inferred | T10 |
| DT-022 | erp_purchase_order_line | PO-2026-0009/1 | received_qty+in_transit_qty | qty_sum_mismatch | 2750 + 2150 ≠ 5000 | 已收与在途之和 ≠ 订购量：进冲突清单，不自动补齐差额 | T10 |
| DT-023 | erp_purchase_order_line | PO-2026-0002/1 | qty_unit | unit_mixed | 件 | 行单位写作「件」而物料主数据用 KG：归一失败则进冲突清单，不得 1:1 换算 | T10 |
| DT-024 | erp_purchase_order_line | PO-2026-0019/1 | unit_price | missing_value | NULL | 行单价未维护：返回 null；金额属受限字段 | T26 |
| DT-025 | erp_customer | C-1005 | customer_name | zh_en_mixed | Wuhan Yangtze Auto Parts Co., Ltd. | 只有英文：原样返回并标注缺失中文名 | T10 |
| DT-026 | erp_supplier | S-07 | supplier_name | missing_value | NULL | 供应商名称未维护：返回 null，禁止用编码代替名称 | T10 |

脏数据分六类：空值、单位混用、中英混排、时区不一致、状态待定、双编码/币种别名。**任何一条都不允许被静默补齐**——要么返回 `null` 并标注缺失，要么进冲突清单并列呈现。

## 9. 自测样例（T10 的三个 P0 工具可直接用）

```sql
-- 1) 按销售订单号查头 + 行（erp.query_sales_order）
SELECT so.so_no, so.customer_code, so.order_date, so.delivery_date, so.status, so.currency, so.total_amount,
       l.line_no, l.material_code, l.order_qty, l.qty_unit, l.unit_price, l.line_amount
  FROM erp_sales_order so
  JOIN erp_sales_order_line l ON l.so_no = so.so_no
 WHERE so.so_no = 'SO-2026-0103';

-- 2) 按物料 + 生效日期查 BOM（erp.query_bom）：2026-09-15 只应命中 V1
SELECT b.bom_id, b.parent_material_code, b.version, b.effective_from, b.effective_to, b.status,
       i.item_no, i.component_code, i.qty_per, i.qty_unit, i.scrap_rate
  FROM erp_bom b
  JOIN erp_bom_item i ON i.bom_id = b.bom_id
 WHERE b.parent_material_code = 'SA-1102'
   AND b.effective_from <= '2026-09-15T23:59:59+08:00'
   AND (b.effective_to IS NULL OR b.effective_to >= '2026-09-15T00:00:00+08:00')
 ORDER BY b.version, i.item_no;

-- 3) 按物料查主数据（erp.query_material）
SELECT material_code, material_name, spec, unit, material_type, default_supplier_code, status
  FROM erp_material WHERE material_code = 'SA-1105';

-- 4) 按物料反查销售订单（erp.query_so_by_material，P2）
SELECT so.so_no, so.status, l.order_qty, l.qty_unit, so.delivery_date
  FROM erp_sales_order_line l JOIN erp_sales_order so ON so.so_no = l.so_no
 WHERE l.material_code = 'SA-1102';

-- 5) 采购在途（erp.query_purchase_order）
SELECT p.po_no, p.supplier_code, p.status, l.material_code, l.order_qty, l.received_qty,
       l.in_transit_qty, l.qty_unit, p.expected_arrival_date
  FROM erp_purchase_order p JOIN erp_purchase_order_line l ON l.po_no = p.po_no
 WHERE l.material_code = 'RM-0009';
```

建议自测样本：
- `SA-1102`：BOM 跨版本（V1/V2 生效期切换）
- `SA-1102A`：双编码冲突（DT-007，交 T18）
- `SO-2026-0103`：交期缺失（DT-012）+ MES 侧计划量缺失（跨系统口径差异）
- `PO-2026-0009`：已收 + 在途 ≠ 订购量（DT-022）
- `SA-1105`：默认供应商缺失（DT-004）

## 10. 重建与校验

```powershell
python "scripts\gen_erp_mock.py"
python "scripts\verify_erp_mock.py"
python "scripts\grant_mock_ro.py"   # 只读账号与写拒绝实测
```

生成器确定性：不依赖随机数；销售订单由 MES 库的 20 张工单派生，MES 库变化后重跑即可对齐。

## 11. 已知限制

- 销售订单取 20 张而非需求建议的 10 张：MES 契约把 20 张工单的 `so_no` 先固定成 `SO-2026-0101..0120`，一一对应才能满足 D9 验收「每张工单都能反查到销售订单」，故以契约为准。
- 销售/采购订单均为**一单一行**的简化结构；真实 ERP 的多行订单、分批交货、价格条件未建模，等 M2 后段需要时再扩。
- `total_amount` / `unit_price` 为金额类受限字段，当前只做数据层落库；按角色裁剪（FR-18/T26）由上层工具实现，不在 Mock 库内做列级权限。
- 物料 50 条中 40 条 `RM-*` 的具体名称/规格是为演示构造的，不代表任何真实供应商物料。
- `SA-1102A` 与 `SA-1102` 的合并方案未定（T18）；当前两条都保留，任何工具不得自动合并或择一。
