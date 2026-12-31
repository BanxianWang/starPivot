package com.starpivot.module.ai.service.adaptive.export;

import lombok.Data;

/**
 * T59 / FR-49：看板导出 PDF 请求（同步导出与后台任务共用）。
 *
 * <p>只接受轮次标识与右栏当前查看态调整；业务数值/图表系列由服务端依据已持久化的
 * T53 ValidatedDataset 与 T57 DashboardPresentation 确定性重算，不接受客户端业务数据。
 */
@Data
public class AdaptiveDashboardExportRequest {

    private Long conversationId;
    private Long turnId;
    /** 仅支持 chart（AI 图表看板）。 */
    private String kind = "chart";
    /** 当前右栏手动调整态；为空表示 AI 原始方案。 */
    private AdaptiveDashboardAdjustments adjustments;

}
