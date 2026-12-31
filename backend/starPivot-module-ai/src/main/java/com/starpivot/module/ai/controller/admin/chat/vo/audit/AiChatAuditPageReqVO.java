package com.starpivot.module.ai.controller.admin.chat.vo.audit;

import com.starpivot.framework.common.pojo.PageParam;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;
import org.springframework.format.annotation.DateTimeFormat;

import java.time.LocalDateTime;

import static com.starpivot.framework.common.util.date.DateUtils.FORMAT_YEAR_MONTH_DAY_HOUR_MINUTE_SECOND;

/**
 * AI 对话审计检索条件（T26 / FR-19）。
 *
 * <p>提问者、角色、会话、工具、关键词、状态、时间范围与「仅看发生过字段裁剪」可任意组合。
 */
@Schema(description = "管理后台 - AI 对话审计分页 Request VO")
@Data
public class AiChatAuditPageReqVO extends PageParam {

    @Schema(description = "提问者编号", example = "1")
    private Long userId;

    @Schema(description = "AI 聊天角色编号", example = "10")
    private Long roleId;

    @Schema(description = "对话编号", example = "191")
    private Long conversationId;

    @Schema(description = "工具名（模糊匹配调用工具清单）", example = "erp_query_sales_order")
    private String tool;

    @Schema(description = "关键词（提问原文或最终输出）", example = "金额")
    private String keyword;

    @Schema(description = "状态 SUCCESS / FAILED", example = "SUCCESS")
    private String status;

    @Schema(description = "是否只看发生过字段裁剪的记录", example = "true")
    private Boolean trimmed;

    @Schema(description = "创建时间范围")
    @DateTimeFormat(pattern = FORMAT_YEAR_MONTH_DAY_HOUR_MINUTE_SECOND)
    private LocalDateTime[] createTime;

}
