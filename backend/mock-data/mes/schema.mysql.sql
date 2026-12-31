
-- starPivot MES Mock · MySQL 8 建表（主键列宽固定，数值用 DECIMAL）
CREATE TABLE mes_work_order (
  work_order_no     VARCHAR(24)  NOT NULL PRIMARY KEY,
  so_no             VARCHAR(24),
  material_code     VARCHAR(24)  NOT NULL,
  material_desc     VARCHAR(128),
  routing_id        VARCHAR(16),
  plan_qty          DECIMAL(12,2),
  qty_unit          VARCHAR(16),
  plan_start_time   VARCHAR(32),
  plan_end_time     VARCHAR(32),
  actual_start_time VARCHAR(32),
  actual_end_time   VARCHAR(32),
  status            VARCHAR(16),
  line_code         VARCHAR(16),
  priority          INT,
  remark            VARCHAR(255)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE mes_routing (
  routing_id     VARCHAR(16) NOT NULL PRIMARY KEY,
  material_code  VARCHAR(24) NOT NULL,
  version        VARCHAR(8)  NOT NULL,
  effective_from VARCHAR(32),
  effective_to   VARCHAR(32),
  status         VARCHAR(16)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE mes_routing_step (
  routing_id        VARCHAR(16) NOT NULL,
  step_no           INT         NOT NULL,
  operation_code    VARCHAR(16),
  operation_name    VARCHAR(64),
  work_center       VARCHAR(16),
  standard_time_min DECIMAL(10,2),
  setup_time_min    DECIMAL(10,2),
  is_inspection     INT,
  PRIMARY KEY (routing_id, step_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE mes_work_report (
  report_id      VARCHAR(16) NOT NULL PRIMARY KEY,
  work_order_no  VARCHAR(24) NOT NULL,
  step_no        INT,
  report_qty     DECIMAL(12,2),
  qty_unit       VARCHAR(16),
  good_qty       DECIMAL(12,2),
  defect_qty     DECIMAL(12,2),
  report_time    VARCHAR(32),
  operator_code  VARCHAR(16),
  equipment_code VARCHAR(24),
  shift          VARCHAR(4),
  report_status  VARCHAR(16)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE mes_defect_record (
  defect_id     VARCHAR(16) NOT NULL PRIMARY KEY,
  work_order_no VARCHAR(24),
  step_no       INT,
  defect_code   VARCHAR(16),
  defect_desc   VARCHAR(64),
  defect_qty    DECIMAL(12,2),
  qty_unit      VARCHAR(16),
  found_time    VARCHAR(32),
  batch_no      VARCHAR(32),
  inspection_no VARCHAR(24),
  disposition   VARCHAR(32),
  owner_dept    VARCHAR(16)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE mock_key_contract (
  key_type       VARCHAR(16) NOT NULL,
  key_value      VARCHAR(32) NOT NULL,
  owner_system   VARCHAR(8),
  filled_by_task VARCHAR(8)  NOT NULL,
  note           VARCHAR(255),
  PRIMARY KEY (key_type, key_value, filled_by_task)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE mes_dirty_log (
  dirty_id          VARCHAR(16) NOT NULL PRIMARY KEY,
  table_name        VARCHAR(32),
  record_key        VARCHAR(40),
  field_name        VARCHAR(40),
  dirty_type        VARCHAR(24),
  raw_value         VARCHAR(128),
  expected_behavior VARCHAR(255),
  handling_task     VARCHAR(8)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
