# starPivot · WMS Mock 数据集（T11 交付）

WMS 源系统的独立 Mock 库，服务「批次追溯 → 库存可用量 → 齐套核查」这条演示主线（S1 / S3）。数据集覆盖批次主数据、批次库存、出入库履历、冻结记录、跨系统键与脏数据登记六张表，**不做库位作业、波次、盘点单据的完整建模**，够演示即可。

## 1. 数据源与文件

| 项 | 值 |
| --- | --- |
| 实例 | `127.0.0.1:3306`（MySQL 8.4.10） |
| 库名 | `starpivot_wms_mock`（utf8mb4 / utf8mb4_unicode_ci） |
| 只读账号 | `starpivot_mock_ro`（已授权 `starpivot_mes_mock`、`starpivot_erp_mock`、`starpivot_wms_mock` 的 SELECT；实测 SELECT 可用，`DELETE` 被拒 1142，跨库读取被拒） |
| 密码 | 不写入本文件；请通过环境变量 `STARPIVOT_MCP_DB_PASSWORD` 配置 |

| 文件 | 说明 |
| --- | --- |
| `schema.mysql.sql` | MySQL 8 建表 DDL；时间列用 `VARCHAR(32)` 存带时区 ISO8601，纯日期列用 `DATE`，数量用 `DECIMAL(18,3)` 并与 `qty_unit` 分列 |
| `seed.sql` | 全量种子（`DELETE` + `INSERT`），可重放到任意 MySQL 实例 |
| `mock_contract.md` | 本文件：口径、键契约、冻结与脏数据清单、孤儿判定、方程与自测 SQL |

## 2. 三条硬口径（与 MES / ERP Mock 一致）

1. **时间**：`biz_time` / `freeze_time` / `release_time` / `updated_at` 一律 `YYYY-MM-DDTHH:MM:SS+08:00`。裸时间只出现在已登记的脏数据里（WMS-D-017 / 018 / 019 / 020），工具必须标注 `inferred`，不得静默改写。纯日期列（`production_date` / `received_date` / `expiry_date`）用 `YYYY-MM-DD`。
2. **数量**：可用、冻结、在检三列均为 `DECIMAL(18,3)`，单位单列 `qty_unit`，不隐含在字段名里；`件` / `千件` / 中英混写只出现在登记的脏数据里。
3. **缺失**：一律 `NULL`，禁止 `0` 或空串顶替。`available_qty = NULL`（WMS-D-004）与 `operator_code = NULL`（WMS-D-006）都必须原样暴露为 `null`。

## 3. 六张表与一条主链

| 表 | 主键 | 职责 |
| --- | --- | --- |
| `wms_batch` | `batch_no` | 批次主数据：物料、供应商、生产/收货/有效期、检验单号与结论、来源单据 |
| `wms_batch_stock` | `stock_id` | 批次库存：仓库/库位、可用量、冻结量、在检量、库存状态、更新时间 |
| `wms_batch_history` | `record_id` | 出入库履历：单据类型与单号、方向、数量、业务时间、关联工单/订单、操作人 |
| `wms_freeze_record` | `freeze_no` | 冻结记录：原因、发起方、状态、解冻时间与原因、关联单据 |
| `wms_key_contract` | `key_type` + `key_value` | 交给下游补齐的键（本数据集只有 `inspection_iqc`） |
| `wms_dirty_log` | `dirty_id` | 脏数据登记：表/记录/字段/类型/原值/预期行为/处理任务 |

一条批次的完整链条是 `wms_batch` → `wms_batch_stock` → `wms_batch_history`；冻结是独立事实表，用 `batch_no` 关联。库存三量口径：**可用**（可分配）、**冻结**（不可用，须审批解冻）、**在检**（检验未出结论，不可用）。`available_qty + frozen_qty + in_inspection_qty` 即账面在库量，与履历净额的关系见第 9 节。

## 4. 表与行数

| 表 | 行数 | 说明 |
| --- | --- | --- |
| `wms_batch` | 60 | 批次主数据；按来源单据：期初结存 26、采购入库 18、生产入库 10、退货入库 6 |
| `wms_batch_stock` | 62 | 60 批各 1 行；另 2 行为登记的结构异常（WMS-S-9001 孤儿、WMS-S-9002 重复） |
| `wms_batch_history` | 200 | 出入库履历；122 个基础事件，其中 78 次按「一单拆两笔」确定性拆单 |
| `wms_freeze_record` | 10 | 冻结记录 |
| `wms_key_contract` | 30 | IQC 键，交 QMS / T13 补齐 |
| `wms_dirty_log` | 40 | 脏数据登记 |

业务记录基数 60 + 62 + 200 + 10 = **332**，脏数据 40 条，占比 **12.05%**（落在 10%–15%）。`wms_key_contract` 与 `wms_dirty_log` 是契约/登记表，不计入业务基数。

批次类型：RM 43 / SF 13 / FG 4。

| 检验结论 | 条数 | 备注 |
| --- | --- | --- |
| `PASS`（合格） | 30 |  |
| `NOT_INSPECTED`（未检验） | 22 |  |
| `PENDING`（待检） | 2 |  |
| `FAIL`（不合格） | 2 |  |
| `CONCESSION`（让步接收） | 2 |  |
| `待定` | 1 | WMS-D-021 登记 |
| NULL | 1 | WMS-D-008 登记 |

| 库存状态 | 条数 |
| --- | --- |
| `AVAILABLE` | 31 |
| `DEPLETED` | 20 |
| `FROZEN` | 5 |
| `PARTIAL_FROZEN` | 3 |
| `QC_HOLD` | 1 |
| `PARTIAL_QC_HOLD` | 1 |
| `待确认`（WMS-D-022） | 1 |

| 履历单据类型 | 笔数 | 数量合计 | 说明 |
| --- | --- | --- | --- |
| `OPENING_BALANCE` | 78 | 34132 | 期初结存 |
| `WO_ISSUE` | 58 | 30756 | 工单领料 |
| `PURCHASE_RECEIPT` | 48 | 15024 | 采购入库 |
| `PRODUCTION_RECEIPT` | 10 | 4800 | 生产入库 |
| `RETURN_IN` | 5 | 1300 | 退货入库 |
| `ADJUST` | 1 | 200 | 调整（WMS-D-039 越界） |
| 方向合计 | 200 | IN 55456 / OUT 30756 | IN 142 笔、OUT 58 笔 |

履历拆单口径：122 个基础事件中 78 次被拆成两笔，拆单不改总量，第二笔 `biz_time` 比首笔晚 45 分钟，备注含「分批到货/分批入库」（共 156 行带该备注）。这是为了把履历撑到 200 条确定性样本，真实单据应一单一笔。

## 5. 跨系统键契约

| 键类型 | 条数 | 固定方 | 本库落点 | 校验口径 |
| --- | --- | --- | --- | --- |
| `inspection_iqc` | 30 | QMS（T13 补齐） | `wms_key_contract.key_value` | 30 个 `IQC-2026-0001..0030`，30/30 被批次引用 |
| `batch`（MES 台账 18 个） | 18 | MES | `wms_batch.batch_no` | 18/18 存在；逐条可反查 MES 实际投料 |

`wms_key_contract` 只登记要交给 QMS 补结论的 30 个来料检验号，`key_type` 只有 `inspection_iqc` 一种，`owner_system = QMS`、`filled_by_task = T13`。MES 固定的 18 个批次号**不重复登记在这张表**，而是直接以主数据形式落在 `wms_batch`（MES 侧 `mock_key_contract` 的 `key_type = batch` 18 行为源），可这样反查：

```sql
SELECT b.batch_no, b.material_code, b.inspection_no, b.inspection_state
  FROM wms_batch b
 WHERE b.batch_no IN (SELECT DISTINCT batch_no FROM starpivot_mes_mock.mes_defect_record)
 ORDER BY b.batch_no;
```

18 个批次号（其中 `2026-1116-001`、`LOT-26111801` 为异形号，原样保留、不做归一化）：

| 批次号 | 物料 | 检验单号 | 检验结论 |
| --- | --- | --- | --- |
| 2026-1116-001 | RM-0010 | IQC-2026-0017 | PASS（合格） |
| B20261116002 | RM-0001 | IQC-2026-0001 | PASS（合格） |
| B20261116003 | RM-0031 | IQC-2026-0002 | PASS（合格） |
| B20261117001 | RM-0009 | IQC-2026-0003 | PASS（合格） |
| B20261117002 | RM-0008 | IQC-2026-0004 | PASS（合格） |
| B20261118001 | RM-0040 | IQC-2026-0005 | PASS（合格） |
| B20261118003 | RM-0036 | IQC-2026-0006 | PASS（合格） |
| B20261119002 | RM-0004 | IQC-2026-0007 | PASS（合格） |
| B20261119003 | RM-0019 | IQC-2026-0008 | PASS（合格） |
| B20261120001 | RM-0018 | IQC-2026-0009 | PASS（合格） |
| B20261120002 | RM-0022 | IQC-2026-0010 | PASS（合格） |
| B20261123001 | RM-0010 | IQC-2026-0011 | PASS（合格） |
| B20261123003 | RM-0003 | IQC-2026-0012 | PASS（合格） |
| B20261124002 | RM-0011 | IQC-2026-0013 | PASS（合格） |
| B20261124003 | RM-0037 | IQC-2026-0014 | PASS（合格） |
| B20261125001 | RM-0039 | IQC-2026-0015 | PASS（合格） |
| B20261125002 | RM-0007 | IQC-2026-0016 | CONCESSION（让步接收） |
| LOT-26111801 | RM-0005 | IQC-2026-0018 | PASS（合格） |

**孤儿数据判定（硬规则）**：

1. `wms_batch_stock.batch_no` 必须存在于 `wms_batch`（唯一例外 WMS-S-9001，WMS-D-032）；
2. `wms_batch_history.batch_no` 必须存在于 `wms_batch`（唯一例外 WMS-H-0174 指向 `B20261101999`，WMS-D-031）；
3. `inspection_no` 必须是 30 个契约号之一（唯一例外 `IQC-2026-0099`，WMS-D-033）；
4. 采购单号必须能在 ERP 查到（唯一例外 `PO-2026-0099`，WMS-D-034）；
5. `related_work_order_no` 必须能在 MES 查到（唯一例外 `WO-20261199-001`，WMS-D-035）；
6. `related_order_no` 必须能在 ERP 销售订单查到（唯一例外 `SO-2611-01`，WMS-D-036）；
7. 同一批次原则上一条库存（唯一例外 `B20261117005` 两条，WMS-D-040）。

跨系统口径差异（**不是脏数据**，需在回答中并列呈现，不得互相回填）：

- 采购收货只对 20 张 ERP 采购单中的 17 张建模：`PO-2026-0007` / `0009` / `0013` 的 WMS 收货量少于 ERP `received_qty`；`PO-2026-0014` / `0015` / `0016` 在 WMS 无收货记录（对应 `RM-0014`~`RM-0016` 不在任何 BOM 内）。
- 供应商为空的 18 条中，期初结存、生产入库、退货入库批次本来就没有供应商（业务正常）；唯一登记为空值的是采购批 `B20261120005`（WMS-D-002）。
- 批次 `B20261105004` 的 `in_inspection_qty = 100` 而检验结论为 `PASS`（WMS-D-030），工具应答时应标注矛盾，不得自行判断以哪边为准。

## 6. 冻结记录（10 条）

| 冻结单 | 批次 | 物料 | 原因 | 状态 | 冻结量 | 关联单据 | 备注 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| FZ-2026-0001 | B20261114001 | RM-0013 | 来料检验不合格，整批隔离待退货（IQC 结论 FAIL） | ACTIVE | 400 | IQC-2026-0022 | freeze_time 为裸时间（WMS-D-018） |
| FZ-2026-0002 | B20261120004 | RM-0035 | 来料检验不合格，整批隔离待退货（IQC 结论 FAIL） | ACTIVE | 600 | IQC-2026-0029 |  |
| FZ-2026-0003 | B20261108005 | SA-1104 | 客户投诉批次隔离（投诉单 CQ-2026-0007） | ACTIVE | 300 | CQ-2026-0007 | 可用 350 + 冻结 300（WMS-S-0012） |
| FZ-2026-0004 | B20261111004 | RM-0009 | Quality hold: dimensional out of tolerance, pending supplier 8D | ACTIVE | 200 | SCAR-2026-0005 | 原因英文（WMS-D-014） |
| FZ-2026-0005 | B20261118005 | FG-1201 | 客户退货待判定（退货单 RT-2026 系列） | ACTIVE | 60 | RT | 退货入库批（WMS-S-0035） |
| FZ-2026-0006 | B20261112001 | SA-1105 | Hold pending customer approval (ECN-2026-0031) | ACTIVE | 200 | ECN-2026-0031 | 原因英文（WMS-D-015） |
| FZ-2026-0007 | B20261117006 | RM-0017 | 呆滞超期复核中（库龄超过 180 天） | PENDING_REVIEW | 300 | IQC-2026-0023 | 待复核，不计入 ACTIVE |
| FZ-2026-0008 | B20261120006 | RM-0022 | 盘点差异待核实（盘点单 CK-2026-0012） | 待审 | 150 | CK-2026-0012 | 状态「待审」（WMS-D-023） |
| FZ-2026-0009 | B20261111003 | RM-0002 | 复检合格，解除冻结（原冻结原因：包装破损） | RELEASED | 0 | IQC-2026-0019 | 已解冻，冻结量归零 |
| FZ-2026-0010 | B20261108004 | RM-0005 | 供应商纠正措施未关闭（SCAR-2026-0008） | ACTIVE | 0 | SCAR-2026-0008 | 冻结单生效但库存冻结量为 0（WMS-D-029） |

状态分布：ACTIVE 7 / PENDING_REVIEW 1 / RELEASED 1 / 「待审」1（WMS-D-023 登记）。**10 条 `freeze_reason` 全部非空**（D11 当日必达项）。冻结单本身不含物料与数量列，物料需 join `wms_batch`，冻结量取 `wms_batch_stock.frozen_qty` 按批次汇总；`RELEASED` 记录的冻结量已归零，`FZ-2026-0010` 为登记的「冻结生效但库存冻结量为 0」（WMS-D-029）。

## 7. 脏数据清单（40 条，每条含预期行为）

| ID | 表 | 记录 | 字段 | 类型 | 原始值 | 预期行为 | 处理任务 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| WMS-D-001 | `wms_batch` | B20261111001 | `expiry_date` | 空值 | NULL | 有效期未维护：返回 null 并标注缺失，禁止按生产日期加固定月数推算 | T12 |
| WMS-D-002 | `wms_batch` | B20261120005 | `supplier_code` | 空值 | NULL | 供应商未维护：返回 null 并标注缺失，禁止取任一供应商兜底 | T12 |
| WMS-D-003 | `wms_batch` | B20261117005 | `production_date` | 空值 | NULL | 生产日期未维护：返回 null；不得用收货日期代替生产日期 | T12 |
| WMS-D-004 | `wms_batch_stock` | B20261108003 | `available_qty` | 空值 | NULL | 可用量待盘点确认：返回 null 且不得按在库减冻结推算 | T12 |
| WMS-D-005 | `wms_batch_stock` | B20261114004 | `location_code` | 空值 | NULL | 库位未维护（待上架）：返回 null 并标注，禁止用仓库编码代替库位 | T12 |
| WMS-D-006 | `wms_batch_history` | WMS-H-0004 | `operator_code` | 空值 | NULL | 操作人未记录：返回 null，不得按单据统计默认操作人 | T12 |
| WMS-D-007 | `wms_batch_history` | WMS-H-0152 | `biz_time` | 空值 | NULL | 业务时间缺失：返回 null 并标注，禁止用相邻单据时间推算 | T12 |
| WMS-D-008 | `wms_batch` | B20261120006 | `inspection_state` | 空值 | NULL | 检验状态缺失：返回 null；冻结标志与冻结原因仍须如实返回 | T13 |
| WMS-D-009 | `wms_batch_stock` | B20261111003 | `qty_unit` | 单位混用 | 件 | 单位写作「件」而同物料其他记录用 KG：归一失败进冲突清单，不得按 1:1 换算数量 | T18 |
| WMS-D-010 | `wms_batch_history` | WMS-H-0015 | `qty_unit` | 单位混用 | KG | 履历单位与批次单位不一致：原样返回并标注，统计时按批次单位归一 | T12 |
| WMS-D-011 | `wms_batch_stock` | B20261110001 | `qty_unit` | 单位混用 | PCS | 半成品单位应为 SET 却登记 PCS：归一失败进冲突清单，不得与 SET 混算齐套 | T18 |
| WMS-D-012 | `wms_batch_history` | WMS-H-0138 | `qty_unit` | 单位混用 | 千件 | 入库单位写作「千件」而同批为 PCS：数量按 1 千件=1000 PCS 归一后再与库存核对，原值保留 | T12 |
| WMS-D-013 | `wms_batch_stock` | B20261119003 | `qty_unit` | 单位混用 | 米 | 单位写作「米」而主数据用 M：视为同一单位，原样返回并标注 | T12 |
| WMS-D-014 | `wms_freeze_record` | FZ-2026-0004 | `freeze_reason` | 中英混排 | Quality hold: dimensional out of tolerance, pending supplier 8D | 冻结原因只有英文：原样返回，不得机器翻译；下游展示需保留原文 | T12 |
| WMS-D-015 | `wms_freeze_record` | FZ-2026-0006 | `freeze_reason` | 中英混排 | Hold pending customer approval (ECN-2026-0031) | 冻结原因只有英文：原样返回并标注缺失中文描述 | T12 |
| WMS-D-016 | `wms_batch` | B20261105005 | `remark` | 中英混排 | 来料批次；pending QA review | 备注中英混排：原样返回，不得改写或翻译 | T12 |
| WMS-D-017 | `wms_batch_history` | WMS-H-0144 | `biz_time` | 时区裸时间 | 2026-11-20 08:00:00 | 业务时间不带时区：按工厂默认 +08:00 归一并在响应标注 inferred，不得静默改写 | T12 |
| WMS-D-018 | `wms_freeze_record` | FZ-2026-0001 | `freeze_time` | 时区裸时间 | 2026-11-17 09:11:00 | 冻结时间不带时区：按工厂默认 +08:00 归一并标注 inferred | T12 |
| WMS-D-019 | `wms_batch_history` | WMS-H-0175 | `biz_time` | 时区裸时间 | 2026-11-23T07:40:00 | 业务时间缺时区后缀：按 +08:00 归一并标注 inferred | T12 |
| WMS-D-020 | `wms_batch_stock` | B20261117006 | `updated_at` | 时区裸时间 | 2026-11-17 08:00:00 | 库存更新时间不带时区：按 +08:00 归一，不得据此判断库龄 | T12 |
| WMS-D-021 | `wms_batch` | B20261111004 | `inspection_state` | 状态待定 | 待定 | 检验状态写作「待定」：归一为 PENDING 并保留原值，不得推断为 PASS | T13 |
| WMS-D-022 | `wms_batch_stock` | B20261120006 | `stock_status` | 状态待定 | 待确认 | 库存状态待确认：原样返回并标注，不得按数量是否为零推断 | T12 |
| WMS-D-023 | `wms_freeze_record` | FZ-2026-0008 | `freeze_status` | 状态待定 | 待审 | 冻结状态写作「待审」：归一为 PENDING_REVIEW，冻结标志仍按有效处理 | T12 |
| WMS-D-024 | `wms_batch` | 2026-1116-001 | `batch_no` | 批次号格式 | 2026-1116-001 | 批次号不符合 B{YYYYMMDD}{seq}：原样保留进冲突清单，禁止猜测归一为新批次号 | T18 |
| WMS-D-025 | `wms_batch` | LOT-26111801 | `batch_no` | 批次号格式 | LOT-26111801 | 批次号使用另一种写法：不得猜测对应批次，原样返回并交冲突清单 | T18 |
| WMS-D-026 | `wms_batch` | B20261126001 | `material_code` | 双编码 | SA-1102A | 同一物料存在 SA-1102 与 SA-1102A 两个编码：进冲突清单交主数据映射，禁止任选其一 | T18 |
| WMS-D-027 | `wms_batch_stock` | B20261114002 | `available_qty` | 数量不平 | 账面可用 550.000 与出入库汇总不符 | 可用量与出入库履历汇总不一致：以履历为准并进冲突清单，不得直接采信库存表 | T12 |
| WMS-D-028 | `wms_batch_history` | WMS-H-0062 | `qty` | 数量不平 | 3808.000 | 领料量大于入库量（超发 100）：进冲突清单，不得反推补一笔入库 | T12 |
| WMS-D-029 | `wms_batch_stock` | B20261108004 | `frozen_qty` | 数量不平 | 0.000 | 冻结记录有效但库存冻结量为 0：以冻结记录为准，矛盾进冲突清单 | T12 |
| WMS-D-030 | `wms_batch_stock` | B20261105004 | `in_inspection_qty` | 数量不平 | 100.000 | 检验结论为 PASS 却有在检数量：矛盾进冲突清单，可用量不得据此扣减 | T13 |
| WMS-D-031 | `wms_batch_history` | WMS-H-0174 | `batch_no` | 引用断裂 | B20261101999 | 履历指向不存在的批次：孤儿记录进冲突清单，不得为其补建批次 | T18 |
| WMS-D-032 | `wms_batch_stock` | WMS-S-9001 | `batch_no` | 引用断裂 | B20261101999 | 库存指向不存在的批次：孤儿库存不进可用量汇总，进冲突清单 | T18 |
| WMS-D-033 | `wms_batch` | B20261117004 | `inspection_no` | 引用断裂 | IQC-2026-0099 | 检验单号不在 key_contract 的 30 个 IQC 号内：禁止按序号猜测，进冲突清单交 T13 核对 | T13 |
| WMS-D-034 | `wms_batch` | B20261105005 | `source_doc_no` | 引用断裂 | PO-2026-0099 | 来源单据号在 ERP 不存在：溯源返回 null 并标注，不得伪造采购订单 | T18 |
| WMS-D-035 | `wms_batch_history` | WMS-H-0127 | `related_work_order_no` | 引用断裂 | WO-20261199-001 | 关联工单在 MES 不存在：关联字段返回 null 并标注缺失，不得截断成相近工单 | T18 |
| WMS-D-036 | `wms_batch_history` | WMS-H-0082 | `related_order_no` | 引用断裂 | SO-2611-01 | 关联订单不符合 ERP 单号格式且不存在：返回 null 并标注，不得猜测为 SO-2026-0110 | T18 |
| WMS-D-037 | `wms_batch` | B20261114004 | `production_date` | 日期倒置 | 2026-11-15 | 生产日期晚于收货日期：不修正数据，返回两个原值并标注异常 | T12 |
| WMS-D-038 | `wms_batch_history` | WMS-H-0063 | `biz_time` | 时间倒置 | 2026-11-14T07:40:00+08:00 | 出库时间早于同批入库时间：不自动改序，时间线异常进冲突清单 | T12 |
| WMS-D-039 | `wms_batch_history` | WMS-H-0032 | `doc_type` | 枚举越界 | ADJUST | 单据类型不在枚举内：返回原文并标注非法值，禁止映射为 RETURN_IN | T12 |
| WMS-D-040 | `wms_batch_stock` | B20261117005（两条库存记录） | `location_code` | 重复记录 | 同一批次存在两条库存记录 | 同批次多库位库存：按库位分条返回，禁止合并成一条后取最大值 | T12 |

| 类型 | 编码 | 条数 |
| --- | --- | --- |
| 批次号格式 | `batch_format` | 2 |
| 日期倒置 | `date_inversion` | 1 |
| 双编码 | `dual_code` | 1 |
| 重复记录 | `duplicate_record` | 1 |
| 枚举越界 | `invalid_enum` | 1 |
| 空值 | `missing_value` | 8 |
| 引用断裂 | `orphan_reference` | 6 |
| 数量不平 | `qty_mismatch` | 4 |
| 状态待定 | `status_doubtful` | 3 |
| 时间倒置 | `time_inversion` | 1 |
| 时区裸时间 | `timezone_naive` | 4 |
| 单位混用 | `unit_mixed` | 5 |
| 中英混排 | `zh_en_mixed` | 3 |

处理任务分布：T12 26 条、T13 4 条、T18 10 条。**任何一条都不允许被静默补齐**：要么返回 `null` 并标注缺失，要么进冲突清单并列呈现。

## 8. 孤儿与结构异常判定

以下 9 类异常都逐条登记在 `wms_dirty_log`，校验器按登记回查，不允许「修数据」了事：

1. 孤儿批次 `B20261101999`：`wms_batch` 无主数据，但履历 WMS-H-0174 以它出库 300（WMS-D-031），库存 WMS-S-9001 以它挂 1800 可用（WMS-D-032）。该批号无物料、无检验结论，任何汇总都应剔除或进冲突清单。
2. 重复库存 WMS-S-9002：与 WMS-S-0031 同属 `B20261117005`，各挂 1800（WMS-D-040），使该批账面翻倍为 3600；剔除 WMS-S-9002 后该批方程平衡，齐套汇总必须去重。
3. 越界检验号 `IQC-2026-0099`：挂在 `B20261117004`（结论 PASS），不属于 30 个契约号（WMS-D-033）。
4. 孤儿采购单 `PO-2026-0099`：`B20261105005.source_doc_no`，ERP 无此单（WMS-D-034）。
5. 孤儿工单 `WO-20261199-001`：WMS-H-0127 的 `related_work_order_no`，MES 无此工单（WMS-D-035）。
6. 孤儿销售订单 `SO-2611-01`：WMS-H-0082 的 `related_order_no`，格式与存在性都不符（WMS-D-036）。
7. 日期倒置 `B20261114004`：`production_date = 2026-11-15` 晚于 `received_date = 2026-11-14`（WMS-D-037）。
8. 时间倒置 `WMS-H-0063`：`B20261116003` 的出库时间 2026-11-14T07:40:00+08:00 早于同批首笔入库 2026-11-14T08:00:00+08:00（WMS-D-038）。
9. 枚举越界 `WMS-H-0032`：`doc_type = ADJUST`，不属于约定的六种单据类型（WMS-D-039）。

工具的判定顺序建议：先按第 5 节硬规则查引用是否断裂，再看第 8 节登记清单是否命中，最后才做业务汇总；命中登记异常时返回冲突说明，而不是丢数据或改数据。

## 9. 出入库方程与自测 SQL

**方程**：每批 ΣIN − ΣOUT = `available_qty + frozen_qty + in_inspection_qty`。60 批中 53 批严格成立，6 批为登记例外（见下表），1 批（`B20261117005`）在剔除重复库存行 WMS-S-9002 后成立。

| 批次 | 登记 | 履历净额 | 库存合计 | 差额 | 成因 |
| --- | --- | --- | --- | --- | --- |
| `B20261105004` | WMS-D-030 | 600 | 700 | +100 | 在检 100 但结论 PASS，在检量无检验依据（WMS-D-030） |
| `B20261108003` | WMS-D-004 | 1100 | 0 | -1100 | `available_qty` 为 NULL，库存量缺失（WMS-D-004） |
| `B20261108004` | WMS-D-029 | 500 | 0 | -500 | 冻结单生效但库存冻结量为 0（WMS-D-029） |
| `B20261114002` | WMS-D-027 | 500 | 550 | +50 | 可用量记为 550，比履历结余多 50（WMS-D-027） |
| `B20261116002` | WMS-D-028 | -100 | 0 | +100 | 出库 3808 超发 100，履历净额为 −100（WMS-D-028） |
| `B20261117007` | WMS-D-031 | 600 | 300 | -300 | 该批 300 领料履历被改挂孤儿批号，履历少 300（WMS-D-031） |
| `B20261101999`（孤儿） | WMS-D-031 / 032 | −300 | 1800 | — | 无主数据，履历只出无入；库存行见第 8 节 |

自测 SQL：

```sql
-- 1) 单批全链：批次 → 库存 → 履历（B20261114003 为 RM-0004 的部分在检批）
SELECT b.batch_no, b.material_code, b.inspection_no, b.inspection_state,
       s.stock_id, s.location_code, s.available_qty, s.frozen_qty, s.in_inspection_qty, s.stock_status,
       h.record_id, h.doc_type, h.direction, h.qty, h.biz_time
  FROM wms_batch b
  LEFT JOIN wms_batch_stock   s ON s.batch_no = b.batch_no
  LEFT JOIN wms_batch_history h ON h.batch_no = b.batch_no
 WHERE b.batch_no = 'B20261114003'
 ORDER BY h.biz_time, h.record_id;

-- 2) 逐批方程：只应返回登记例外
SELECT b.batch_no, f.net AS history_net, s.total AS stock_total
  FROM wms_batch b
  LEFT JOIN (SELECT batch_no, SUM(CASE WHEN direction = 'IN' THEN qty ELSE -qty END) net
               FROM wms_batch_history GROUP BY batch_no) f ON f.batch_no = b.batch_no
  LEFT JOIN (SELECT batch_no, SUM(available_qty + frozen_qty + in_inspection_qty) total
               FROM wms_batch_stock
              WHERE stock_id NOT IN ('WMS-S-9001', 'WMS-S-9002')
              GROUP BY batch_no) s ON s.batch_no = b.batch_no
 WHERE f.net <> s.total;

-- 3) 齐套核查：按物料汇总可用/冻结/在检（剔除登记的两条异常库存行）
SELECT b.material_code,
       SUM(s.available_qty)     AS available_qty,
       SUM(s.frozen_qty)        AS frozen_qty,
       SUM(s.in_inspection_qty) AS in_inspection_qty
  FROM wms_batch_stock s
  JOIN wms_batch b ON b.batch_no = s.batch_no
 WHERE s.stock_id NOT IN ('WMS-S-9001', 'WMS-S-9002')
   AND b.material_code IN ('SA-1101', 'SA-1104', 'RM-0004', 'RM-0006', 'RM-0030')
 GROUP BY b.material_code
 ORDER BY b.material_code;

-- 4) 冻结影响面：仍生效的冻结单与对应库存
SELECT f.freeze_no, f.batch_no, b.material_code, f.freeze_status, f.freeze_reason,
       s.available_qty, s.frozen_qty
  FROM wms_freeze_record f
  JOIN wms_batch b ON b.batch_no = f.batch_no
  LEFT JOIN wms_batch_stock s ON s.batch_no = f.batch_no
 WHERE f.freeze_status <> 'RELEASED'
 ORDER BY f.freeze_no;

-- 5) 结构异常自查：孤儿库存、孤儿履历、重复库存、越界检验号
SELECT 'orphan_stock' AS issue, s.stock_id AS hit FROM wms_batch_stock s
  LEFT JOIN wms_batch b ON b.batch_no = s.batch_no WHERE b.batch_no IS NULL
UNION ALL
SELECT 'orphan_history', h.record_id FROM wms_batch_history h
  LEFT JOIN wms_batch b ON b.batch_no = h.batch_no WHERE b.batch_no IS NULL
UNION ALL
SELECT 'dup_stock', batch_no FROM wms_batch_stock GROUP BY batch_no HAVING COUNT(*) > 1
UNION ALL
SELECT 'iqc_out_of_contract', inspection_no FROM wms_batch
 WHERE inspection_no IS NOT NULL
   AND inspection_no NOT IN (SELECT key_value FROM wms_key_contract);
```

预期结果：第 2 条恰好返回 6 行登记例外（已排除两条异常库存行与孤儿批号）；第 5 条分别命中 `WMS-S-9001`、`WMS-H-0174`、`B20261117005`、`IQC-2026-0099`。

**旗舰样本：`WO-20261126-001`（FG-1202 600 PCS，MES RELEASED 未开工）**

BOM 取 ERP `FG-1202` 的 ACTIVE 版本，子件单耗与 1% 损耗口径（`RM-0006` 的 `scrap_rate = 1.000`）如下：

| 子件 | 单位 | 单耗 | 600 PCS 需求 | 可用 | 冻结 | 在检 | 结论 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| SA-1101 | PCS | 1 | 600 | 620 | 0 | 0 | 齐 |
| SA-1104 | SET | 2 | 1200 | 600 | 300 | 0 | 缺 600（冻结 300，FZ-2026-0003） |
| RM-0004 | PCS | 4 | 2400 | 1600 | 0 | 800 | 缺 800（在检 800，WMS-S-0021） |
| RM-0006 | PCS | 3 | 1818（含 1% 损耗） | 3600 | 0 | 0 | 齐（账面 5400 含 `WMS-S-9002` 重复行 1800，去重后 3600） |
| RM-0030 | PCS | 1 | 600 | 1200 | 0 | 100 | 齐（另有 100 在检，系 `WMS-D-030` 登记的口径矛盾） |

结论：**齐套不成立，恰好 2 项缺料**——`SA-1104` 缺 600（在库 900 中 300 被冻结，可用 600，需求 1200），`RM-0004` 缺 800（库存 2400 中 800 在检，可用 1600，需求 2400）；其余三项齐套。这条样本同时演示「冻结」与「在检」两类缺料，回答必须落到「哪两个子件、各缺多少、为什么缺」，不能只说一句「缺料」。

> **口径修正（2026-12-07，D15/T15 实测）**：上表 SA-1104 的「可用 600」是把 `350 SET`（WMS-S-0012）与 `250 PCS`（WMS-S-0013）两条库存行直接相加得到的伪合计。按「不跨单位相加」口径（WMS-D-011：半成品单位应为 SET 却登记 PCS，T18 确认前不得与 SET 混算齐套），严格值是**可用 350 SET、缺 850 SET**；「可用 600 / 缺 600」只在确认这 250 PCS 实为 250 SET 后才成立。两种口径都必须说明前提，不能只报一个数。口径全文见 `文档/AI文档/starPivot齐套口径说明_V1.0.md`。

## 10. 重建与校验

```powershell
python "scripts\gen_wms_mock.py"
python "scripts\verify_wms_mock.py"
python "scripts\grant_mock_ro.py"   # 只读账号，幂等
```

生成器确定性：不依赖随机数，`DROP` + `CREATE` 后全量灌数，`--no-apply` 只出 SQL、不落库。WMS 数据独立生成，但校验要跨读 MES（18 个批次与工单投料）、ERP（物料/供应商/采购单/销售订单/BOM）与 MES 键契约，所以 **MES、ERP 必须先就绪**。`verify_wms_mock.py` 共 9 组 64 项检查（规模、脏数据逐条回查、冻结、方程与时间、18 个 MES 批次、ERP 引用、IQC 键契约、时间与缺失口径、齐套旗舰），退出码 0 即通过。

## 11. 已知限制

- 18 个 MES 批次号不落在 `wms_key_contract`：该表只承接 QMS 待补的 IQC 键，批次键以 `wms_batch` 主数据是否存在为准，避免同一键在两处登记、两处漂移。
- WMS 采购收货只对 17/20 张 ERP 采购单建模（见第 5 节），缺口是数据集范围口径，不是脏数据，也不是收货做错。
- 库存一笔/批为常态，仅 WMS-S-9002 是登记的重复行；真实 WMS 中同一批次可按库位/状态拆多行，本数据集未建模。
- 履历 200 条由 122 个基础事件拆单凑齐（78 次），拆单不改总量、第二笔 +45 分钟、备注注明分批；真实单据粒度应一单一笔。
- 没有库位作业、波次、盘点单、序列号/条码表；盘点只以「差异冻结」的形式出现在 `wms_freeze_record`。
- 数量单位不做换算：`千件`（WMS-D-012）只作为脏数据原样保留，工具不得静默换算成 PCS。
- 40 条脏数据不做修正，按 `handling_task` 交 T12（26 条）、T13（4 条）、T18（10 条）。
