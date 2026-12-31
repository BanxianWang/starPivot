package com.starpivot.mcp.mes.dal;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * MES 模拟库只读仓储。
 *
 * <p><b>只读的双重保证</b>：① 本类只有查询方法，没有任何 INSERT/UPDATE/DELETE；
 * ② 连接账号 {@code starpivot_mock_ro} 在数据库侧仅有 SELECT 权限，越权写入会被 MySQL 拒绝。
 *
 * <p><b>SQL 纪律</b>：全部使用 {@code ?} 占位符参数绑定，禁止字符串拼接，杜绝注入。
 */
@Repository
public class MesReadOnlyRepository {

    private static final String SELECT_WORK_ORDER = """
            SELECT work_order_no, so_no, material_code, material_desc, routing_id,
                   plan_qty, qty_unit, plan_start_time, plan_end_time,
                   actual_start_time, actual_end_time, status, line_code, priority, remark
              FROM mes_work_order
             WHERE work_order_no = ?
            """;

    private static final String SELECT_ROUTING = """
            SELECT routing_id, material_code, version, effective_from, effective_to, status
              FROM mes_routing
             WHERE routing_id = ?
            """;

    private static final String SELECT_ROUTING_STEPS = """
            SELECT step_no, operation_code, operation_name, work_center,
                   standard_time_min, setup_time_min, is_inspection
              FROM mes_routing_step
             WHERE routing_id = ?
             ORDER BY step_no
            """;

    private static final String SELECT_REPORTS = """
            SELECT report_id, step_no, report_qty, qty_unit, good_qty, defect_qty, report_time,
                   operator_code, equipment_code, shift, report_status
              FROM mes_work_report
             WHERE work_order_no = ?
             ORDER BY step_no, report_id
            """;

    private static final String SELECT_DEFECTS = """
            SELECT defect_id, step_no, defect_code, defect_desc, defect_qty, qty_unit, found_time,
                   batch_no, inspection_no, disposition, owner_dept
              FROM mes_defect_record
             WHERE work_order_no = ?
             ORDER BY defect_id
            """;

    /** 本工单自身 + 其报工记录 + 其不良记录，三类登记一次取回。 */
    private static final String SELECT_DIRTY_LOGS = """
            SELECT dirty_id, table_name, record_key, field_name, dirty_type,
                   raw_value, expected_behavior, handling_task
              FROM mes_dirty_log
             WHERE record_key = ?
                OR record_key IN (SELECT report_id FROM mes_work_report WHERE work_order_no = ?)
                OR record_key IN (SELECT defect_id FROM mes_defect_record WHERE work_order_no = ?)
             ORDER BY dirty_id
            """;

    private static final String SELECT_MATERIAL_CODES = """
            SELECT key_value FROM mock_key_contract WHERE key_type = 'material'
            """;

    /**
     * 按登记键批量取脏数据登记。{@code mes_dirty_log.record_key} 的取值约定：
     * 工单号（mes_work_order）、报工号（mes_work_report）、不良号（mes_defect_record）、
     * 路线工序（{@code R-03/OP30} 这种 {@code routing_id/operation_code} 形式）。
     */
    private static final String SELECT_DIRTY_LOGS_BY_KEYS_TEMPLATE = """
            SELECT dirty_id, table_name, record_key, field_name, dirty_type,
                   raw_value, expected_behavior, handling_task
              FROM mes_dirty_log
             WHERE record_key IN (%s)
             ORDER BY dirty_id
            """;

    private static final String SELECT_DISTINCT_UNITS = """
            SELECT DISTINCT qty_unit FROM mes_work_report WHERE work_order_no = ?
            """;

    /**
     * 工单列表的计数语句。动态条件只拼接固定的条件片段，值一律走 {@code ?} 占位符；
     * 不对工单号/物料编码做 LIKE，也不按日期字符串做前缀比较。
     */
    private static final String SELECT_WORK_ORDERS_COUNT = """
            SELECT COUNT(*) FROM mes_work_order w
            """;

    /**
     * 工单列表查询语句。{@code plan_start_time} 是 VARCHAR 且形如 {@code 2026-11-18T08:00:00+08:00}，
     * 所以日期过滤取前 10 位的日期部分做闭区间比较；{@code LIMIT} 由调用方以参数绑定，绝不拼数字。
     * {@code registered_issue_count} 只统计 {@code record_key} 等于工单号本身的脏数据登记。
     */
    private static final String SELECT_WORK_ORDERS_LIST = """
            SELECT w.work_order_no, w.so_no, w.material_code, w.material_desc, w.routing_id,
                   w.plan_qty, w.qty_unit, w.plan_start_time, w.plan_end_time,
                   w.actual_start_time, w.actual_end_time, w.status, w.line_code, w.priority, w.remark,
                   (SELECT COUNT(*) FROM mes_dirty_log d
                     WHERE d.record_key = w.work_order_no) AS registered_issue_count
              FROM mes_work_order w
            """;

    private final JdbcTemplate jdbcTemplate;

    public MesReadOnlyRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Optional<Rows.WorkOrderRow> findWorkOrder(String workOrderNo) {
        List<Rows.WorkOrderRow> rows = jdbcTemplate.query(SELECT_WORK_ORDER, WORK_ORDER_MAPPER, workOrderNo);
        return rows.stream().findFirst();
    }

    public Optional<Rows.RoutingRow> findRouting(String routingId) {
        if (routingId == null || routingId.isBlank()) {
            return Optional.empty();
        }
        List<Rows.RoutingRow> rows = jdbcTemplate.query(SELECT_ROUTING, ROUTING_MAPPER, routingId);
        return rows.stream().findFirst();
    }

    public List<Rows.RoutingStepRow> listRoutingSteps(String routingId) {
        if (routingId == null || routingId.isBlank()) {
            return List.of();
        }
        return jdbcTemplate.query(SELECT_ROUTING_STEPS, ROUTING_STEP_MAPPER, routingId);
    }

    public List<Rows.ReportRow> listReports(String workOrderNo) {
        return jdbcTemplate.query(SELECT_REPORTS, REPORT_MAPPER, workOrderNo);
    }

    public List<Rows.DefectRow> listDefects(String workOrderNo) {
        return jdbcTemplate.query(SELECT_DEFECTS, DEFECT_MAPPER, workOrderNo);
    }

    public List<Rows.DirtyLogRow> listDirtyLogs(String workOrderNo) {
        return jdbcTemplate.query(SELECT_DIRTY_LOGS, DIRTY_LOG_MAPPER, workOrderNo, workOrderNo, workOrderNo);
    }

    public List<String> listContractMaterialCodes() {
        return jdbcTemplate.queryForList(SELECT_MATERIAL_CODES, String.class);
    }

    public List<String> listReportUnits(String workOrderNo) {
        return jdbcTemplate.queryForList(SELECT_DISTINCT_UNITS, String.class, workOrderNo);
    }

    /**
     * 按登记键批量取脏数据登记。空集合直接返回空列表——不拼 {@code IN ()}，
     * 也不回退成全表扫描。
     */
    public List<Rows.DirtyLogRow> listDirtyLogsByKeys(List<String> keys) {
        if (keys == null || keys.isEmpty()) {
            return List.of();
        }
        String placeholders = String.join(",", java.util.Collections.nCopies(keys.size(), "?"));
        String sql = String.format(SELECT_DIRTY_LOGS_BY_KEYS_TEMPLATE, placeholders);
        return jdbcTemplate.query(sql, DIRTY_LOG_MAPPER, keys.toArray());
    }

    // ------------------------------------------------- 工单列表（只读，无任何写语句）

    /**
     * 计数与列表共用同一套过滤条件，避免「total 和 items 用了不同 WHERE」导致统计与返回不一致。
     * 任一字段为 null 表示该维度不过滤；{@code dateFrom}/{@code dateTo} 均是已校验的
     * {@code YYYY-MM-DD}，按 {@code plan_start_time} 的日期部分做闭区间比较。
     */
    public record WorkOrderListFilter(
            String dateFrom,
            String dateTo,
            String materialCode,
            String status
    ) {
        public boolean isEmpty() {
            return dateFrom == null && dateTo == null && materialCode == null && status == null;
        }
    }

    /** 命中总数（与 {@link #listWorkOrders} 同一套 WHERE，不受 limit 影响）。 */
    public int countWorkOrders(WorkOrderListFilter filter) {
        List<Object> params = new ArrayList<>();
        String sql = SELECT_WORK_ORDERS_COUNT + buildWorkOrderWhere(filter, params);
        Long total = jdbcTemplate.queryForObject(sql, Long.class, params.toArray());
        return total == null ? 0 : total.intValue();
    }

    /**
     * 工单列表，固定按工单号升序（顺序稳定，便于模型顺着结果确认真实完整单号）。
     * {@code limit} 已由上层校验为 1..50，这里仍以参数绑定，绝不把数字拼进 SQL。
     */
    public List<Rows.WorkOrderListRow> listWorkOrders(WorkOrderListFilter filter, int limit) {
        List<Object> params = new ArrayList<>();
        String sql = SELECT_WORK_ORDERS_LIST
                + buildWorkOrderWhere(filter, params)
                + " ORDER BY w.work_order_no ASC LIMIT ?";
        params.add(limit);
        return jdbcTemplate.query(sql, WORK_ORDER_LIST_MAPPER, params.toArray());
    }

    /**
     * 只拼接结构固定的条件片段，所有值按顺序放进 params，交由 JdbcTemplate 绑定为 {@code ?}。
     * 数据库内部不做前缀/模糊匹配：等值比较只有 {@code =}。
     */
    private static String buildWorkOrderWhere(WorkOrderListFilter filter, List<Object> params) {
        if (filter == null || filter.isEmpty()) {
            return "";
        }
        List<String> clauses = new ArrayList<>();
        if (filter.dateFrom() != null) {
            clauses.add("SUBSTRING(w.plan_start_time, 1, 10) >= ?");
            params.add(filter.dateFrom());
        }
        if (filter.dateTo() != null) {
            clauses.add("SUBSTRING(w.plan_start_time, 1, 10) <= ?");
            params.add(filter.dateTo());
        }
        if (filter.materialCode() != null) {
            clauses.add("w.material_code = ?");
            params.add(filter.materialCode());
        }
        if (filter.status() != null) {
            clauses.add("w.status = ?");
            params.add(filter.status());
        }
        return clauses.isEmpty() ? "" : " WHERE " + String.join(" AND ", clauses);
    }

    // ---------------------------------------------------------------- mappers
    // 所有可空列一律用 getObject(col, Class)，让 NULL 保持为 null。

    private static final RowMapper<Rows.WorkOrderRow> WORK_ORDER_MAPPER = (rs, i) -> new Rows.WorkOrderRow(
            rs.getString("work_order_no"),
            rs.getString("so_no"),
            rs.getString("material_code"),
            rs.getString("material_desc"),
            rs.getString("routing_id"),
            rs.getBigDecimal("plan_qty"),
            rs.getString("qty_unit"),
            rs.getString("plan_start_time"),
            rs.getString("plan_end_time"),
            rs.getString("actual_start_time"),
            rs.getString("actual_end_time"),
            rs.getString("status"),
            rs.getString("line_code"),
            rs.getObject("priority", Integer.class),
            rs.getString("remark")
    );

    /** 复用单工单映射，再补上脏数据登记数；计数列一定非 NULL，故用 getInt。 */
    private static final RowMapper<Rows.WorkOrderListRow> WORK_ORDER_LIST_MAPPER = (rs, i) ->
            new Rows.WorkOrderListRow(
                    WORK_ORDER_MAPPER.mapRow(rs, i),
                    rs.getInt("registered_issue_count")
            );

    private static final RowMapper<Rows.RoutingRow> ROUTING_MAPPER = (rs, i) -> new Rows.RoutingRow(
            rs.getString("routing_id"),
            rs.getString("material_code"),
            rs.getString("version"),
            rs.getString("effective_from"),
            rs.getString("effective_to"),
            rs.getString("status")
    );

    private static final RowMapper<Rows.RoutingStepRow> ROUTING_STEP_MAPPER = (rs, i) -> new Rows.RoutingStepRow(
            rs.getInt("step_no"),
            rs.getString("operation_code"),
            rs.getString("operation_name"),
            rs.getString("work_center"),
            rs.getBigDecimal("standard_time_min"),
            rs.getBigDecimal("setup_time_min"),
            toBoolean(rs.getObject("is_inspection", Integer.class))
    );

    private static final RowMapper<Rows.ReportRow> REPORT_MAPPER = (rs, i) -> new Rows.ReportRow(
            rs.getString("report_id"),
            rs.getObject("step_no", Integer.class),
            rs.getBigDecimal("report_qty"),
            rs.getString("qty_unit"),
            rs.getBigDecimal("good_qty"),
            rs.getBigDecimal("defect_qty"),
            rs.getString("report_time"),
            rs.getString("operator_code"),
            rs.getString("equipment_code"),
            rs.getString("shift"),
            rs.getString("report_status")
    );

    private static final RowMapper<Rows.DefectRow> DEFECT_MAPPER = (rs, i) -> new Rows.DefectRow(
            rs.getString("defect_id"),
            rs.getObject("step_no", Integer.class),
            rs.getString("defect_code"),
            rs.getString("defect_desc"),
            rs.getBigDecimal("defect_qty"),
            rs.getString("qty_unit"),
            rs.getString("found_time"),
            rs.getString("batch_no"),
            rs.getString("inspection_no"),
            rs.getString("disposition"),
            rs.getString("owner_dept")
    );

    private static final RowMapper<Rows.DirtyLogRow> DIRTY_LOG_MAPPER = (rs, i) -> new Rows.DirtyLogRow(
            rs.getString("dirty_id"),
            rs.getString("table_name"),
            rs.getString("record_key"),
            rs.getString("field_name"),
            rs.getString("dirty_type"),
            rs.getString("raw_value"),
            rs.getString("expected_behavior"),
            rs.getString("handling_task")
    );

    private static Boolean toBoolean(Integer flag) {
        return flag == null ? null : flag != 0;
    }

    /** 便于在测试与自检脚本里确认连接目标。 */
    public String describeSchema() {
        try (var conn = jdbcTemplate.getDataSource().getConnection()) {
            return conn.getCatalog();
        } catch (SQLException e) {
            return null;
        }
    }

    /** 只读账号名，用于回填 source 信息。 */
    public String describeAccount() {
        try (var conn = jdbcTemplate.getDataSource().getConnection()) {
            return conn.getMetaData().getUserName();
        } catch (SQLException e) {
            return null;
        }
    }

}
