package com.starpivot.module.ai.controller.admin.chat.vo.adaptive;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

@Schema(description = "管理后台 - AI 自适应报表导出任务状态（T56，NFR-10）")
@Data
public class AiAdaptiveExportJobRespVO {

    @Schema(description = "后台导出任务编号")
    private String jobId;

    @Schema(description = "QUEUED / RUNNING / SUCCEEDED / FAILED")
    private String status;

    @Schema(description = "进度 0–100")
    private Integer progress;

    @Schema(description = "下载时使用的文件名")
    private String fileName;

    @Schema(description = "导出视图行数（含分组小计、不含合计行）")
    private Integer rowCount;

    @Schema(description = "导出 PDF 页数（仅 T59 看板 PDF 后台任务填写）")
    private Integer pageCount;

    @Schema(description = "失败原因")
    private String error;

    @Schema(description = "已耗时（毫秒）")
    private Long elapsedMs;

}
