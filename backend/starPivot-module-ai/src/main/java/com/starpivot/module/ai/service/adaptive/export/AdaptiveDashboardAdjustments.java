package com.starpivot.module.ai.service.adaptive.export;

import lombok.Data;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * T59 / FR-49：AI 图表右栏的“当前查看态”调整，只记录卡片类型覆盖与卡片布局矩形。
 *
 * <p>不携带任何业务行、度量值或筛选条件；服务端仍从该轮已持久化的 T53 dataset 与
 * T57 DashboardPresentation 读取并确定性重算。未提供或非法覆盖按 chartModel.ts 规则忽略。
 */
@Data
public class AdaptiveDashboardAdjustments {

    /** cardId -> 目标图表类型（bar / line / pie / scatter / kpi / table）。 */
    private Map<String, String> types = new LinkedHashMap<>();

    /** cardId -> 重排/覆盖后的 12 列栅格矩形。 */
    private Map<String, Rect> layouts = new LinkedHashMap<>();

    public Map<String, String> safeTypes() {
        return types == null ? Map.of() : types;
    }

    public Map<String, Rect> safeLayouts() {
        return layouts == null ? Map.of() : layouts;
    }

    @Data
    public static class Rect {
        /** 使用 Double 保留原始 JSON 数值，整数性由校验器严格判定（与 TS Number.isInteger 同口径）。 */
        private Double x;
        private Double y;
        private Double w;
        private Double h;
    }

    public static AdaptiveDashboardAdjustments empty() {
        return new AdaptiveDashboardAdjustments();
    }
}
