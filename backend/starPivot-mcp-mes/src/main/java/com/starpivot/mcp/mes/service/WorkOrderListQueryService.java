package com.starpivot.mcp.mes.service;

import com.starpivot.mcp.mes.dal.MesReadOnlyRepository;
import com.starpivot.mcp.mes.dal.Rows;
import com.starpivot.mcp.mes.dto.WorkOrderListView;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 工单列表查询（只读）。
 *
 * <p>存在的唯一理由：单工单工具（mes_get_work_order）要求完整工单号，而用户手上常常只有日期
 * 或物料。本服务按「日期区间 / 完整物料编码 / 状态」列候选，把真实完整单号交给结果去确认，
 * 而不是让模型猜编号。因此这里的过滤一律是**精确**语义：日期只按 {@code plan_start_time}
 * 的日期部分做闭区间比较，物料编码只做等值比较，绝不引入 LIKE、前缀或模糊匹配。
 *
 * <p><b>不做的事</b>：不补默认值（null 保持 null）、不拼工单号、不把参数错误说成「没有数据」。
 */
@Service
public class WorkOrderListQueryService {

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private static final int DEFAULT_LIMIT = 20;
    private static final int MAX_LIMIT = 50;

    private static final List<String> STATUS_VALUES =
            List.of("CREATED", "RELEASED", "IN_PROGRESS", "FINISHED", "CLOSED");
    private static final Set<String> ALLOWED_STATUS = Set.copyOf(STATUS_VALUES);

    private static final List<String> SOURCE_TABLES = List.of("mes_work_order", "mes_dirty_log");
    private static final String ORDER_BY = "workOrderNo ASC";

    private static final Pattern DATE_PATTERN = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");

    private final MesReadOnlyRepository repository;

    public WorkOrderListQueryService(MesReadOnlyRepository repository) {
        this.repository = repository;
    }

    // ------------------------------------------------------------------ 入口

    public WorkOrderListView.Result listWorkOrders(String rawDateFrom,
                                                   String rawDateTo,
                                                   String rawMaterialCode,
                                                   String rawStatus,
                                                   Integer rawLimit) {
        // ---- 参数校验：任何一项不合法都直接返回结构化错误，不执行查询，
        //      以免把「参数写错了」误导成「MES 里没有这些工单」。
        String dateFrom = trimToNull(rawDateFrom);
        if (dateFrom != null) {
            String error = validateDate("dateFrom", dateFrom);
            if (error != null) {
                return errorResult(dateFrom, rawDateTo, rawMaterialCode, rawStatus, rawLimit, error);
            }
        }
        String dateTo = trimToNull(rawDateTo);
        if (dateTo != null) {
            String error = validateDate("dateTo", dateTo);
            if (error != null) {
                return errorResult(dateFrom, dateTo, rawMaterialCode, rawStatus, rawLimit, error);
            }
        }
        if (dateFrom != null && dateTo != null && LocalDate.parse(dateFrom).isAfter(LocalDate.parse(dateTo))) {
            return errorResult(dateFrom, dateTo, rawMaterialCode, rawStatus, rawLimit,
                    "参数非法：dateFrom（" + dateFrom + "）晚于 dateTo（" + dateTo + "）。"
                            + "日期区间是闭区间，起止可相等，但起点不能晚于终点。本次查询未执行。");
        }

        // 物料编码：去空格并转大写（MES 中编码大小写无意义），但仍是**完整编码等值匹配**。
        String materialCode = upperToNull(trimToNull(rawMaterialCode));

        String status = upperToNull(trimToNull(rawStatus));
        if (status != null && !ALLOWED_STATUS.contains(status)) {
            return errorResult(dateFrom, dateTo, materialCode, status, rawLimit,
                    "参数非法：status 的值为 \"" + status + "\"，只接受 " + String.join("/", STATUS_VALUES)
                            + " 之一（大小写不敏感）。本工具不接受其它状态值，也不会用状态做模糊匹配。本次查询未执行。");
        }

        int limit = DEFAULT_LIMIT;
        if (rawLimit != null) {
            if (rawLimit < 1 || rawLimit > MAX_LIMIT) {
                return errorResult(dateFrom, dateTo, materialCode, status, rawLimit,
                        "参数非法：limit 的值为 " + rawLimit + "，只接受 1~" + MAX_LIMIT
                                + " 之间的整数（不传默认 " + DEFAULT_LIMIT + "）。本次查询未执行。");
            }
            limit = rawLimit;
        }

        // ---- 查询：count 与 list 共用同一个过滤器，保证 total 与 items 口径一致。
        MesReadOnlyRepository.WorkOrderListFilter filter =
                new MesReadOnlyRepository.WorkOrderListFilter(dateFrom, dateTo, materialCode, status);
        int total = repository.countWorkOrders(filter);
        List<Rows.WorkOrderListRow> rows = total == 0 ? List.of() : repository.listWorkOrders(filter, limit);

        List<WorkOrderListView.Item> items = new ArrayList<>(rows.size());
        for (Rows.WorkOrderListRow row : rows) {
            items.add(toItem(row));
        }
        boolean truncated = total > items.size();

        return new WorkOrderListView.Result(
                total,
                items.size(),
                truncated,
                new WorkOrderListView.AppliedFilters(dateFrom, dateTo, materialCode, status, limit, ORDER_BY),
                List.copyOf(items),
                buildMessage(total, items.size(), truncated, limit, dateFrom, dateTo, materialCode, status),
                null,
                source());
    }

    // ---------------------------------------------------------------- 组装

    private static WorkOrderListView.Item toItem(Rows.WorkOrderListRow row) {
        Rows.WorkOrderRow order = row.order();
        // 字段一律照抄源表：为 null 就是 null，不补 0、不补单位、不推断状态。
        return new WorkOrderListView.Item(
                order.workOrderNo(),
                order.salesOrderNo(),
                order.materialCode(),
                order.materialDescription(),
                order.routingId(),
                order.planQuantity(),
                order.quantityUnit(),
                order.planStartTime(),
                order.planEndTime(),
                order.actualStartTime(),
                order.actualEndTime(),
                order.status(),
                order.lineCode(),
                order.priority(),
                row.registeredIssueCount());
    }

    private static String buildMessage(int total, int returned, boolean truncated, int limit,
                                       String dateFrom, String dateTo, String materialCode, String status) {
        String filters = describeFilters(dateFrom, dateTo, materialCode, status);
        if (total == 0) {
            return "没有匹配的工单（total=0）。已应用过滤：" + filters + "。"
                    + "请核对物料编码是否为完整编码（本工具不支持前缀/模糊匹配）、日期是否落在 plan_start_time 内，"
                    + "或放宽 dateFrom/dateTo、去掉 status/materialCode 后重试；不要自行拼接工单号。";
        }
        if (truncated) {
            return "命中 " + total + " 条，本次按 limit=" + limit + " 只返回前 " + returned + " 条（truncated=true）。"
                    + "已应用过滤：" + filters + "。"
                    + "请用 dateFrom/dateTo/status/materialCode 收窄范围，或调大 limit（最大 " + MAX_LIMIT
                    + "）后再查；total 是命中总数，不受 limit 影响。";
        }
        return null;
    }

    private static String describeFilters(String dateFrom, String dateTo, String materialCode, String status) {
        List<String> parts = new ArrayList<>();
        parts.add(dateFrom == null && dateTo == null ? "日期不限"
                : "日期 " + (dateFrom == null ? "不限" : dateFrom) + " ~ " + (dateTo == null ? "不限" : dateTo));
        parts.add(materialCode == null ? "物料编码不限" : "物料编码=" + materialCode);
        parts.add(status == null ? "状态不限" : "状态=" + status);
        return String.join("，", parts);
    }

    private WorkOrderListView.Source source() {
        return new WorkOrderListView.Source("MES", repository.describeSchema(), SOURCE_TABLES,
                repository.describeAccount(), OffsetDateTime.now(ZONE).toString());
    }

    private WorkOrderListView.Result errorResult(String dateFrom, String dateTo, String materialCode,
                                                 String status, Integer rawLimit, String error) {
        return new WorkOrderListView.Result(
                0, 0, false,
                new WorkOrderListView.AppliedFilters(dateFrom, dateTo, materialCode, status,
                        rawLimit, ORDER_BY),
                List.of(), null, error, null);
    }

    // ---------------------------------------------------------------- 校验

    /** 严格 {@code YYYY-MM-DD}：先按格式匹配，再让 {@link LocalDate#parse} 拒绝 2026-02-31 这类假日期。 */
    private static String validateDate(String field, String value) {
        if (!DATE_PATTERN.matcher(value).matches()) {
            return "参数非法：" + field + " 的值为 \"" + value + "\"，只接受 YYYY-MM-DD 格式的完整日期"
                    + "（例如 2026-11-18）。不支持只给月份、年份或日期片段，也不支持带时间的写法。本次查询未执行。";
        }
        try {
            LocalDate.parse(value);
        } catch (DateTimeParseException e) {
            return "参数非法：" + field + " 的值 \"" + value + "\" 不是真实存在的日期。"
                    + "本次查询未执行，请修正后重试。";
        }
        return null;
    }

    private static String trimToNull(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String upperToNull(String value) {
        return value == null ? null : value.toUpperCase(Locale.ROOT);
    }

}
