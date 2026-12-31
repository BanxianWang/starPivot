
-- starPivot WMS Mock · MySQL 8 建表（时间列以带时区 ISO8601 字符串存储，数量用 DECIMAL）
CREATE TABLE wms_batch (
  batch_no         VARCHAR(32)  NOT NULL PRIMARY KEY,
  material_code    VARCHAR(16)  NOT NULL,
  material_type    VARCHAR(8),
  supplier_code    VARCHAR(16),
  production_date  DATE,
  received_date    DATE,
  expiry_date      DATE,
  inspection_no    VARCHAR(24),
  inspection_state VARCHAR(16),
  source_doc_type  VARCHAR(24),
  source_doc_no    VARCHAR(24),
  remark           VARCHAR(255)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE wms_batch_stock (
  stock_id          VARCHAR(16)   NOT NULL PRIMARY KEY,
  batch_no          VARCHAR(32)   NOT NULL,
  warehouse_code    VARCHAR(12),
  location_code     VARCHAR(16),
  available_qty     DECIMAL(18,3),
  frozen_qty        DECIMAL(18,3),
  in_inspection_qty DECIMAL(18,3),
  qty_unit          VARCHAR(8),
  stock_status      VARCHAR(20),
  updated_at        VARCHAR(32),
  KEY idx_wms_stock_batch (batch_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE wms_batch_history (
  record_id             VARCHAR(16)  NOT NULL PRIMARY KEY,
  batch_no              VARCHAR(32)  NOT NULL,
  doc_type              VARCHAR(24),
  doc_no                VARCHAR(24),
  direction             VARCHAR(3),
  qty                   DECIMAL(18,3),
  qty_unit              VARCHAR(8),
  biz_time              VARCHAR(32),
  related_work_order_no VARCHAR(24),
  related_order_no      VARCHAR(24),
  warehouse_code        VARCHAR(12),
  location_code         VARCHAR(16),
  operator_code         VARCHAR(12),
  remark                VARCHAR(255),
  KEY idx_wms_hist_batch (batch_no),
  KEY idx_wms_hist_time (biz_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE wms_freeze_record (
  freeze_no       VARCHAR(16)  NOT NULL PRIMARY KEY,
  batch_no        VARCHAR(32)  NOT NULL,
  freeze_reason   VARCHAR(255) NOT NULL,
  freeze_time     VARCHAR(32),
  freeze_by       VARCHAR(24),
  freeze_status   VARCHAR(20),
  release_time    VARCHAR(32),
  release_reason  VARCHAR(255),
  related_doc_no  VARCHAR(32),
  KEY idx_wms_freeze_batch (batch_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE wms_key_contract (
  key_type       VARCHAR(32) NOT NULL,
  key_value      VARCHAR(64) NOT NULL,
  owner_system   VARCHAR(16),
  filled_by_task VARCHAR(8),
  note           VARCHAR(255),
  PRIMARY KEY (key_type, key_value)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE wms_dirty_log (
  dirty_id          VARCHAR(16) NOT NULL PRIMARY KEY,
  table_name        VARCHAR(32),
  record_key        VARCHAR(48),
  field_name        VARCHAR(40),
  dirty_type        VARCHAR(24),
  raw_value         VARCHAR(128),
  expected_behavior VARCHAR(255),
  handling_task     VARCHAR(8)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
