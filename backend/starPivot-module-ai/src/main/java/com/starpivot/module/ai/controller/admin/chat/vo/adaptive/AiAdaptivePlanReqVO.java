package com.starpivot.module.ai.controller.admin.chat.vo.adaptive;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

@Schema(description = "管理后台 - AI 自适应呈现规划请求（T54）")
@Data
public class AiAdaptivePlanReqVO {

    @Schema(description = "对话编号", requiredMode = Schema.RequiredMode.REQUIRED)
    @NotNull(message = "对话编号不能为空")
    private Long conversationId;

    @Schema(description = "轮次号（用户消息编号）", requiredMode = Schema.RequiredMode.REQUIRED)
    @NotNull(message = "轮次号不能为空")
    private Long turnId;

    @Schema(description = "成果类型：report（T54）/ chart（T57）", defaultValue = "report")
    private String kind = "report";

}
