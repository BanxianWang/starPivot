package com.starpivot.mcp.erp.dal;

import java.math.BigDecimal;

/**
 * 数据库行模型：只原样搬运源表列，不做任何解释。
 *
 * <p>解释（归一、告警、聚合）一律放在 service 层，这样「源表到底存了什么」永远可以在这里查到。
 * 所有 record 的字段都可为空——源表列本身允许 NULL，行模型不替它兜底。
 */
public final class Rows {

    private Rows() {
    }

    /** {@code erp_customer} */
    public record CustomerRow(String customerCode, String customerName, String region, String status) {
    }

    /** {@code erp_supplier} */
    public record SupplierRow(String supplierCode, String supplierName, String category, String status) {
    }

    /** {@code erp_material} */
    public record MaterialRow(String materialCode, String materialName, String spec, String unit,
                              String materialType, String defaultSupplierCode, String status, String remark) {
    }

    /** {@code erp_bom} */
    public record BomRow(String bomId, String parentMaterialCode, String version, String effectiveFrom,
                         String effectiveTo, String status, String remark) {
    }

    /** {@code erp_bom_item} */
    public record BomItemRow(String bomId, int itemNo, String componentCode, BigDecimal qtyPer,
                             String qtyUnit, BigDecimal scrapRate) {
    }

    /** {@code erp_sales_order} */
    public record SalesOrderRow(String soNo, String customerCode, String orderDate, String deliveryDate,
                                String status, String currency, BigDecimal totalAmount, String remark) {
    }

    /** {@code erp_sales_order_line} */
    public record SalesOrderLineRow(String soNo, int lineNo, String materialCode, BigDecimal orderQty,
                                    String qtyUnit, BigDecimal unitPrice, BigDecimal lineAmount,
                                    String deliveryDate, String remark) {
    }

    /** {@code erp_dirty_log}：数据方登记的已知脏数据，含 record_key 便于按单号/编码取回。 */
    public record DirtyLogRow(String dirtyId, String tableName, String recordKey, String fieldName,
                              String dirtyType, String rawValue, String expectedBehavior,
                              String handlingTask) {
    }

}
