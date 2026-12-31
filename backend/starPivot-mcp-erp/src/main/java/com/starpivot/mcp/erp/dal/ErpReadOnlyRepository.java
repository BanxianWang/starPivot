package com.starpivot.mcp.erp.dal;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

/**
 * ERP 只读仓储。
 *
 * <p>只读由两层保证，缺一不可：
 * <ol>
 *   <li><b>账号层</b>：{@code starpivot_mock_ro} 在 MySQL 侧只被授予两个 mock 库的 SELECT，
 *       即使这里写错 SQL 也落不了库（D9 已验证：INSERT/UPDATE 被 1142 拒绝）。</li>
 *   <li><b>代码层</b>：本类只提供查询方法，没有 update/insert/delete 入口，也不拼接任何用户可写片段——
 *       所有值一律用 {@code ?} 绑定，动态部分只有固定列清单与 IN 占位符数量。</li>
 * </ol>
 *
 * <p>换真实 ERP 只读视图时，改 application.yml 的连接串与这里少数表名即可，接口契约不变。
 */
@Repository
public class ErpReadOnlyRepository {

    private static final String MATERIAL_COLUMNS =
            "material_code, material_name, spec, unit, material_type, default_supplier_code, status, remark";

    private static final String SUPPLIER_COLUMNS = "supplier_code, supplier_name, category, status";

    private static final String CUSTOMER_COLUMNS = "customer_code, customer_name, region, status";

    private static final String BOM_COLUMNS =
            "bom_id, parent_material_code, version, effective_from, effective_to, status, remark";

    private static final String BOM_ITEM_COLUMNS = "bom_id, item_no, component_code, qty_per, qty_unit, scrap_rate";

    private static final String SALES_ORDER_COLUMNS =
            "so_no, customer_code, order_date, delivery_date, status, currency, total_amount, remark";

    private static final String SALES_ORDER_LINE_COLUMNS =
            "so_no, line_no, material_code, order_qty, qty_unit, unit_price, line_amount, delivery_date, remark";

    private static final String DIRTY_LOG_COLUMNS =
            "dirty_id, table_name, record_key, field_name, dirty_type, raw_value, expected_behavior, handling_task";

    private static final RowMapper<Rows.CustomerRow> CUSTOMER_MAPPER = (rs, i) -> new Rows.CustomerRow(
            rs.getString("customer_code"),
            rs.getString("customer_name"),
            rs.getString("region"),
            rs.getString("status"));

    private static final RowMapper<Rows.SupplierRow> SUPPLIER_MAPPER = (rs, i) -> new Rows.SupplierRow(
            rs.getString("supplier_code"),
            rs.getString("supplier_name"),
            rs.getString("category"),
            rs.getString("status"));

    private static final RowMapper<Rows.MaterialRow> MATERIAL_MAPPER = (rs, i) -> new Rows.MaterialRow(
            rs.getString("material_code"),
            rs.getString("material_name"),
            rs.getString("spec"),
            rs.getString("unit"),
            rs.getString("material_type"),
            rs.getString("default_supplier_code"),
            rs.getString("status"),
            rs.getString("remark"));

    private static final RowMapper<Rows.BomRow> BOM_MAPPER = (rs, i) -> new Rows.BomRow(
            rs.getString("bom_id"),
            rs.getString("parent_material_code"),
            rs.getString("version"),
            rs.getString("effective_from"),
            rs.getString("effective_to"),
            rs.getString("status"),
            rs.getString("remark"));

    private static final RowMapper<Rows.BomItemRow> BOM_ITEM_MAPPER = (rs, i) -> new Rows.BomItemRow(
            rs.getString("bom_id"),
            rs.getInt("item_no"),
            rs.getString("component_code"),
            rs.getBigDecimal("qty_per"),
            rs.getString("qty_unit"),
            rs.getBigDecimal("scrap_rate"));

    private static final RowMapper<Rows.SalesOrderRow> SALES_ORDER_MAPPER = (rs, i) -> new Rows.SalesOrderRow(
            rs.getString("so_no"),
            rs.getString("customer_code"),
            rs.getString("order_date"),
            rs.getString("delivery_date"),
            rs.getString("status"),
            rs.getString("currency"),
            rs.getBigDecimal("total_amount"),
            rs.getString("remark"));

    private static final RowMapper<Rows.SalesOrderLineRow> SALES_ORDER_LINE_MAPPER =
            (rs, i) -> new Rows.SalesOrderLineRow(
                    rs.getString("so_no"),
                    rs.getInt("line_no"),
                    rs.getString("material_code"),
                    rs.getBigDecimal("order_qty"),
                    rs.getString("qty_unit"),
                    rs.getBigDecimal("unit_price"),
                    rs.getBigDecimal("line_amount"),
                    rs.getString("delivery_date"),
                    rs.getString("remark"));

    private static final RowMapper<Rows.DirtyLogRow> DIRTY_LOG_MAPPER = (rs, i) -> new Rows.DirtyLogRow(
            rs.getString("dirty_id"),
            rs.getString("table_name"),
            rs.getString("record_key"),
            rs.getString("field_name"),
            rs.getString("dirty_type"),
            rs.getString("raw_value"),
            rs.getString("expected_behavior"),
            rs.getString("handling_task"));

    private final JdbcTemplate jdbcTemplate;

    public ErpReadOnlyRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    // ------------------------------------------------------------------ 物料

    public Optional<Rows.MaterialRow> findMaterial(String materialCode) {
        List<Rows.MaterialRow> rows = jdbcTemplate.query(
                "SELECT " + MATERIAL_COLUMNS + " FROM erp_material WHERE material_code = ?",
                MATERIAL_MAPPER, materialCode);
        return rows.stream().findFirst();
    }

    public List<Rows.MaterialRow> listMaterials(List<String> materialCodes) {
        if (materialCodes == null || materialCodes.isEmpty()) {
            return List.of();
        }
        List<Rows.MaterialRow> all = new ArrayList<>();
        for (List<String> chunk : chunks(materialCodes, 100)) {
            all.addAll(jdbcTemplate.query(
                    "SELECT " + MATERIAL_COLUMNS + " FROM erp_material WHERE material_code IN ("
                            + placeholders(chunk.size()) + ")",
                    MATERIAL_MAPPER, chunk.toArray()));
        }
        return all;
    }

    public Optional<Rows.SupplierRow> findSupplier(String supplierCode) {
        List<Rows.SupplierRow> rows = jdbcTemplate.query(
                "SELECT " + SUPPLIER_COLUMNS + " FROM erp_supplier WHERE supplier_code = ?",
                SUPPLIER_MAPPER, supplierCode);
        return rows.stream().findFirst();
    }

    // ------------------------------------------------------------------ 客户

    public Optional<Rows.CustomerRow> findCustomer(String customerCode) {
        List<Rows.CustomerRow> rows = jdbcTemplate.query(
                "SELECT " + CUSTOMER_COLUMNS + " FROM erp_customer WHERE customer_code = ?",
                CUSTOMER_MAPPER, customerCode);
        return rows.stream().findFirst();
    }

    // ------------------------------------------------------------------ BOM

    public List<Rows.BomRow> findBomsByParent(String parentMaterialCode) {
        return jdbcTemplate.query(
                "SELECT " + BOM_COLUMNS + " FROM erp_bom WHERE parent_material_code = ?"
                        + " ORDER BY effective_from, version",
                BOM_MAPPER, parentMaterialCode);
    }

    public List<Rows.BomItemRow> listBomItems(List<String> bomIds) {
        if (bomIds == null || bomIds.isEmpty()) {
            return List.of();
        }
        List<Rows.BomItemRow> all = new ArrayList<>();
        for (List<String> chunk : chunks(bomIds, 100)) {
            all.addAll(jdbcTemplate.query(
                    "SELECT " + BOM_ITEM_COLUMNS + " FROM erp_bom_item WHERE bom_id IN ("
                            + placeholders(chunk.size()) + ") ORDER BY bom_id, item_no",
                    BOM_ITEM_MAPPER, chunk.toArray()));
        }
        return all;
    }

    // ------------------------------------------------------------------ 订单

    public Optional<Rows.SalesOrderRow> findSalesOrder(String soNo) {
        List<Rows.SalesOrderRow> rows = jdbcTemplate.query(
                "SELECT " + SALES_ORDER_COLUMNS + " FROM erp_sales_order WHERE so_no = ?",
                SALES_ORDER_MAPPER, soNo);
        return rows.stream().findFirst();
    }

    public List<Rows.SalesOrderLineRow> listSalesOrderLines(String soNo) {
        return jdbcTemplate.query(
                "SELECT " + SALES_ORDER_LINE_COLUMNS + " FROM erp_sales_order_line WHERE so_no = ?"
                        + " ORDER BY line_no",
                SALES_ORDER_LINE_MAPPER, soNo);
    }

    // ------------------------------------------------------------------ 脏数据

    /**
     * 按 {@code record_key} 批量取已登记的脏数据。
     *
     * <p>record_key 口径（与 erp_dirty_log 种子一致）：表级记录用单号/编码本身（如 {@code SO-2026-0111}、
     * {@code SA-1102A}）；行级记录用「单号/行号」（如 {@code SO-2026-0109/1}）或
     * 「BOM 号/项目号」（如 {@code BOM-FG-1201-V1/20}）。
     */
    public List<Rows.DirtyLogRow> listDirtyLogs(List<String> recordKeys) {
        if (recordKeys == null || recordKeys.isEmpty()) {
            return List.of();
        }
        List<String> distinct = recordKeys.stream().filter(k -> k != null && !k.isBlank()).distinct().toList();
        if (distinct.isEmpty()) {
            return List.of();
        }
        List<Rows.DirtyLogRow> all = new ArrayList<>();
        for (List<String> chunk : chunks(distinct, 100)) {
            all.addAll(jdbcTemplate.query(
                    "SELECT " + DIRTY_LOG_COLUMNS + " FROM erp_dirty_log WHERE record_key IN ("
                            + placeholders(chunk.size()) + ") ORDER BY dirty_id",
                    DIRTY_LOG_MAPPER, chunk.toArray()));
        }
        return all;
    }

    // ------------------------------------------------------------------ 探针

    /**
     * 共享主数据映射源（FR-26）：四个查询包读的是同一行 starpivot_mdm_mock.mdm_source。
     * 本包不维护本地映射表，sourceId/版本以这里为准；读不到就是读不到，不填默认值。
     */
    public java.util.Map<String, Object> mappingSource() {
        return jdbcTemplate.queryForMap(
                "SELECT source_id, version, table_count FROM starpivot_mdm_mock.mdm_source LIMIT 1");
    }

    public String describeSchema() {
        return jdbcTemplate.queryForObject("SELECT DATABASE()", String.class);
    }

    public String describeAccount() {
        return jdbcTemplate.queryForObject("SELECT CURRENT_USER()", String.class);
    }

    public int countMaterials() {
        Integer value = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM erp_material", Integer.class);
        return value == null ? 0 : value;
    }

    public int countBoms() {
        Integer value = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM erp_bom", Integer.class);
        return value == null ? 0 : value;
    }

    public int countSalesOrders() {
        Integer value = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM erp_sales_order", Integer.class);
        return value == null ? 0 : value;
    }

    public int countDirtyLogs() {
        Integer value = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM erp_dirty_log", Integer.class);
        return value == null ? 0 : value;
    }

    // ------------------------------------------------------------------ 工具

    private static String placeholders(int count) {
        return String.join(",", Collections.nCopies(count, "?"));
    }

    /** 按固定大小切块，避免 IN 列表过长。 */
    private static List<List<String>> chunks(List<String> values, int size) {
        List<List<String>> result = new ArrayList<>();
        for (int i = 0; i < values.size(); i += size) {
            result.add(values.subList(i, Math.min(i + size, values.size())));
        }
        return result;
    }

}
