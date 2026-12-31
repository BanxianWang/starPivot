package com.starpivot.mcp.composite.dto;

import com.starpivot.mcp.composite.dto.CompositeCommonView.CallBudget;
import com.starpivot.mcp.composite.dto.CompositeCommonView.Conflict;
import com.starpivot.mcp.composite.dto.CompositeCommonView.SourceCall;
import com.starpivot.mcp.composite.dto.CompositeCommonView.Warning;

import java.math.BigDecimal;
import java.util.List;

/**
 * 批次追溯视图的返回契约（FR-23 的「批次追溯」复合视图，T20）。
 *
 * <p>一次调用把「这个批次去了哪里、被哪些工单用掉、出了什么不良与不合格单」跨系统对齐成
 * 一条按时间排序的行集：WMS 批次质量状态与出入库履历 → MES 关联工单与不良 → QMS 来料/制程检验与 NCR
 * → ERP 物料与销售订单。join 全部在服务端完成，模型只负责转述（验收：join 不落在模型侧）。
 */
public final class CompositeTraceView {

    private CompositeTraceView() {
    }

    public record Result(boolean found, String batchNo, String message, Head head,
                         List<TraceRow> rows, Links links, List<Inspection> inspections,
                         List<Ncr> ncrs, List<Conflict> conflicts, List<Warning> warnings,
                         List<String> undetermined, List<SourceCall> sourceCalls,
                         CallBudget internalCalls, String joinNote, String caliber,
                         String retrievedAt) {
    }

    /** 批次抬头与质量状态（来自 WMS，含冻结与矛盾说明）。 */
    public record Head(String batchNo, String materialCode, String materialName, String inspectionNo,
                       String inspectionState, String qualityStateNote, BigDecimal inQty,
                       BigDecimal outQty, String qtyUnit, String firstMovement, String lastMovement,
                       int historyCount, int linkedWorkOrderCount) {
    }

    /**
     * 对齐后的一行事件。system/recordType/recordId 说明它来自哪个系统的哪类记录。
     *
     * @param direction 出入库方向（IN/OUT）或事件方向；不适用时为 null
     * @param detail    该行的人读摘要（原文关键信息，不改写、不合并）
     */
    public record TraceRow(int seq, String time, String system, String recordType, String recordId,
                           String batchNo, String workOrderNo, String orderNo, String direction,
                           BigDecimal qty, String unit, String status, String detail,
                           String sourceTool) {
    }

    /** 跨系统关联键：本批次牵出的工单、销售订单与检验单。 */
    public record Links(List<WorkOrderLink> workOrders, List<String> salesOrders,
                        List<String> inspections, List<String> ncrs) {
    }

    public record WorkOrderLink(String workOrderNo, String materialCode, BigDecimal planQty,
                                String quantityUnit, String status, String currentOperation,
                                String completion, String sourceTool) {
    }

    /**
     * 一条检验记录。
     *
     * @param kind 来料检验（IQC）/ 制程检验（IPQC）
     */
    public record Inspection(String kind, String inspectionNo, Integer stepNo, String batchNo,
                             String judgment, String judgmentRaw, String inspector, String time,
                             String sourceTool) {
    }

    /** 一条不合格品单及其 CAPA（CAPA 只列单号，避免把整改内容当结论）。 */
    public record Ncr(String ncrNo, String workOrderNo, String batchNo, String disposition,
                      String status, String createdTime, List<String> capas, String sourceTool) {
    }
}
