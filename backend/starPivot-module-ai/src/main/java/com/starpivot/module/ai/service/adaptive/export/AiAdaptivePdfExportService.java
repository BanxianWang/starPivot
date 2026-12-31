package com.starpivot.module.ai.service.adaptive.export;

/**
 * T59 / FR-49：AI 图表当前看板导出 PDF（当前自适应布局 / A4 / 中文字体嵌入）。
 *
 * <p>所有方法以登录用户为边界：只允许导出自己拥有的对话轮次；数据只来自该轮 T53 已校验
 * dataset 与 T57 已持久化 DashboardPresentation，请求只可携带右栏当前查看态的声明式调整
 * （卡片类型覆盖 / 重排布局），不接受客户端业务行、图表系列或度量值。
 */
public interface AiAdaptivePdfExportService {

    /** 同步导出 PDF（超过同步页数阈值时拒绝并提示改用后台任务）。 */
    AdaptivePdfExportFile exportDashboardPdf(AdaptiveDashboardExportRequest request, Long userId);

    /** 创建后台 PDF 导出任务（NFR-10：立即返回，轮询进度）。 */
    AdaptiveExportJobView createExportJob(AdaptiveDashboardExportRequest request, Long userId);

    /** T63：记录一次未进入导出服务的失败尝试（如 adjustments JSON 解析失败），写入失败审计。 */
    void auditRejectedRequest(AdaptiveDashboardExportRequest request, Long userId, Throwable error);

    /** 查询后台任务进度（仅任务所有者可见）。 */
    AdaptiveExportJobView getExportJob(String jobId, Long userId);

    /** 下载已完成的后台任务 PDF。 */
    AdaptivePdfExportFile downloadExportJob(String jobId, Long userId);

    /** 当前同步导出页数阈值（默认 20 页）。 */
    int getSyncPageThreshold();

}
