
-- starPivot ERP Mock · MySQL 8 建表（主键列宽固定，数值用 DECIMAL，时间用带时区 ISO8601 字符串）
CREATE TABLE erp_customer (
  customer_code VARCHAR(16)  NOT NULL PRIMARY KEY,
  customer_name VARCHAR(128),
  region        VARCHAR(16),
  status        VARCHAR(16)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE erp_supplier (
  supplier_code VARCHAR(16)  NOT NULL PRIMARY KEY,
  supplier_name VARCHAR(128),
  category      VARCHAR(16),
  status        VARCHAR(16)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE erp_material (
  material_code         VARCHAR(24)  NOT NULL PRIMARY KEY,
  material_name         VARCHAR(128),
  spec                  VARCHAR(128),
  unit                  VARCHAR(16),
  material_type         VARCHAR(8),
  default_supplier_code VARCHAR(16),
  status                VARCHAR(16),
  remark                VARCHAR(255)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE erp_bom (
  bom_id                VARCHAR(32)  NOT NULL PRIMARY KEY,
  parent_material_code  VARCHAR(24)  NOT NULL,
  version               VARCHAR(8)   NOT NULL,
  effective_from        VARCHAR(32),
  effective_to          VARCHAR(32),
  status                VARCHAR(16),
  remark                VARCHAR(255)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE erp_bom_item (
  bom_id         VARCHAR(32) NOT NULL,
  item_no        INT         NOT NULL,
  component_code VARCHAR(24) NOT NULL,
  qty_per        DECIMAL(12,4),
  qty_unit       VARCHAR(16),
  scrap_rate     DECIMAL(6,3),
  PRIMARY KEY (bom_id, item_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE erp_sales_order (
  so_no         VARCHAR(24)  NOT NULL PRIMARY KEY,
  customer_code VARCHAR(16),
  order_date    VARCHAR(32),
  delivery_date VARCHAR(32),
  status        VARCHAR(24),
  currency      VARCHAR(8),
  total_amount  DECIMAL(16,2),
  remark        VARCHAR(255)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE erp_sales_order_line (
  so_no         VARCHAR(24)  NOT NULL,
  line_no       INT          NOT NULL,
  material_code VARCHAR(24)  NOT NULL,
  order_qty     DECIMAL(12,2),
  qty_unit      VARCHAR(16),
  unit_price    DECIMAL(14,4),
  line_amount   DECIMAL(16,2),
  delivery_date VARCHAR(32),
  remark        VARCHAR(255),
  PRIMARY KEY (so_no, line_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE erp_purchase_order (
  po_no                 VARCHAR(24)  NOT NULL PRIMARY KEY,
  supplier_code         VARCHAR(16),
  order_date            VARCHAR(32),
  expected_arrival_date VARCHAR(32),
  status                VARCHAR(24),
  currency              VARCHAR(8),
  total_amount          DECIMAL(16,2),
  remark                VARCHAR(255)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE erp_purchase_order_line (
  po_no          VARCHAR(24) NOT NULL,
  line_no        INT         NOT NULL,
  material_code  VARCHAR(24) NOT NULL,
  order_qty      DECIMAL(12,2),
  qty_unit       VARCHAR(16),
  received_qty   DECIMAL(12,2),
  in_transit_qty DECIMAL(12,2),
  unit_price     DECIMAL(14,4),
  line_amount    DECIMAL(16,2),
  PRIMARY KEY (po_no, line_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE erp_dirty_log (
  dirty_id          VARCHAR(16) NOT NULL PRIMARY KEY,
  table_name        VARCHAR(32),
  record_key        VARCHAR(48),
  field_name        VARCHAR(40),
  dirty_type        VARCHAR(24),
  raw_value         VARCHAR(128),
  expected_behavior VARCHAR(255),
  handling_task     VARCHAR(8)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
