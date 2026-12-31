package com.starpivot.mcp.wms.dal;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

/**
 * WMS 只读仓储。
 *
 * <p>只读由两层保证：① 数据库账号 {@code starpivot_mock_ro} 在 MySQL 侧只有 SELECT；
 * ② 本类不提供任何 insert / update / delete 方法。SQL 全部使用 {@code ?} 绑定参数，不拼字符串。
 *
 * <p>所有查询都按业务主键精确匹配：批号是 WMS 里唯一的批次主键，本包不支持前缀、模糊或相似度查询。
 */
@Repository
public class WmsReadOnlyRepository {

    private static final RowMapper<Rows.BatchRow> BATCH_MAPPER = (rs, rowNum) -> new Rows.BatchRow(
            rs.getString("batch_no"),
            rs.getString("material_code"),
            rs.getString("material_type"),
            rs.getString("supplier_code"),
            rs.getString("production_date"),
            rs.getString("received_date"),
            rs.getString("expiry_date"),
            rs.getString("inspection_no"),
            rs.getString("inspection_state"),
            rs.getString("source_doc_type"),
            rs.getString("source_doc_no"),
            rs.getString("remark"));

    private static final RowMapper<Rows.StockRow> STOCK_MAPPER = (rs, rowNum) -> new Rows.StockRow(
            rs.getString("stock_id"),
            rs.getString("batch_no"),
            rs.getString("warehouse_code"),
            rs.getString("location_code"),
            rs.getBigDecimal("available_qty"),
            rs.getBigDecimal("frozen_qty"),
            rs.getBigDecimal("in_inspection_qty"),
            rs.getString("qty_unit"),
            rs.getString("stock_status"),
            rs.getString("updated_at"));

    private static final RowMapper<Rows.HistoryRow> HISTORY_MAPPER = (rs, rowNum) -> new Rows.HistoryRow(
            rs.getString("record_id"),
            rs.getString("batch_no"),
            rs.getString("doc_type"),
            rs.getString("doc_no"),
            rs.getString("direction"),
            rs.getBigDecimal("qty"),
            rs.getString("qty_unit"),
            rs.getString("biz_time"),
            rs.getString("related_work_order_no"),
            rs.getString("related_order_no"),
            rs.getString("warehouse_code"),
            rs.getString("location_code"),
            rs.getString("operator_code"),
            rs.getString("remark"));

    private static final RowMapper<Rows.FreezeRow> FREEZE_MAPPER = (rs, rowNum) -> new Rows.FreezeRow(
            rs.getString("freeze_no"),
            rs.getString("batch_no"),
            rs.getString("freeze_reason"),
            rs.getString("freeze_time"),
            rs.getString("freeze_by"),
            rs.getString("freeze_status"),
            rs.getString("release_time"),
            rs.getString("release_reason"),
            rs.getString("related_doc_no"));

    private static final RowMapper<Rows.KeyContractRow> KEY_CONTRACT_MAPPER = (rs, rowNum) ->
            new Rows.KeyContractRow(
                    rs.getString("key_type"),
                    rs.getString("key_value"),
                    rs.getString("owner_system"),
                    rs.getString("filled_by_task"),
                    rs.getString("note"));

    private static final RowMapper<Rows.DirtyLogRow> DIRTY_MAPPER = (rs, rowNum) -> new Rows.DirtyLogRow(
            rs.getString("dirty_id"),
            rs.getString("table_name"),
            rs.getString("record_key"),
            rs.getString("field_name"),
            rs.getString("dirty_type"),
            rs.getString("raw_value"),
            rs.getString("expected_behavior"),
            rs.getString("handling_task"));

    private static final String BATCH_COLUMNS = "batch_no, material_code, material_type, supplier_code, "
            + "production_date, received_date, expiry_date, inspection_no, inspection_state, "
            + "source_doc_type, source_doc_no, remark";

    private final JdbcTemplate jdbcTemplate;

    public WmsReadOnlyRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    // ---------------------------------------------------------------- 批次

    public Optional<Rows.BatchRow> findBatch(String batchNo) {
        List<Rows.BatchRow> rows = jdbcTemplate.query(
                "SELECT " + BATCH_COLUMNS + " FROM wms_batch WHERE batch_no = ?", BATCH_MAPPER, batchNo);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    // ---------------------------------------------------------------- 库存

    /** 按库位逐条返回；同批多条不合并（WMS-D-040）。 */
    public List<Rows.StockRow> listStocks(String batchNo) {
        return jdbcTemplate.query(
                "SELECT stock_id, batch_no, warehouse_code, location_code, available_qty, frozen_qty, "
                        + "in_inspection_qty, qty_unit, stock_status, updated_at "
                        + "FROM wms_batch_stock WHERE batch_no = ? ORDER BY stock_id",
                STOCK_MAPPER, batchNo);
    }

    /**
     * 按物料取全部批次主数据（物料编码精确匹配），批号升序。
     *
     * <p>物料级查询只做「把同一物料的批次列出来」，不做名称/规格/前缀匹配：WMS 只认编码。
     */
    public List<Rows.BatchRow> listBatchesByMaterial(String materialCode) {
        return jdbcTemplate.query(
                "SELECT " + BATCH_COLUMNS + " FROM wms_batch WHERE material_code = ? ORDER BY batch_no",
                BATCH_MAPPER, materialCode);
    }

    /**
     * 按物料取全部库存行（JOIN 批次主数据），批号 + 库存号升序。
     *
     * <p>孤儿库存（批次主数据不存在的行，WMS-D-032）不会出现在结果里：物料级汇总不得把
     * 「查不到物料的库存行」算进任何物料。同批多库位/重复行逐条返回，不在这里合并。
     */
    public List<Rows.StockRow> listStocksByMaterial(String materialCode) {
        return jdbcTemplate.query(
                "SELECT s.stock_id, s.batch_no, s.warehouse_code, s.location_code, s.available_qty, "
                        + "s.frozen_qty, s.in_inspection_qty, s.qty_unit, s.stock_status, s.updated_at "
                        + "FROM wms_batch_stock s JOIN wms_batch b ON b.batch_no = s.batch_no "
                        + "WHERE b.material_code = ? ORDER BY s.batch_no, s.stock_id",
                STOCK_MAPPER, materialCode);
    }

    /** 按物料取冻结记录（JOIN 批次主数据），冻结单号升序。 */
    public List<Rows.FreezeRow> listFreezesByMaterial(String materialCode) {
        return jdbcTemplate.query(
                "SELECT f.freeze_no, f.batch_no, f.freeze_reason, f.freeze_time, f.freeze_by, "
                        + "f.freeze_status, f.release_time, f.release_reason, f.related_doc_no "
                        + "FROM wms_freeze_record f JOIN wms_batch b ON b.batch_no = f.batch_no "
                        + "WHERE b.material_code = ? ORDER BY f.freeze_no",
                FREEZE_MAPPER, materialCode);
    }

    // ---------------------------------------------------------------- 履历

    public int countHistory(String batchNo) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM wms_batch_history WHERE batch_no = ?", Integer.class, batchNo);
        return count == null ? 0 : count;
    }

    /** 时间升序，NULL 时间排最后（不能替缺失时间排位置）。 */
    public List<Rows.HistoryRow> listHistory(String batchNo, int limit) {
        return jdbcTemplate.query(
                "SELECT record_id, batch_no, doc_type, doc_no, direction, qty, qty_unit, biz_time, "
                        + "related_work_order_no, related_order_no, warehouse_code, location_code, "
                        + "operator_code, remark "
                        + "FROM wms_batch_history WHERE batch_no = ? "
                        + "ORDER BY (biz_time IS NULL), biz_time, record_id LIMIT ?",
                HISTORY_MAPPER, batchNo, limit);
    }

    // ---------------------------------------------------------------- 冻结

    public List<Rows.FreezeRow> listFreezes(String batchNo) {
        return jdbcTemplate.query(
                "SELECT freeze_no, batch_no, freeze_reason, freeze_time, freeze_by, freeze_status, "
                        + "release_time, release_reason, related_doc_no "
                        + "FROM wms_freeze_record WHERE batch_no = ? ORDER BY freeze_no",
                FREEZE_MAPPER, batchNo);
    }

    // ---------------------------------------------------------------- 契约号

    /** 目前只有 inspection_iqc 一类；QMS 结论由 T13 按这批契约号补齐。 */
    public Optional<Rows.KeyContractRow> findKeyContract(String inspectionNo) {
        List<Rows.KeyContractRow> rows = jdbcTemplate.query(
                "SELECT key_type, key_value, owner_system, filled_by_task, note FROM wms_key_contract "
                        + "WHERE key_type = 'inspection_iqc' AND key_value = ?",
                KEY_CONTRACT_MAPPER, inspectionNo);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    // ---------------------------------------------------------------- 脏数据登记

    /** 按 record_key 精确取回（批号、履历 record_id、冻结单号都可能出现在这里）。 */
    public List<Rows.DirtyLogRow> listDirtyLogs(List<String> recordKeys) {
        List<String> keys = recordKeys == null ? List.of() : recordKeys.stream()
                .filter(key -> key != null && !key.isBlank())
                .distinct()
                .toList();
        if (keys.isEmpty()) {
            return List.of();
        }
        String placeholders = String.join(",", Collections.nCopies(keys.size(), "?"));
        String sql = "SELECT dirty_id, table_name, record_key, field_name, dirty_type, raw_value, "
                + "expected_behavior, handling_task FROM wms_dirty_log "
                + "WHERE record_key IN (" + placeholders + ") ORDER BY dirty_id";
        List<Object> args = new ArrayList<>(keys);
        return jdbcTemplate.query(sql, DIRTY_MAPPER, args.toArray());
    }

    /** 按 record_key 前缀取回：用于「B20261117005（两条库存记录）」这类带说明后缀的登记项。 */
    public List<Rows.DirtyLogRow> listDirtyLogsByPrefix(String prefix) {
        if (prefix == null || prefix.isBlank()) {
            return List.of();
        }
        return jdbcTemplate.query(
                "SELECT dirty_id, table_name, record_key, field_name, dirty_type, raw_value, "
                        + "expected_behavior, handling_task FROM wms_dirty_log "
                        + "WHERE record_key LIKE CONCAT(?, '%') ORDER BY dirty_id",
                DIRTY_MAPPER, prefix);
    }

    // ---------------------------------------------------------------- 健康检查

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

    public int countBatches() {
        return count("SELECT COUNT(*) FROM wms_batch");
    }

    public int countStocks() {
        return count("SELECT COUNT(*) FROM wms_batch_stock");
    }

    public int countAllHistory() {
        return count("SELECT COUNT(*) FROM wms_batch_history");
    }

    public int countFreezes() {
        return count("SELECT COUNT(*) FROM wms_freeze_record");
    }

    public int countKeyContracts() {
        return count("SELECT COUNT(*) FROM wms_key_contract");
    }

    public int countDirtyLogs() {
        return count("SELECT COUNT(*) FROM wms_dirty_log");
    }

    private int count(String sql) {
        Integer value = jdbcTemplate.queryForObject(sql, Integer.class);
        return value == null ? 0 : value;
    }

}
