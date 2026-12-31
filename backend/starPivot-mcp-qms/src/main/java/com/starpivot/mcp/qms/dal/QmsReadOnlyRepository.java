package com.starpivot.mcp.qms.dal;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

/**
 * QMS 只读仓储。
 *
 * <p>只读由两层保证：① 数据库账号 {@code starpivot_mock_ro} 在 MySQL 侧只有 SELECT；
 * ② 本类不提供任何 insert / update / delete 方法。SQL 全部使用 {@code ?} 绑定参数，不拼值。
 *
 * <p>所有查询都按业务主键精确匹配：检验单号、工单号、不合格品单号、批次号都不支持前缀、模糊或相似度查询。
 */
@Repository
public class QmsReadOnlyRepository {

    private static final RowMapper<Rows.InspectionRow> INSPECTION_MAPPER = (rs, rowNum) ->
            new Rows.InspectionRow(
                    rs.getString("inspection_no"),
                    rs.getString("inspection_type"),
                    rs.getString("batch_no"),
                    rs.getString("material_code"),
                    rs.getString("supplier_code"),
                    rs.getString("work_order_no"),
                    (Integer) rs.getObject("step_no"),
                    rs.getBigDecimal("lot_qty"),
                    rs.getString("qty_unit"),
                    rs.getBigDecimal("sample_qty"),
                    rs.getString("judgment"),
                    rs.getString("inspector"),
                    rs.getString("inspection_time"),
                    rs.getString("source_doc_type"),
                    rs.getString("source_doc_no"),
                    rs.getString("remark"));

    private static final RowMapper<Rows.ItemRow> ITEM_MAPPER = (rs, rowNum) -> new Rows.ItemRow(
            rs.getString("item_id"),
            rs.getString("inspection_no"),
            (Integer) rs.getObject("item_seq"),
            rs.getString("item_name"),
            rs.getString("spec_text"),
            rs.getString("measured_value"),
            rs.getString("measured_unit"),
            rs.getString("item_result"),
            rs.getString("judged_by"),
            rs.getString("item_time"));

    private static final RowMapper<Rows.DefectRow> DEFECT_MAPPER = (rs, rowNum) -> new Rows.DefectRow(
            rs.getString("defect_id"),
            rs.getString("work_order_no"),
            (Integer) rs.getObject("step_no"),
            rs.getString("defect_code"),
            rs.getString("defect_desc"),
            rs.getBigDecimal("defect_qty"),
            rs.getString("qty_unit"),
            rs.getString("found_time"),
            rs.getString("batch_no"),
            rs.getString("inspection_no"),
            rs.getString("disposition"),
            rs.getString("owner_dept"),
            rs.getString("ncr_no"),
            rs.getString("remark"));

    private static final RowMapper<Rows.NcrRow> NCR_MAPPER = (rs, rowNum) -> new Rows.NcrRow(
            rs.getString("ncr_no"),
            rs.getString("source_type"),
            rs.getString("source_no"),
            rs.getString("batch_no"),
            rs.getString("work_order_no"),
            rs.getString("defect_desc"),
            rs.getString("disposition"),
            rs.getString("status"),
            rs.getString("owner_dept"),
            rs.getString("created_time"),
            rs.getString("closed_time"));

    private static final RowMapper<Rows.CapaRow> CAPA_MAPPER = (rs, rowNum) -> new Rows.CapaRow(
            rs.getString("capa_no"),
            rs.getString("ncr_no"),
            rs.getString("report_type"),
            rs.getString("problem_desc"),
            rs.getString("root_cause"),
            rs.getString("action"),
            rs.getString("verify_result"),
            rs.getString("status"),
            rs.getString("owner_dept"),
            rs.getString("created_date"),
            rs.getString("close_date"));

    private static final RowMapper<Rows.ConflictRow> CONFLICT_MAPPER = (rs, rowNum) ->
            new Rows.ConflictRow(
                    rs.getString("conflict_id"),
                    rs.getString("conflict_type"),
                    rs.getString("subject_type"),
                    rs.getString("subject_key"),
                    rs.getString("field_name"),
                    rs.getString("source_a_system"),
                    rs.getString("source_a_key"),
                    rs.getString("source_a_value"),
                    rs.getString("source_b_system"),
                    rs.getString("source_b_key"),
                    rs.getString("source_b_value"),
                    rs.getString("conflict_desc"),
                    rs.getString("fr15_expectation"),
                    rs.getString("test_case"),
                    rs.getString("related_dirty_id"),
                    rs.getString("status"),
                    rs.getString("registered_at"));

    private static final RowMapper<Rows.DirtyLogRow> DIRTY_MAPPER = (rs, rowNum) -> new Rows.DirtyLogRow(
            rs.getString("dirty_id"),
            rs.getString("table_name"),
            rs.getString("record_key"),
            rs.getString("field_name"),
            rs.getString("dirty_type"),
            rs.getString("raw_value"),
            rs.getString("expected_behavior"),
            rs.getString("handling_task"));

    private static final RowMapper<Rows.KeyContractRow> KEY_CONTRACT_MAPPER = (rs, rowNum) ->
            new Rows.KeyContractRow(
                    rs.getString("key_type"),
                    rs.getString("key_value"),
                    rs.getString("owner_system"),
                    rs.getString("filled_by_task"),
                    rs.getInt("present"),
                    rs.getString("note"));

    private static final String INSPECTION_COLUMNS = "inspection_no, inspection_type, batch_no, "
            + "material_code, supplier_code, work_order_no, step_no, lot_qty, qty_unit, sample_qty, "
            + "judgment, inspector, inspection_time, source_doc_type, source_doc_no, remark";

    private final JdbcTemplate jdbcTemplate;

    public QmsReadOnlyRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    // ---------------------------------------------------------------- 检验单

    public Optional<Rows.InspectionRow> findInspection(String inspectionNo) {
        List<Rows.InspectionRow> rows = jdbcTemplate.query(
                "SELECT " + INSPECTION_COLUMNS + " FROM qms_inspection WHERE inspection_no = ?",
                INSPECTION_MAPPER, inspectionNo);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    /** 某批次的全部来料检验单（正常一条；一号两批的登记册场景可能出现多条，逐条返回不合并）。 */
    public List<Rows.InspectionRow> listInspectionsByBatch(String batchNo) {
        return jdbcTemplate.query(
                "SELECT " + INSPECTION_COLUMNS + " FROM qms_inspection WHERE batch_no = ? "
                        + "ORDER BY inspection_type, inspection_no",
                INSPECTION_MAPPER, batchNo);
    }

    /** 某工单的制程检验单，按工序号升序。 */
    public List<Rows.InspectionRow> listIpqcByWorkOrder(String workOrderNo) {
        return jdbcTemplate.query(
                "SELECT " + INSPECTION_COLUMNS + " FROM qms_inspection "
                        + "WHERE work_order_no = ? AND inspection_type = 'IPQC' "
                        + "ORDER BY step_no, inspection_no",
                INSPECTION_MAPPER, workOrderNo);
    }

    // ---------------------------------------------------------------- 检验项目

    public List<Rows.ItemRow> listItems(String inspectionNo) {
        return jdbcTemplate.query(
                "SELECT item_id, inspection_no, item_seq, item_name, spec_text, measured_value, "
                        + "measured_unit, item_result, judged_by, item_time "
                        + "FROM qms_inspection_item WHERE inspection_no = ? ORDER BY item_seq",
                ITEM_MAPPER, inspectionNo);
    }

    /** 批量取明细（按检验单号 IN 绑定），避免 N+1。 */
    public List<Rows.ItemRow> listItems(List<String> inspectionNos) {
        List<String> keys = cleanKeys(inspectionNos);
        if (keys.isEmpty()) {
            return List.of();
        }
        String sql = "SELECT item_id, inspection_no, item_seq, item_name, spec_text, measured_value, "
                + "measured_unit, item_result, judged_by, item_time FROM qms_inspection_item "
                + "WHERE inspection_no IN (" + placeholders(keys.size()) + ") "
                + "ORDER BY inspection_no, item_seq";
        return jdbcTemplate.query(sql, ITEM_MAPPER, keys.toArray());
    }

    // ---------------------------------------------------------------- 制程不良

    /** 按工单取不良；stepNo 为空则取全工序。 */
    public List<Rows.DefectRow> listDefects(String workOrderNo, Integer stepNo) {
        if (stepNo == null) {
            return jdbcTemplate.query(
                    "SELECT defect_id, work_order_no, step_no, defect_code, defect_desc, defect_qty, "
                            + "qty_unit, found_time, batch_no, inspection_no, disposition, owner_dept, "
                            + "ncr_no, remark FROM qms_process_defect WHERE work_order_no = ? "
                            + "ORDER BY step_no, defect_id",
                    DEFECT_MAPPER, workOrderNo);
        }
        return jdbcTemplate.query(
                "SELECT defect_id, work_order_no, step_no, defect_code, defect_desc, defect_qty, "
                        + "qty_unit, found_time, batch_no, inspection_no, disposition, owner_dept, "
                        + "ncr_no, remark FROM qms_process_defect WHERE work_order_no = ? AND step_no = ? "
                        + "ORDER BY defect_id",
                DEFECT_MAPPER, workOrderNo, stepNo);
    }

    // ---------------------------------------------------------------- 不合格品单

    public Optional<Rows.NcrRow> findNcr(String ncrNo) {
        List<Rows.NcrRow> rows = jdbcTemplate.query(
                "SELECT ncr_no, source_type, source_no, batch_no, work_order_no, defect_desc, "
                        + "disposition, status, owner_dept, created_time, closed_time "
                        + "FROM qms_ncr WHERE ncr_no = ?",
                NCR_MAPPER, ncrNo);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    /** 按批次 / 工单过滤；两者都为空时返回空（不允许无条件扫全表）。 */
    public List<Rows.NcrRow> listNcrs(String batchNo, String workOrderNo) {
        StringBuilder sql = new StringBuilder(
                "SELECT ncr_no, source_type, source_no, batch_no, work_order_no, defect_desc, "
                        + "disposition, status, owner_dept, created_time, closed_time FROM qms_ncr WHERE 1 = 1");
        List<Object> args = new ArrayList<>();
        if (batchNo != null) {
            sql.append(" AND batch_no = ?");
            args.add(batchNo);
        }
        if (workOrderNo != null) {
            sql.append(" AND work_order_no = ?");
            args.add(workOrderNo);
        }
        if (args.isEmpty()) {
            return List.of();
        }
        sql.append(" ORDER BY ncr_no");
        return jdbcTemplate.query(sql.toString(), NCR_MAPPER, args.toArray());
    }

    // ---------------------------------------------------------------- CAPA

    public List<Rows.CapaRow> listCapas(List<String> ncrNos) {
        List<String> keys = cleanKeys(ncrNos);
        if (keys.isEmpty()) {
            return List.of();
        }
        String sql = "SELECT capa_no, ncr_no, report_type, problem_desc, root_cause, action, "
                + "verify_result, status, owner_dept, created_date, close_date FROM qms_capa "
                + "WHERE ncr_no IN (" + placeholders(keys.size()) + ") ORDER BY capa_no";
        return jdbcTemplate.query(sql, CAPA_MAPPER, keys.toArray());
    }

    // ---------------------------------------------------------------- 冲突登记册

    /** 按冲突主体键取回 FR-15 样本；subject_key 是批次 / 工单 / 检验单 / 不良号 / NCR 号。 */
    public List<Rows.ConflictRow> listConflicts(List<String> subjectKeys) {
        List<String> keys = cleanKeys(subjectKeys);
        if (keys.isEmpty()) {
            return List.of();
        }
        String sql = "SELECT conflict_id, conflict_type, subject_type, subject_key, field_name, "
                + "source_a_system, source_a_key, source_a_value, source_b_system, source_b_key, "
                + "source_b_value, conflict_desc, fr15_expectation, test_case, related_dirty_id, "
                + "status, registered_at FROM qms_conflict_catalog "
                + "WHERE subject_key IN (" + placeholders(keys.size()) + ") ORDER BY conflict_id";
        return jdbcTemplate.query(sql, CONFLICT_MAPPER, keys.toArray());
    }

    // ---------------------------------------------------------------- 契约号

    public List<Rows.KeyContractRow> listKeyContracts(List<String> inspectionNos) {
        List<String> keys = cleanKeys(inspectionNos);
        if (keys.isEmpty()) {
            return List.of();
        }
        String sql = "SELECT key_type, key_value, owner_system, filled_by_task, present, note "
                + "FROM qms_key_contract WHERE key_value IN (" + placeholders(keys.size()) + ") "
                + "ORDER BY key_type, key_value";
        return jdbcTemplate.query(sql, KEY_CONTRACT_MAPPER, keys.toArray());
    }

    // ---------------------------------------------------------------- 脏数据登记

    public List<Rows.DirtyLogRow> listDirtyLogs(List<String> recordKeys) {
        List<String> keys = cleanKeys(recordKeys);
        if (keys.isEmpty()) {
            return List.of();
        }
        String sql = "SELECT dirty_id, table_name, record_key, field_name, dirty_type, raw_value, "
                + "expected_behavior, handling_task FROM qms_dirty_log "
                + "WHERE record_key IN (" + placeholders(keys.size()) + ") ORDER BY dirty_id";
        return jdbcTemplate.query(sql, DIRTY_MAPPER, keys.toArray());
    }

    /** 按 record_key 前缀取回：用于「IQC-2026-0008-03」这类明细键与带说明后缀的登记项。 */
    public List<Rows.DirtyLogRow> listDirtyLogsByPrefix(String prefix) {
        if (prefix == null || prefix.isBlank()) {
            return List.of();
        }
        return jdbcTemplate.query(
                "SELECT dirty_id, table_name, record_key, field_name, dirty_type, raw_value, "
                        + "expected_behavior, handling_task FROM qms_dirty_log "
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

    public int countInspections() {
        return count("SELECT COUNT(*) FROM qms_inspection");
    }

    public int countInspectionItems() {
        return count("SELECT COUNT(*) FROM qms_inspection_item");
    }

    public int countProcessDefects() {
        return count("SELECT COUNT(*) FROM qms_process_defect");
    }

    public int countNcrs() {
        return count("SELECT COUNT(*) FROM qms_ncr");
    }

    public int countCapas() {
        return count("SELECT COUNT(*) FROM qms_capa");
    }

    public int countConflictCatalog() {
        return count("SELECT COUNT(*) FROM qms_conflict_catalog");
    }

    public int countDirtyLogs() {
        return count("SELECT COUNT(*) FROM qms_dirty_log");
    }

    public int countKeyContracts() {
        return count("SELECT COUNT(*) FROM qms_key_contract");
    }

    private int count(String sql) {
        Integer value = jdbcTemplate.queryForObject(sql, Integer.class);
        return value == null ? 0 : value;
    }

    // ---------------------------------------------------------------- 工具

    private static List<String> cleanKeys(List<String> keys) {
        if (keys == null) {
            return List.of();
        }
        return keys.stream()
                .filter(key -> key != null && !key.isBlank())
                .distinct()
                .toList();
    }

    private static String placeholders(int size) {
        return String.join(",", Collections.nCopies(size, "?"));
    }

    // 仅为便于排查：给出本仓储覆盖的表清单（健康检查与文档共用）。
    public static List<String> tables() {
        return Arrays.asList("qms_inspection", "qms_inspection_item", "qms_process_defect",
                "qms_ncr", "qms_capa", "qms_conflict_catalog", "qms_dirty_log", "qms_key_contract");
    }

}
