package com.starpivot.mcp.mes.dto;

import java.math.BigDecimal;
import java.util.List;

/**
 * list_work_orders 的返回契约（工单列表，只读）。
 *
 * <p><b>字段缺失语义（硬约束）</b>：源表某字段为 NULL 时，这里对应字段一律返回 {@code null}，
 * 严禁用 {@code 0}、{@code ""}、{@code "N/A"} 之类的占位值填补。调用方看到 {@code null}
 * 的唯一正确解读是「该值在源系统中未记录」，不得当作 0 参与运算或判断。
 *
 * <p><b>列表口径</b>：{@code total} 是命中总数（不受 limit 影响），{@code returned} 是本次实际返回条数，
 * {@code truncated=true} 表示因为 limit 被截断。默认按工单号升序，顺序稳定，便于模型顺着翻页或收窄过滤。
 *
 * <p><b>错误口径</b>：参数校验失败时 {@code error} 非 null、{@code total=0}，并且不会执行任何查询；
 * 「查询执行了但没有命中」时 {@code error=null}、{@code total=0} 且带 {@code message}。
 * 两者必须区分，不得把参数错误说成「没有工单」。
 */
public final class WorkOrderListView {

    private WorkOrderListView() {
    }

    public record Result(
            int total,
            int returned,
            boolean truncated,
            AppliedFilters appliedFilters,
            List<Item> items,
            String message,
            String error,
            Source source
    ) {
    }

    /** 本次真正生效的过滤条件（原样回显规范化后的值，未传的为 null），便于核对过滤是否按预期落地。 */
    public record AppliedFilters(
            String dateFrom,
            String dateTo,
            String materialCode,
            String status,
            Integer limit,
            String orderBy
    ) {
    }

    /**
     * 单张工单的列表项。除 {@code registeredIssueCount} 外，任何字段都可能是 null。
     *
     * @param registeredIssueCount mes_dirty_log 中 {@code record_key} 直接等于本工单号的登记条数，
     *                             可为 0；不含该工单报工/不良记录上的登记。
     */
    public record Item(
            String workOrderNo,
            String soNo,
            String materialCode,
            String materialDescription,
            String routingId,
            BigDecimal planQuantity,
            String quantityUnit,
            String planStartTime,
            String planEndTime,
            String actualStartTime,
            String actualEndTime,
            String status,
            String lineCode,
            Integer priority,
            int registeredIssueCount
    ) {
    }

    /** 本次查询的来源信息，便于回答时标注口径与时间点。 */
    public record Source(
            String system,
            String schema,
            List<String> tables,
            String readOnlyAccount,
            String retrievedAt
    ) {
    }

}
