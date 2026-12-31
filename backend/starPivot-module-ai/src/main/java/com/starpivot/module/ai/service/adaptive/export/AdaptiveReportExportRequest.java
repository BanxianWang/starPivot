package com.starpivot.module.ai.service.adaptive.export;

import lombok.Data;

import java.util.List;

/** T56 报表导出请求（同步导出与后台任务共用）。 */
@Data
public class AdaptiveReportExportRequest {

    private Long conversationId;
    private Long turnId;
    private String kind = "report";
    /** 表头点击后的当前排序覆盖；null 表示沿用 ReportPresentation.sort。 */
    private List<AdaptiveReportExportModel.SortView> sort;

}
