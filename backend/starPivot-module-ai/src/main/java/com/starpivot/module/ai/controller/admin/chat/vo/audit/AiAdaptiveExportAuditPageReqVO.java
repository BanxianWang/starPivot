package com.starpivot.module.ai.controller.admin.chat.vo.audit;

import com.starpivot.framework.common.pojo.PageParam;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;
import org.springframework.format.annotation.DateTimeFormat;

import java.time.LocalDateTime;

import static com.starpivot.framework.common.util.date.DateUtils.FORMAT_YEAR_MONTH_DAY_HOUR_MINUTE_SECOND;

@Schema(description = "管理后台 - AI 自适应导出审计分页 Request VO（T63）")
@Data
public class AiAdaptiveExportAuditPageReqVO extends PageParam {

    @Schema(description = "操作人编号", example = "1")
    private Long userId;

    @Schema(description = "菜单产物：report / chart", example = "report")
    private String menuKind;

    @Schema(description = "导出格式：XLSX / PDF", example = "XLSX")
    private String exportFormat;

    @Schema(description = "结果：SUCCESS / FAILED", example = "SUCCESS")
    private String status;

    @Schema(description = "会话编号", example = "305")
    private Long conversationId;

    @Schema(description = "轮次号", example = "695")
    private Long turnId;

    @Schema(description = "关键词（文件名 / 操作人昵称 / 错误摘要）", example = "报表")
    private String keyword;

    @Schema(description = "记录时间范围")
    @DateTimeFormat(pattern = FORMAT_YEAR_MONTH_DAY_HOUR_MINUTE_SECOND)
    private LocalDateTime[] createTime;

}
