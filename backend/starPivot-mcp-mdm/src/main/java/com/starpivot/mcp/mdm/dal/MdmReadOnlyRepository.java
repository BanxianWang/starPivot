package com.starpivot.mcp.mdm.dal;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

/**
 * 映射源只读仓储：全部 SELECT，账号 starpivot_mock_ro 在 MySQL 侧仅有 SELECT。
 * 四个查询包不复制这里的逻辑，只读同一张 mdm_source / 同一批表（FR-26）。
 */
@Repository
public class MdmReadOnlyRepository {

    private static final RowMapper<Rows.SourceRow> SOURCE_MAPPER = (rs, i) -> new Rows.SourceRow(
            rs.getString("source_id"), rs.getString("version"), rs.getString("built_at"),
            rs.getInt("table_count"), rs.getString("note"));

    private static final RowMapper<Rows.MaterialRow> MATERIAL_MAPPER = (rs, i) -> new Rows.MaterialRow(
            rs.getString("material_code"), rs.getString("material_name"), rs.getString("canonical_unit"),
            rs.getString("status"), rs.getString("alias_of"), rs.getString("source_system"),
            rs.getString("source_key"), rs.getString("note"));

    private static final RowMapper<Rows.UnitRow> UNIT_MAPPER = (rs, i) -> new Rows.UnitRow(
            rs.getString("unit_raw"), rs.getString("canonical_unit"), rs.getString("kind"),
            rs.getBigDecimal("factor"), rs.getString("source_system"), rs.getString("source_key"),
            rs.getString("note"));

    private static final RowMapper<Rows.MaterialUnitConflictRow> UNIT_CONFLICT_MAPPER = (rs, i) ->
            new Rows.MaterialUnitConflictRow(rs.getString("material_code"), rs.getString("unit_canonical"),
                    rs.getString("unit_observed"), rs.getString("source_canonical"),
                    rs.getString("source_observed"), rs.getString("expected_behavior"));

    private static final RowMapper<Rows.BatchFormatRow> BATCH_MAPPER = (rs, i) -> new Rows.BatchFormatRow(
            rs.getString("batch_no"), rs.getString("material_code"), rs.getString("format_status"),
            rs.getString("source_system"), rs.getString("source_key"), rs.getString("note"));

    private static final RowMapper<Rows.ContractRow> CONTRACT_MAPPER = (rs, i) -> new Rows.ContractRow(
            rs.getString("inspection_no"), rs.getString("key_type"), rs.getString("owner_system"),
            rs.getString("batch_no"), rs.getString("contract_status"), rs.getInt("present"),
            rs.getString("note"));

    private static final RowMapper<Rows.ConflictRow> CONFLICT_MAPPER = (rs, i) -> new Rows.ConflictRow(
            rs.getString("conflict_id"), rs.getString("subject_type"), rs.getString("subject_key"),
            rs.getString("field_name"), rs.getString("value_a"), rs.getString("source_a"),
            rs.getString("value_b"), rs.getString("source_b"), rs.getString("expected_behavior"),
            rs.getString("status"), rs.getString("note"));

    private final JdbcTemplate jdbcTemplate;

    public MdmReadOnlyRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Optional<Rows.SourceRow> findSource() {
        List<Rows.SourceRow> rows = jdbcTemplate.query(
                "SELECT source_id, version, built_at, table_count, note FROM mdm_source ORDER BY source_id LIMIT 1",
                SOURCE_MAPPER);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    /** 物料：编码精确匹配（去空白后大写，MySQL 排序规则本身大小写不敏感）。 */
    public Optional<Rows.MaterialRow> findMaterial(String materialCode) {
        List<Rows.MaterialRow> rows = jdbcTemplate.query(
                "SELECT material_code, material_name, canonical_unit, status, alias_of, source_system, "
                        + "source_key, note FROM mdm_material WHERE material_code = ?", MATERIAL_MAPPER, materialCode);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    /** 别名反查：哪些物料的 alias_of 指向该编码。 */
    public List<Rows.MaterialRow> findMaterialAliases(String canonicalCode) {
        return jdbcTemplate.query(
                "SELECT material_code, material_name, canonical_unit, status, alias_of, source_system, "
                        + "source_key, note FROM mdm_material WHERE alias_of = ? ORDER BY material_code",
                MATERIAL_MAPPER, canonicalCode);
    }

    public Optional<Rows.UnitRow> findUnit(String unitRaw) {
        List<Rows.UnitRow> rows = jdbcTemplate.query(
                "SELECT unit_raw, canonical_unit, kind, factor, source_system, source_key, note FROM mdm_unit "
                        + "WHERE unit_raw = ?", UNIT_MAPPER, unitRaw);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    public Optional<Rows.MaterialUnitConflictRow> findMaterialUnitConflict(String materialCode) {
        List<Rows.MaterialUnitConflictRow> rows = jdbcTemplate.query(
                "SELECT material_code, unit_canonical, unit_observed, source_canonical, source_observed, "
                        + "expected_behavior FROM mdm_material_unit_conflict WHERE material_code = ?",
                UNIT_CONFLICT_MAPPER, materialCode);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    public Optional<Rows.BatchFormatRow> findBatch(String batchNo) {
        List<Rows.BatchFormatRow> rows = jdbcTemplate.query(
                "SELECT batch_no, material_code, format_status, source_system, source_key, note FROM mdm_batch_format "
                        + "WHERE batch_no = ?", BATCH_MAPPER, batchNo);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    public Optional<Rows.ContractRow> findContract(String inspectionNo) {
        List<Rows.ContractRow> rows = jdbcTemplate.query(
                "SELECT inspection_no, key_type, owner_system, batch_no, contract_status, present, note "
                        + "FROM mdm_inspection_contract WHERE inspection_no = ?", CONTRACT_MAPPER, inspectionNo);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    /** 按主体取登记冲突：subject_key 精确匹配或该主体的别名（如 SA-1102A → SA-1102）。 */
    public List<Rows.ConflictRow> findConflicts(String subjectType, List<String> subjectKeys) {
        if (subjectKeys == null || subjectKeys.isEmpty()) {
            return List.of();
        }
        String placeholders = String.join(",", java.util.Collections.nCopies(subjectKeys.size(), "?"));
        List<Object> args = new java.util.ArrayList<>();
        args.add(subjectType);
        args.addAll(subjectKeys);
        return jdbcTemplate.query(
                "SELECT conflict_id, subject_type, subject_key, field_name, value_a, source_a, value_b, source_b, "
                        + "expected_behavior, status, note FROM mdm_conflict "
                        + "WHERE subject_type = ? AND subject_key IN (" + placeholders + ") ORDER BY conflict_id",
                CONFLICT_MAPPER, args.toArray());
    }

    public java.util.Map<String, Integer> counts() {
        java.util.Map<String, Integer> counts = new java.util.LinkedHashMap<>();
        for (String table : List.of("mdm_material", "mdm_unit", "mdm_material_unit_conflict",
                "mdm_batch_format", "mdm_inspection_contract", "mdm_conflict")) {
            Integer n = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
            counts.put(table, n == null ? 0 : n);
        }
        return counts;
    }

    public String describeSchema() {
        return jdbcTemplate.queryForObject("SELECT DATABASE()", String.class);
    }

    public String describeAccount() {
        return jdbcTemplate.queryForObject("SELECT CURRENT_USER()", String.class);
    }

}
