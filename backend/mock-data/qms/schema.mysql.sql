-- starPivot · QMS Mock Schema（T13 / D13）
-- 目标库：starpivot_qms_mock @ 127.0.0.1:3306
-- 口径：时间 ISO8601 带 +08:00；数量与单位分列 *_qty / *_unit；缺失一律 NULL，不补 0
SET NAMES utf8mb4;
CREATE DATABASE IF NOT EXISTS starpivot_qms_mock DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;
USE starpivot_qms_mock;

DROP TABLE IF EXISTS qms_inspection;
CREATE TABLE qms_inspection (
  inspection_no   VARCHAR(24)   NOT NULL COMMENT '检验单号：IQC-2026-0001..0030 来料 / QC-2026-0001..0050 制程',
  inspection_type VARCHAR(8)    NOT NULL COMMENT 'IQC 来料 / IPQC 制程 / FQC 成品',
  batch_no        VARCHAR(32)   NULL     COMMENT '批次号，引用 starpivot_wms_mock.wms_batch',
  material_code   VARCHAR(16)   NULL     COMMENT '物料编码，引用 starpivot_erp_mock.erp_material',
  supplier_code   VARCHAR(16)   NULL     COMMENT '仅来料检验有值，引用 erp_supplier',
  work_order_no   VARCHAR(24)   NULL     COMMENT '仅制程检验有值，引用 mes_work_order',
  step_no         INT           NULL     COMMENT '工序号',
  lot_qty         DECIMAL(18,3) NULL     COMMENT '批量；缺失留 NULL',
  qty_unit        VARCHAR(16)   NULL     COMMENT '件/PCS/SET/KG 等，与数量分列',
  sample_qty      DECIMAL(18,3) NULL     COMMENT '抽样数；缺失留 NULL',
  judgment        VARCHAR(16)   NULL     COMMENT 'PASS/FAIL/CONCESSION/PENDING；原值「待定」保留在 remark 或原字段',
  inspector       VARCHAR(32)   NULL     COMMENT '检验员；缺失留 NULL',
  inspection_time VARCHAR(32)   NULL     COMMENT '检验时间 ISO8601 +08:00',
  source_doc_type VARCHAR(24)   NULL     COMMENT 'GRN / MES_ROUTING_STEP',
  source_doc_no   VARCHAR(24)   NULL     COMMENT '来源单据号',
  remark          VARCHAR(255)  NULL,
  PRIMARY KEY (inspection_no),
  KEY idx_qms_insp_batch (batch_no),
  KEY idx_qms_insp_wo (work_order_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='检验单主表（来料 + 制程）';

DROP TABLE IF EXISTS qms_inspection_item;
CREATE TABLE qms_inspection_item (
  item_id        VARCHAR(32)   NOT NULL COMMENT '明细号 = 检验单号-序号',
  inspection_no  VARCHAR(24)   NOT NULL COMMENT '所属检验单',
  item_seq       INT           NOT NULL COMMENT '项目序号',
  item_name      VARCHAR(48)   NOT NULL COMMENT '检验项目',
  spec_text      VARCHAR(64)   NOT NULL COMMENT '规格要求',
  measured_value VARCHAR(32)   NULL     COMMENT '实测值；缺失留 NULL',
  measured_unit  VARCHAR(16)   NULL     COMMENT '实测单位',
  item_result    VARCHAR(16)   NULL     COMMENT 'PASS/FAIL/PENDING/NA',
  judged_by      VARCHAR(32)   NULL     COMMENT '单项判定人',
  item_time      VARCHAR(32)   NULL     COMMENT '判定时间 ISO8601 +08:00',
  PRIMARY KEY (item_id),
  KEY idx_qms_item_insp (inspection_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='检验项目明细（来料 3 项 / 制程 2 项）';

DROP TABLE IF EXISTS qms_process_defect;
CREATE TABLE qms_process_defect (
  defect_id     VARCHAR(16)   NOT NULL COMMENT '不良号，与 MES 同号（DF-0001..0050）',
  work_order_no VARCHAR(24)   NOT NULL COMMENT '工单号',
  step_no       INT           NOT NULL COMMENT '工序号',
  defect_code   VARCHAR(16)   NOT NULL COMMENT '不良代码',
  defect_desc   VARCHAR(64)   NOT NULL COMMENT '不良描述（中英混排原样）',
  defect_qty    DECIMAL(12,2) NULL     COMMENT '不良数量；缺失留 NULL',
  qty_unit      VARCHAR(16)   NULL     COMMENT '数量单位',
  found_time    VARCHAR(32)   NULL     COMMENT '发现时间 ISO8601 +08:00',
  batch_no      VARCHAR(32)   NULL     COMMENT '批次号',
  inspection_no VARCHAR(24)   NULL     COMMENT '对应制程检验单；可空',
  disposition   VARCHAR(32)   NULL     COMMENT '处置方式：报废/返工/让步接收/PENDING',
  owner_dept    VARCHAR(16)   NULL     COMMENT '责任部门',
  ncr_no        VARCHAR(24)   NULL     COMMENT '关联不合格品单',
  remark        VARCHAR(255)  NULL,
  PRIMARY KEY (defect_id),
  KEY idx_qms_def_wo (work_order_no),
  KEY idx_qms_def_insp (inspection_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='制程不良（镜像 MES）';

DROP TABLE IF EXISTS qms_ncr;
CREATE TABLE qms_ncr (
  ncr_no        VARCHAR(24)   NOT NULL COMMENT '不合格品单号 NCR-2026-0001..0020',
  source_type   VARCHAR(8)    NOT NULL COMMENT 'IQC 来料 / IPQC 制程',
  source_no     VARCHAR(24)   NULL     COMMENT '来源检验单号；来源不良无检验单时留 NULL（见 MES DT-023..026）',
  batch_no      VARCHAR(32)   NULL     COMMENT '批次号',
  work_order_no VARCHAR(24)   NULL     COMMENT '工单号（来料类为空）',
  defect_desc   VARCHAR(128)  NOT NULL COMMENT '不合格描述',
  disposition   VARCHAR(32)   NULL     COMMENT '处置意见：退货/返工/让步接收/报废/待定',
  status        VARCHAR(16)   NOT NULL COMMENT 'OPEN/PENDING/CLOSED',
  owner_dept    VARCHAR(16)   NULL     COMMENT '责任部门',
  created_time  VARCHAR(32)   NULL     COMMENT '开具时间 ISO8601 +08:00',
  closed_time   VARCHAR(32)   NULL     COMMENT '关闭时间 ISO8601 +08:00；未关闭为 NULL',
  PRIMARY KEY (ncr_no),
  KEY idx_qms_ncr_batch (batch_no),
  KEY idx_qms_ncr_src (source_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='不合格品单';

DROP TABLE IF EXISTS qms_capa;
CREATE TABLE qms_capa (
  capa_no       VARCHAR(24)   NOT NULL COMMENT '8D/CAPA 编号 CAPA-2026-0001..0010',
  ncr_no        VARCHAR(24)   NOT NULL COMMENT '关联不合格品单',
  report_type   VARCHAR(8)    NOT NULL COMMENT '8D / SCAR',
  problem_desc  VARCHAR(255)  NOT NULL COMMENT '问题描述',
  root_cause    VARCHAR(255)  NULL     COMMENT '根本原因；未查明留 NULL',
  action        VARCHAR(255)  NULL     COMMENT '纠正/预防措施',
  verify_result VARCHAR(64)   NULL     COMMENT '效果验证结论；未验证留 NULL',
  status        VARCHAR(16)   NOT NULL COMMENT 'OPEN/CLOSED',
  owner_dept    VARCHAR(16)   NULL     COMMENT '责任部门',
  created_date  VARCHAR(32)   NULL     COMMENT '立项日期',
  close_date    VARCHAR(32)   NULL     COMMENT '关闭时间；未关闭为 NULL',
  PRIMARY KEY (capa_no),
  KEY idx_qms_capa_ncr (ncr_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='8D / CAPA 报告摘要';

DROP TABLE IF EXISTS qms_conflict_catalog;
CREATE TABLE qms_conflict_catalog (
  conflict_id      VARCHAR(16)  NOT NULL COMMENT '冲突样本号 CFL-001..014',
  conflict_type    VARCHAR(32)  NOT NULL COMMENT '冲突类型',
  subject_type     VARCHAR(16)  NOT NULL COMMENT 'batch / work_order / inspection / defect / ncr',
  subject_key      VARCHAR(48)  NOT NULL COMMENT '冲突主体键',
  field_name       VARCHAR(40)  NULL     COMMENT '冲突字段',
  source_a_system  VARCHAR(8)   NOT NULL COMMENT '来源系统 A（MES/WMS/ERP/QMS）',
  source_a_key     VARCHAR(64)  NOT NULL COMMENT '来源 A 的记录键',
  source_a_value   VARCHAR(128) NULL     COMMENT '来源 A 的值（原样，含 NULL 字面）',
  source_b_system  VARCHAR(8)   NOT NULL,
  source_b_key     VARCHAR(64)  NOT NULL,
  source_b_value   VARCHAR(128) NULL,
  conflict_desc    VARCHAR(255) NOT NULL COMMENT '冲突说明',
  fr15_expectation VARCHAR(255) NOT NULL COMMENT 'FR-15 期望行为：并列呈现、标注来源、不做裁决',
  test_case        VARCHAR(255) NOT NULL COMMENT '可直接喂给 FR-15 用例的提问',
  related_dirty_id VARCHAR(16)  NULL     COMMENT '关联脏数据编号',
  status           VARCHAR(16)  NOT NULL COMMENT 'OPEN / RESOLVED',
  registered_at    VARCHAR(32)  NULL     COMMENT '登记时间',
  PRIMARY KEY (conflict_id),
  KEY idx_qms_cfl_subject (subject_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='FR-15 冲突样本登记（当日必达）';

DROP TABLE IF EXISTS qms_dirty_log;
CREATE TABLE qms_dirty_log (
  dirty_id          VARCHAR(16)  NOT NULL COMMENT '脏数据编号 QMS-D-001..020',
  table_name        VARCHAR(48)  NOT NULL,
  record_key        VARCHAR(48)  NOT NULL,
  field_name        VARCHAR(48)  NOT NULL,
  dirty_type        VARCHAR(32)  NOT NULL COMMENT 'missing_value/unit_mixed/zh_en_mixed/timezone_naive/status_doubtful/invalid_enum/qty_mismatch/date_inversion/disposition_mismatch/status_conflict',
  raw_value         VARCHAR(128) NULL,
  expected_behavior VARCHAR(255) NOT NULL COMMENT '预期行为：显式标注缺失或进冲突清单，绝不静默补齐',
  handling_task     VARCHAR(8)   NOT NULL COMMENT '承接任务',
  PRIMARY KEY (dirty_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='QMS 脏数据登记';

DROP TABLE IF EXISTS qms_key_contract;
CREATE TABLE qms_key_contract (
  key_type       VARCHAR(16)  NOT NULL COMMENT 'inspection_qc / inspection_iqc',
  key_value      VARCHAR(32)  NOT NULL COMMENT '检验单号',
  owner_system   VARCHAR(8)   NOT NULL COMMENT '发起系统 MES / WMS',
  filled_by_task VARCHAR(8)   NOT NULL COMMENT '补齐任务',
  present        TINYINT      NOT NULL COMMENT '1=QMS 有记录，0=越界/无记录',
  note           VARCHAR(255) NULL,
  PRIMARY KEY (key_type, key_value)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='跨系统检验键契约（46 QC + 30 IQC + 1 越界）';
