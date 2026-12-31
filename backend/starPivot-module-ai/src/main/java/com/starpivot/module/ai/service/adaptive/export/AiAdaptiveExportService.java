package com.starpivot.module.ai.service.adaptive.export;

/**
 * T56 / FR-46：AI 报表当前自适应列表全量导出 XLSX。
 *
 * <p>所有方法以登录用户为边界：只允许导出自己拥有的对话轮次；数据只来自该轮 T53 已校验
 * dataset 与 T54 已持久化 ReportPresentation，不接受客户端传入业务行。
 */
public interface AiAdaptiveExportService {

    /** 同步导出（超过同步阈值时拒绝并提示改用后台任务）。 */
    AdaptiveExportFile exportReport(AdaptiveReportExportRequest request, Long userId);

    /** 创建后台导出任务（超过同步阈值时前端走此路径，轮询进度）。 */
    AdaptiveExportJobView createExportJob(AdaptiveReportExportRequest request, Long userId);

    /** 查询后台任务进度（仅任务所有者可见）。 */
    AdaptiveExportJobView getExportJob(String jobId, Long userId);

    /** 下载已完成的后台任务文件。 */
    AdaptiveExportFile downloadExportJob(String jobId, Long userId);

    /** 当前同步导出阈值（行）。 */
    int getSyncRowThreshold();

}
