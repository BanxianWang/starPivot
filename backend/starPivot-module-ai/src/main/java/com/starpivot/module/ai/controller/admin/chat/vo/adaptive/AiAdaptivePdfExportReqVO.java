package com.starpivot.module.ai.controller.admin.chat.vo.adaptive;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.util.LinkedHashMap;
import java.util.Map;

@Schema(description = "管理后台 - AI 图表看板导出 PDF 请求（T59 / FR-49）")
@Data
public class AiAdaptivePdfExportReqVO {

    @Schema(description = "对话编号", requiredMode = Schema.RequiredMode.REQUIRED)
    @NotNull(message = "对话编号不能为空")
    private Long conversationId;

    @Schema(description = "轮次号（用户消息编号）", requiredMode = Schema.RequiredMode.REQUIRED)
    @NotNull(message = "轮次号不能为空")
    private Long turnId;

    @Schema(description = "成果类型：仅 chart（AI 图表看板）", defaultValue = "chart")
    private String kind = "chart";

    @Schema(description = "右栏当前查看态声明式调整（可空）；只含卡片类型覆盖与布局矩形，不含业务数据")
    private AdjustmentsSpec adjustments;

    @Data
    public static class AdjustmentsSpec {
        @Schema(description = "cardId -> 目标图表类型")
        private Map<String, String> types = new LinkedHashMap<>();
        @Schema(description = "cardId -> 12 列栅格矩形 {x,y,w,h}")
        private Map<String, RectSpec> layouts = new LinkedHashMap<>();
    }

    @Data
    public static class RectSpec {
        private Double x;
        private Double y;
        private Double w;
        private Double h;
    }

}
