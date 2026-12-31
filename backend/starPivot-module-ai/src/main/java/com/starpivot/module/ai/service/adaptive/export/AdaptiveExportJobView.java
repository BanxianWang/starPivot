package com.starpivot.module.ai.service.adaptive.export;

import lombok.Data;

/** 后台导出任务状态（NFR-10：超过同步阈值转后台并显示进度）。 */
@Data
public class AdaptiveExportJobView {

    private String jobId;
    /** QUEUED / RUNNING / SUCCEEDED / FAILED */
    private String status;
    /** 0–100 */
    private int progress;
    private String fileName;
    private int rowCount;
    /** 导出 PDF 页数（仅 T59 看板 PDF 后台任务填写；XLSX 任务为 null）。 */
    private Integer pageCount;
    private String error;
    private long elapsedMs;

}
