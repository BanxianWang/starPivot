package com.starpivot.module.ai.controller.admin.chat.vo.adaptive;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.util.Map;

@Schema(description = "管理后台 - AI 自适应成果的轮次数据集 Response VO")
@Data
public class AiAdaptiveTurnRespVO {

    @Schema(description = "轮次号（用户消息编号）", requiredMode = Schema.RequiredMode.REQUIRED)
    private Long turnId;

    @Schema(description = "助手回复消息编号", requiredMode = Schema.RequiredMode.REQUIRED)
    private Long assistantMessageId;

    @Schema(description = "对话编号", requiredMode = Schema.RequiredMode.REQUIRED)
    private Long conversationId;

    @Schema(description = "数据集状态：OK / EMPTY_RESULT / QUERY_FAILED / TOOL_MISSING")
    private String status;

    @Schema(description = "校验模式：FIRST_PASS / REGENERATED_PASS / DEGRADED")
    private String validationMode;

    @Schema(description = "服务端快照时间")
    private String validatedAt;

    @Schema(description = "ValidatedDataset v1.0；只来自本轮工具返回", requiredMode = Schema.RequiredMode.REQUIRED)
    private Map<String, Object> dataset;

    @Schema(description = "AI 声明式呈现方案；T53 仅数据绑定阶段为 null，T54/T57 写入")
    private Object presentation;

    @Schema(description = "生成配置：生成阶段、校验模式、规划器/模型/提示词版本与尝试次数（T54/T57 填充）")
    private Map<String, Object> generation;

    @Schema(description = "降级/无方案原因（T54）")
    private String reason;

}
