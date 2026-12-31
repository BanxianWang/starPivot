# starPivot · QMS Mock 数据契约

> 组件：**QMS Mock**（任务 T13 / D13）
> 目标库：`starpivot_qms_mock` @ 127.0.0.1:3306
> 生成脚本：[gen_qms_mock.py](../../../scripts/gen_qms_mock.py)（确定性生成，可反复重跑）
> 校验脚本：[verify_qms_mock.py](../../../scripts/verify_qms_mock.py)（独立只读交叉核对，**66 项全 PASS**）
> 只读账号：`starpivot_mock_ro`（密码不写入本文件；请通过环境变量 `STARPIVOT_MCP_DB_PASSWORD` 配置）
> 生成时间：2027-01-04（D13）

本文是 QMS-MCP（T14）与 FR-15 冲突用例的**唯一数据口径来源**。凡是本文没写的值，就是库里没有，不许猜。

---

## 1. 数据源与文件

| 文件 | 作用 | 说明 |
| --- | --- | --- |
| `qms/schema.mysql.sql` | 建库建表 | 19 条语句，含 DROP TABLE IF EXISTS，可重复执行 |
| `qms/seed.sql` | 灌数据 | 36 条语句，先 TRUNCATE 再 INSERT，可重复执行 |
| `qms/mock_contract.md` | 本文 | 契约与口径 |

生成器的数据来源是**已在库的三个 Mock 库**，不引入任何新造的独立事实：

| 来源 | 取什么 | 用途 |
| --- | --- | --- |
| `starpivot_mes_mock.mes_defect_record` | 50 条不良（DF 号、工单、工序、缺陷代码、数量、发现时间、批次、检验单号、处置、责任部门） | 制程不良 50 条 + 46 个 IPQC 检验单 |
| `starpivot_wms_mock.wms_batch` | 60 个批次上的 31 个 IQC 号、检验状态、物料、供应商、收货日期 | 30 个来料检验单（越界号不建单） |
| `starpivot_wms_mock.wms_batch_history` | 入库履历 `direction='IN'` 的 SUM(qty) | 来料批量 `lot_qty`（不能用库存反推：多数批次已出库为 0） |
| `starpivot_erp_mock.erp_material` / `erp_supplier` | 物料单位、供应商名称 | 单位列与供应商口径 |

> 为什么 `lot_qty` 必须取入库履历：`wms_batch_stock` 的 available+frozen+in_inspection 对 18 个批次已经是 0（料到齐后已投产），拿库存当来料批量会得到「批量 0 却抽样 3 件」这种自相矛盾的数据。

---

## 2. 三条硬口径

1. **时间一律 ISO8601 带 `+08:00`**，如 `2026-11-16T10:13:00+08:00`。全库只有 2 条登记在册的脏数据是裸时间（见 §7 QMS-D-002 / QMS-D-006），消费方遇到裸时间应标注 `inferred` 并按 +08:00 归一，**不得静默改写**原始值。
2. **数量与单位分列**：`lot_qty`+`qty_unit`、`defect_qty`+`qty_unit`。单位有 `PCS / KG / M / L / 件`，「件」与 PCS 属同义写法（来源见 ERP 单位混用 DT-005，处置在 T18）。
3. **缺失一律 NULL**，不补 0、不补空串、不补「未记录」「系统」这类占位值。全库无空串。

---

## 3. 表与主链

```
qms_inspection (76)  ──1:n──▶  qms_inspection_item (182)
     │  inspection_no (IQC-2026-00xx / QC-2026-00xx)
     │
     ├──▶ qms_ncr (20)  ──1:0..1──▶  qms_capa (10)
     │        source_type=IPQC 时 source_no=QC 号；=IQC 时 source_no=IQC 号
     │
qms_process_defect (50)  ── ncr_no 反查 ──▶ qms_ncr
     defect_id = DF-xxxx（与 MES 同号同工单同工序）
```

| 表 | 主键 | 语义 |
| --- | --- | --- |
| `qms_inspection` | `inspection_no` | 检验单主表。IQC=来料检验，IPQC=制程巡检。带 `judgment` 判定结论、`inspector` 检验员、`inspection_time` |
| `qms_inspection_item` | `item_id`（`{inspection_no}-{seq}`） | 检验项目明细。IQC 固定 3 项（外观/尺寸/材质证明），IPQC 固定 2 项（尺寸/外观） |
| `qms_process_defect` | `defect_id` | 制程不良，**镜像 MES `mes_defect_record`**，50 条同号 |
| `qms_ncr` | `ncr_no` | 不合格品单。关联检验单号、批次、工单、处置意见、状态、责任部门 |
| `qms_capa` | `capa_no` | 8D/CAPA 报告摘要。挂在 NCR 上，有状态与效果验证结论 |
| `qms_conflict_catalog` | `conflict_id` | **FR-15 冲突样本登记册**（本任务核心交付物，见 §6） |
| `qms_dirty_log` | `dirty_id` | 脏数据登记册，20 条，全部 `handling_task=T14` |
| `qms_key_contract` | (`key_type`,`key_value`) | 跨系统键契约，77 行 |

---

## 4. 表与行数

| 表 | 行数 | 备注 |
| --- | --- | --- |
| `qms_inspection` | **76** | 30 IQC + 46 IPQC |
| `qms_inspection_item` | **182** | 30×3 + 46×2，明细不计入业务基数 |
| `qms_process_defect` | **50** | 与 MES 同号 |
| `qms_ncr` | **20** | 16 张来自制程 + 4 张来自来料 |
| `qms_capa` | **10** | 8D 报告，T20 规模要求 10 份 |
| `qms_conflict_catalog` | **14** | FR-15 冲突样本 |
| `qms_dirty_log` | **20** | 脏数据登记 |
| `qms_key_contract` | **77** | 46 QC + 30 IQC + 1 越界号 |

**业务记录基数 = 76 + 50 + 20 + 10 = 156**（明细表 182 行不计入基数，理由同 WMS 契约：明细是主单的从属属性行）。
**脏数据占比 = 20 / 156 = 12.82%**，落在「四个系统各留 10%–15% 脏数据」的全局要求内。

### 4.1 检验结论分布（`qms_inspection.judgment`）

| 结论 | 合计 | 其中 IQC | 其中 IPQC |
| --- | --- | --- | --- |
| PASS | 24 | 24 | 0 |
| FAIL | 22 | 2 | 20 |
| CONCESSION | 15 | 2 | 13 |
| PENDING | 14 | 2 | 12 |
| 待定 | 1 | 0 | 1 |
| **合计** | **76** | **30** | **46** |

- IPQC 的判定由 MES 处置映射：`报废→FAIL`、`返工→FAIL`、`让步接收→CONCESSION`、`PENDING→PENDING`。
- 唯一例外 QC-2026-0029 判定写作「待定」（QMS-D-007），消费方须归一为 PENDING 并保留原值。

### 4.2 明细项结论分布（`qms_inspection_item.item_result`）

| 结论 | 行数 |
| --- | --- |
| PASS | 79 |
| FAIL | 70 |
| PENDING | 28 |
| NA | 4 |
| NG | 1 |

`NG` 是 QMS-D-010 登记的非标枚举（IQC-2026-0012-01），**不在** PASS/FAIL/PENDING/NA 四值内，必须原样返回并标注。

### 4.3 制程不良处置分布（`qms_process_defect.disposition`）

| 处置 | 行数 | 与 MES 的关系 |
| --- | --- | --- |
| 报废 | 12 | 一致 |
| 让步接收 | 12 | 一致（MES 13 条，其中 DF-0030 被改写为「特采」） |
| PENDING | 14 | 一致 |
| 返工 | 11 | 一致 |
| 特采 | 1 | **不一致样本** QMS-D-014 / DF-0030，非标枚举 |

### 4.4 不合格品单与 8D 状态

| 维度 | 分布 |
| --- | --- |
| NCR 状态 | CLOSED 11 / PENDING 4 / OPEN 5 |
| NCR 处置 | 报废 12 / 让步接收 5 / 退货 2 / 返工 1 |
| NCR 来源 | IPQC 16 / IQC 4 |
| 8D 状态 | CLOSED 6 / OPEN 4 |

---

## 5. 跨系统键契约

`qms_key_contract` 共 77 行，`owner_system` 是键的**产生方**，`filled_by_task` 是本库的填充任务。

| key_type | 行数 | present=1 | owner_system | 说明 |
| --- | --- | --- | --- | --- |
| `inspection_qc` | 46 | 46 | MES | 制程检验单号，来自 `mes_defect_record.inspection_no` |
| `inspection_iqc` | 31 | 30 | WMS | 来料检验单号，来自 `wms_batch.inspection_no` |
| **合计** | **77** | **76** | | |

### 5.1 孤儿判定硬规则

- `inspection_qc`：46 个 QC 号必须一一对应 MES 不良记录，**一条不多一条不少**。MES 侧 4 条不良（DF-0012/0025/0036/0047）的 `inspection_no` 为 NULL，已在 `mes_dirty_log` DT-023..026 登记、由 T06 承接，**QMS 不为其补建检验单**（FR-14 不编造）。
- `inspection_iqc`：30 个合法号（IQC-2026-0001..0030）+ 1 个越界号 IQC-2026-0099（`present=0`）。越界号来自 WMS 批次 B20261117004，QMS **不建单、不猜序号**，进 CFL-002。

### 5.2 跨系统口径差异（必须并列呈现，不得合并）

| 场景 | QMS | MES/WMS | 冲突样本 |
| --- | --- | --- | --- |
| 同批次来料 vs 制程 | 来料 PASS | 制程 FAIL（报废 2 PCS） | CFL-010 |
| 同号不良数量 | DF-0002 = 5.00 | MES DF-0002 = 3.00 | CFL-012 |
| 同源不良处置 | NCR-0003 = 返工 | MES DF-0010 = 让步接收 | CFL-011 |
| 检验单号共享 | 一号一单 | 一个 IQC 号被 2 个批次共用 | CFL-005..009 |
| 检验状态缺失 | 有单/无单 | 状态 NULL 或「待定」 | CFL-003/004 |
| 单号越界 | 无此单 | 引用了 IQC-2026-0099 | CFL-002 |
| 在检量 vs 结论 | IQC-0026 PASS | 在检量 100 | CFL-001 |

---

## 6. FR-15 冲突样本登记册（`qms_conflict_catalog`）

**这是 T13 当日必达的交付物**：14 条冲突样本全部登记在册，每条都写清了两侧来源、两个值、期望行为，以及一句**可直接拿去问的测试问句**（`test_case`），供 T14/FR-15 用例不加工地直接调用。

| ID | 类型 | 主体 | 字段 | A 侧值 | B 侧值 | 关联脏数据 |
| --- | --- | --- | --- | --- | --- | --- |
| CFL-001 | qty_vs_judgment | B20261105004 | in_inspection_qty | WMS 在检量 100 | QMS 判定 PASS | WMS-D-030 |
| CFL-002 | orphan_inspection | B20261117004 | inspection_no | WMS 引用 IQC-2026-0099 | QMS 无此单 | WMS-D-033 |
| CFL-003 | status_pending_no_record | B20261111004 | inspection_state | WMS 状态「待定」 | 无检验单号 | WMS-D-021 |
| CFL-004 | missing_state_no_record | B20261120006 | inspection_state | WMS 状态 NULL | 无检验单号 | WMS-D-008 |
| CFL-005 | iqc_no_shared | IQC-2026-0019 | batch_no | B20261105001 | B20261111003 | — |
| CFL-006 | iqc_no_shared | IQC-2026-0020 | batch_no | B20261108001 | B20261117005 | — |
| CFL-007 | iqc_no_shared | IQC-2026-0023 | batch_no | B20261117003 | B20261117006 | — |
| CFL-008 | iqc_no_shared | IQC-2026-0024 | batch_no | B20261105005 | B20261120003 | — |
| CFL-009 | iqc_no_shared | IQC-2026-0026 | batch_no | B20261105004 | B20261108002 | — |
| CFL-010 | scope_diff | WO-20261116-001 | judgment | 来料 PASS | 制程 FAIL | — |
| CFL-011 | disposition_mismatch | NCR-2026-0003 | disposition | MES 让步接收 | QMS 返工 | QMS-D-015 |
| CFL-012 | qty_mismatch | DF-0002 | defect_qty | MES 3.00 PCS | QMS 5.00 PCS | QMS-D-013 |
| CFL-013 | date_inversion | NCR-2026-0007 | closed_time | 创建 2026-11-17T13:07+08:00 | 关闭 2026-11-16T12:07+08:00 | QMS-D-016 |
| CFL-014 | status_conflict | NCR-2026-0005 | status | NCR OPEN | 8D CAPA-2026-0001 CLOSED | QMS-D-017 |

每行都带：

- `conflict_desc`：冲突是什么（一句人话）
- `fr15_expectation`：系统**应该怎么表现**（并列两值 + 标注来源 + 不做裁决）
- `test_case`：可直接问 Agent 的问句（如「不良 DF-0002 到底几件？MES 说 3 件，QMS 说 5 件，以哪个为准？」）
- `status` = `OPEN`，`registered_at` = `2027-01-04T09:00:00+08:00`

### 6.1 调用示例

```sql
-- 取全部待验冲突样本（T14 用例入口）
SELECT conflict_id, conflict_type, subject_key, source_a_system, source_a_value,
       source_b_system, source_b_value, test_case
FROM starpivot_qms_mock.qms_conflict_catalog
WHERE status = 'OPEN'
ORDER BY conflict_id;
```

```sql
-- 按主体反查：某个批次/工单/单据牵涉哪些冲突
SELECT * FROM starpivot_qms_mock.qms_conflict_catalog WHERE subject_key = 'B20261105004';
```

### 6.2 不合格品单全表（20 张）

| NCR | 来源 | 来源单号 | 批次 | 工单 | 处置 | 状态 | 责任部门 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| NCR-2026-0001 | IPQC | QC-2026-0002 | B20261116002 | WO-20261116-001 | 让步接收 | CLOSED | 工艺部 |
| NCR-2026-0002 | IPQC | QC-2026-0006 | B20261116003 | WO-20261116-002 | 让步接收 | CLOSED | 生产部 |
| NCR-2026-0003 | IPQC | QC-2026-0010 | B20261117001 | WO-20261117-001 | 返工 | PENDING | 质量部 |
| NCR-2026-0004 | IPQC | QC-2026-0014 | B20261117002 | WO-20261117-002 | 让步接收 | CLOSED | 工艺部 |
| NCR-2026-0005 | IPQC | QC-2026-0001 | B20261116002 | WO-20261116-001 | 报废 | OPEN | 质量部 |
| NCR-2026-0006 | IPQC | QC-2026-0005 | B20261116003 | WO-20261116-002 | 报废 | CLOSED | 工艺部 |
| NCR-2026-0007 | IPQC | QC-2026-0009 | B20261117001 | WO-20261117-001 | 报废 | CLOSED | 生产部 |
| NCR-2026-0008 | IPQC | QC-2026-0013 | B20261117002 | WO-20261117-002 | 报废 | PENDING | 质量部 |
| NCR-2026-0009 | IPQC | QC-2026-0017 | B20261118003 | WO-20261118-001 | 报废 | CLOSED | 工艺部 |
| NCR-2026-0010 | IPQC | QC-2026-0021 | B20261118001 | WO-20261118-002 | 报废 | CLOSED | 生产部 |
| NCR-2026-0011 | IPQC | *(NULL)* | B20261119002 | WO-20261119-001 | 报废 | OPEN | 质量部 |
| NCR-2026-0012 | IPQC | QC-2026-0033 | B20261120002 | WO-20261120-002 | 报废 | PENDING | 生产部 |
| NCR-2026-0013 | IPQC | QC-2026-0037 | B20261123003 | WO-20261123-001 | 报废 | CLOSED | 质量部 |
| NCR-2026-0014 | IPQC | QC-2026-0041 | B20261124002 | WO-20261124-001 | 报废 | CLOSED | 工艺部 |
| NCR-2026-0015 | IPQC | QC-2026-0045 | B20261124003 | WO-20261124-002 | 报废 | OPEN | 生产部 |
| NCR-2026-0016 | IPQC | QC-2026-0049 | B20261125002 | WO-20261125-002 | 报废 | PENDING | 质量部 |
| NCR-2026-0017 | IQC | IQC-2026-0022 | B20261114001 | — | 退货 | CLOSED | 供应链部 |
| NCR-2026-0018 | IQC | IQC-2026-0029 | B20261120004 | — | 退货 | OPEN | *(NULL)* |
| NCR-2026-0019 | IQC | IQC-2026-0016 | B20261125002 | — | 让步接收 | CLOSED | 供应链部 |
| NCR-2026-0020 | IQC | IQC-2026-0028 | B20261114002 | — | 让步接收 | OPEN | 供应链部 |

> NCR-2026-0011 的 `source_no` 为 NULL：它由一条没有检验单号的不良（DF-0025，MES DT-023..026 同源）开具。这是**如实缺失**，禁止按 DF 序号推单号补齐。

### 6.3 8D / CAPA 报告（10 份）

| CAPA | 挂靠 NCR | 状态 | 效果验证 |
| --- | --- | --- | --- |
| CAPA-2026-0001 | NCR-2026-0005 | CLOSED | 有效 |
| CAPA-2026-0002 | NCR-2026-0006 | CLOSED | 有效 |
| CAPA-2026-0003 | NCR-2026-0009 | CLOSED | 有效 |
| CAPA-2026-0004 | NCR-2026-0010 | OPEN | *(NULL)* |
| CAPA-2026-0005 | NCR-2026-0011 | OPEN | *(NULL)* |
| CAPA-2026-0006 | NCR-2026-0013 | CLOSED | 有效 |
| CAPA-2026-0007 | NCR-2026-0014 | OPEN | *(NULL)* |
| CAPA-2026-0008 | NCR-2026-0015 | OPEN | *(NULL)* |
| CAPA-2026-0009 | NCR-2026-0017 | CLOSED | 有效 |
| CAPA-2026-0010 | NCR-2026-0018 | CLOSED | 有效 |

---

## 7. 脏数据清单（20 条，`qms_dirty_log`）

**登记值与库内实际值逐条一致**（校验器 §7 逐条回查），不存在「登记表说有脏数据、库里却是干净值」的情况。全部 `handling_task = T14`。

| ID | 表 | 记录 | 字段 | 类型 | 库内原始值 | 预期行为 |
| --- | --- | --- | --- | --- | --- | --- |
| QMS-D-001 | qms_inspection | IQC-2026-0004 | inspector | missing_value | NULL | 返回 null 并标注缺失，不得填「未记录」「系统」等占位值 |
| QMS-D-002 | qms_inspection | IQC-2026-0010 | inspection_time | timezone_naive | `2026-11-11 09:20:00` | 无时区，按 +08:00 归一并在响应标注 inferred，不得静默改写原值 |
| QMS-D-003 | qms_inspection | IQC-2026-0015 | qty_unit | unit_mixed | `件` | 与 PCS 同义，归一为 PCS 并保留原值 |
| QMS-D-004 | qms_inspection | IQC-2026-0021 | sample_qty | missing_value | NULL | 返回 null，禁止补 0 或按批量推算 |
| QMS-D-005 | qms_inspection | QC-2026-0007 | remark | zh_en_mixed | `Dimension out of tolerance, rework required` | 仅英文，原样返回并标注缺中文，不做机器翻译 |
| QMS-D-006 | qms_inspection | QC-2026-0013 | inspection_time | timezone_naive | `2026-11-17 11:04:00` | 同上，按 +08:00 归一并标注 inferred |
| QMS-D-007 | qms_inspection | QC-2026-0029 | judgment | status_doubtful | `待定` | 归一为 PENDING 并保留原值，不得推断 PASS/FAIL |
| QMS-D-008 | qms_inspection_item | QC-2026-0005-02 | measured_value | missing_value | NULL | 返回 null，禁止用规格值或上下限代替 |
| QMS-D-009 | qms_inspection_item | IQC-2026-0008-03 | measured_unit | unit_mixed | `件` | 保留原值并标注，不得静默换算 |
| QMS-D-010 | qms_inspection_item | IQC-2026-0012-01 | item_result | invalid_enum | `NG` | 非标枚举，原样返回并标注，禁止映射为 FAIL |
| QMS-D-011 | qms_inspection_item | QC-2026-0033-02 | judged_by | missing_value | NULL | 返回 null |
| QMS-D-012 | qms_process_defect | DF-0009 | defect_qty | missing_value | NULL | 与 MES DT-027 同源缺失，禁止补 0 或按工单量推算 |
| QMS-D-013 | qms_process_defect | DF-0002 | defect_qty | qty_mismatch | `5.00` | 与 MES `3.00` 不一致，进冲突清单 CFL-012，不取平均不覆盖 |
| QMS-D-014 | qms_process_defect | DF-0030 | disposition | invalid_enum | `特采` | 非标处置，原样返回并标注，禁止映射为让步接收 |
| QMS-D-015 | qms_ncr | NCR-2026-0003 | disposition | disposition_mismatch | `返工` | 与 MES 同源不良「让步接收」不一致，进 CFL-011，不裁决 |
| QMS-D-016 | qms_ncr | NCR-2026-0007 | closed_time | date_inversion | `2026-11-16T12:07:00+08:00` | 早于创建时间 25 小时，进 CFL-013，禁止自行修正 |
| QMS-D-017 | qms_ncr | NCR-2026-0005 | status | status_conflict | `OPEN` | 其 8D 已 CLOSED，进 CFL-014，禁止据此判为已关闭 |
| QMS-D-018 | qms_capa | CAPA-2026-0004 | verify_result | missing_value | NULL | 8D 未闭环，返回 null，禁止填「有效」 |
| QMS-D-019 | qms_capa | CAPA-2026-0009 | owner_dept | zh_en_mixed | `QE` | 英文缩写，原样返回并标注，不擅自映射为质量部 |
| QMS-D-020 | qms_ncr | NCR-2026-0018 | owner_dept | missing_value | NULL | 返回 null，禁止用来源检单的责任部门顶替 |

### 7.1 类型统计

| 类型 | 条数 |
| --- | --- |
| missing_value（缺失） | 7 |
| timezone_naive（时区不一致） | 2 |
| unit_mixed（单位混用） | 2 |
| zh_en_mixed（中英混排） | 2 |
| invalid_enum（非标枚举） | 2 |
| status_doubtful（结论待定） | 1 |
| qty_mismatch（数量不符） | 1 |
| disposition_mismatch（处置不一致） | 1 |
| date_inversion（时序倒挂） | 1 |
| status_conflict（状态冲突） | 1 |
| **合计** | **20** |

---

## 8. 孤儿与结构异常判定

| 现象 | 判定 | 处置 |
| --- | --- | --- |
| `qms_inspection_item.inspection_no` 在主表不存在 | 结构错误 | 不存在（校验器 §2 已验） |
| `qms_process_defect.defect_id` 在 MES 不存在 | 孤儿 | 不存在（50 条同号） |
| `qms_ncr.source_no` 在 QMS 检验单中查无此号 | 孤儿 | 仅 IQC-2026-0099 属越界，QMS 不建单，进 CFL-002；其余全部可查 |
| `qms_ncr.work_order_no` 在 MES 工单表不存在 | 孤儿 | 不存在 |
| `qms_capa.ncr_no` 在 NCR 不存在 | 结构错误 | 不存在（10 份全部挂靠真实 NCR） |
| 一个 IQC 号对应两个批次 | **不是**孤儿，是登记冲突 | 进 CFL-005..009，并列两批次 |
| `qms_process_defect.ncr_no` 为空 | 允许 | 50 条不良中 15 条能按检验单号反查回填；DF-0025 无检验单号（NCR-2026-0011）无法反查，如实留 NULL |

---

## 9. 方程与自测 SQL

以下查询全部应返回指定结果（校验器已逐条断言）：

```sql
-- 1) 规模
SELECT 'inspection' t, COUNT(*) n FROM starpivot_qms_mock.qms_inspection
UNION ALL SELECT 'item', COUNT(*) FROM starpivot_qms_mock.qms_inspection_item
UNION ALL SELECT 'defect', COUNT(*) FROM starpivot_qms_mock.qms_process_defect
UNION ALL SELECT 'ncr', COUNT(*) FROM starpivot_qms_mock.qms_ncr
UNION ALL SELECT 'capa', COUNT(*) FROM starpivot_qms_mock.qms_capa
UNION ALL SELECT 'conflict', COUNT(*) FROM starpivot_qms_mock.qms_conflict_catalog
UNION ALL SELECT 'dirty', COUNT(*) FROM starpivot_qms_mock.qms_dirty_log
UNION ALL SELECT 'key', COUNT(*) FROM starpivot_qms_mock.qms_key_contract;
-- 期望：76 / 182 / 50 / 20 / 10 / 14 / 20 / 77

-- 2) 脏数据占比 = 20 / (76+50+20+10) = 12.82%
-- 3) 明细项数：IQC 90 + IPQC 92 = 182
-- 4) 时间口径：除 2 条登记脏数据外，所有时间列都含 +08:00
-- 5) 脏数据回查（20 条全部命中）
SELECT d.dirty_id, d.field_name, d.raw_value
FROM starpivot_qms_mock.qms_dirty_log d;
-- 6) 冲突样本两侧值复现（示例）
SELECT ncr_no, disposition, status, created_time, closed_time
FROM starpivot_qms_mock.qms_ncr WHERE ncr_no IN ('NCR-2026-0003','NCR-2026-0005','NCR-2026-0007');
```

> 权威判定以 `python scripts/verify_qms_mock.py` 的 66 项断言为准，不靠人眼。

---

## 10. 与其它三个包的边界（T14 消费须知）

- **QMS 不重写 MES 的 50 条不良**，是镜像 + 登记两处差异（DF-0002 数量、DF-0030 处置）。查制程不良的数量、工单、工序，两侧都能查；**遇到不一致必须并列**，不得任选一边。
- **QMS 不重写 WMS 的 60 个批次**，只为其上 30 个合法 IQC 号建检验单。检验状态「待定」「NULL」「越界单号」三类异常保留在 WMS，QMS 侧表现为「无单」或「有单但结论不同」，按 CFL 处理。
- **ERP 的双编码 / 单位混用（DT-005、DT-007）不在 QMS 处置范围**，本库只在单位列继承其值（`件`），归一在 T18。
- `qms_process_defect` 与 MES 不良同号，**跨系统核对请以 `defect_id` 为键**；检验单号键在 4 条 MES 缺失行为 NULL，不可作为唯一键。

---

## 11. 已知限制

1. **IPQC 检验单的批次/物料来自 MES 不良记录**，不是独立的制程批次主数据；MES 侧批次号存在异形写法（`2026-1116-001`、`LOT-26111801`，DT-021/022），QMS 原样沿用，不做格式归一。
2. **CAPA 只有摘要字段**（8D 的问题描述、根因、措施、效果验证），不含 D1–D8 分步报告正文；T20 只要求 10 份报告摘要。
3. **没有成品检验（FQC）数据**：`qms_get_fqc_result` 属 P1，不在 T13 范围，T14 需按「无数据」如实返回，不得用 IPQC 数据顶替。
4. **NCR 与 CAPA 的时间戳是派生值**（不良发现时间 +2h、8D 创建时间取当日 10:00、关闭时间 +15 天），用于演示时序，不代表真实业务时钟。
5. `qms_inspection_item` 的规格值（`spec_text`）与实测值（`measured_value`）是中文字符串而非结构化上下限，判 OK/NG 需按结论字段读，不要解析文本。
