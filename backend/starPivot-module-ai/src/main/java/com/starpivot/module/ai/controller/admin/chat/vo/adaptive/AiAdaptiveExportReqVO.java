package com.starpivot.module.ai.controller.admin.chat.vo.adaptive;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.util.List;

@Schema(description = "管理后台 - AI 自适应报表导出请求（T56）")
@Data
public class AiAdaptiveExportReqVO {

    @Schema(description = "对话编号", requiredMode = Schema.RequiredMode.REQUIRED)
    @NotNull(message = "对话编号不能为空")
    private Long conversationId;

    @Schema(description = "轮次号（用户消息编号）", requiredMode = Schema.RequiredMode.REQUIRED)
    @NotNull(message = "轮次号不能为空")
    private Long turnId;

    @Schema(description = "成果类型：仅 report（T56）", defaultValue = "report")
    private String kind = "report";

    @Schema(description = "表头点击后的当前排序覆盖；缺省沿用方案 sort")
    private List<SortSpec> sort;

    @Data
    public static class SortSpec {
        @Schema(description = "columnId 或 measureId")
        private String key;
        @Schema(description = "asc / desc")
        private String direction;
        @Schema(description = "first / last（缺省 last）")
        private String nulls;
    }

}
