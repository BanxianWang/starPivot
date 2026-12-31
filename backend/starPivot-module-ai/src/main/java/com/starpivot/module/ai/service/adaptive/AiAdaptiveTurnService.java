package com.starpivot.module.ai.service.adaptive;

import com.starpivot.module.ai.dal.dataobject.adaptive.AiAdaptiveTurnDO;

import java.util.List;
import java.util.Map;

/**
 * T53 / FR-51 基础：会话轮次 → 已校验工具结果（ValidatedDataset）的同源绑定。
 */
public interface AiAdaptiveTurnService {

    /**
     * 把一轮实际工具返回构造成 ValidatedDataset 并落库。
     *
     * @param conversationId 对话编号
     * @param turnId 用户消息编号（轮次主键）
     * @param assistantMessageId 助手回复消息编号
     * @param userId 登录用户编号
     * @param roleId AI 聊天角色编号
     * @param validationMode FIRST_PASS / REGENERATED_PASS / DEGRADED
     * @param tools 本轮最终答案所依据的工具调用（ToolCallCollector.snapshot 原始结构）
     */
    void captureTurn(Long conversationId, Long turnId, Long assistantMessageId, Long userId,
                     Long roleId, String validationMode, List<Map<String, Object>> tools);

    /** 按对话 + 轮次取快照；不存在返回 null。 */
    AiAdaptiveTurnDO getTurn(Long conversationId, Long turnId);

    /** T64 / FR-54：当前用户拥有、且生成过该类型（report/chart）成果的最近会话列表（最多 20 条）。 */
    List<Map<String, Object>> getHistory(String kind, Long userId);

}
