package com.starpivot.module.ai.service.adaptive;

import com.starpivot.module.ai.dal.dataobject.adaptive.AiAdaptivePlanDO;

import java.util.Map;

/**
 * T54 / FR-44：对话驱动报表与自适应列表规划。
 */
public interface AiAdaptivePlanService {

    /**
     * 为指定对话轮次的已校验数据集生成/更新 AI 报表呈现方案（ReportPresentation v1.1）。
     *
     * @param conversationId 对话编号（必须是当前登录用户拥有）
     * @param turnId         轮次号（用户消息编号）
     * @param kind           成果类型（T54 支持 report）
     * @param userId         当前登录用户编号
     * @return AdaptiveResult v1.1 Map；对话/轮次/快照不存在或类型不支持返回 null
     */
    Map<String, Object> plan(Long conversationId, Long turnId, String kind, Long userId);

    /** 查询已持久化的呈现方案（含生成配置）；不存在返回 null。 */
    AiAdaptivePlanDO getPlan(Long conversationId, Long turnId, String kind);

}
