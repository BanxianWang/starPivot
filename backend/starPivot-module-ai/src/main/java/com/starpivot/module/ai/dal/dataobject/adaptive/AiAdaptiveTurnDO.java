package com.starpivot.module.ai.dal.dataobject.adaptive;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * AI 对话轮次的已校验数据集快照（T53 / FR-51 基础）。
 *
 * <p>一轮 = 一条 user 消息 {@code turnId} 及其 assistant 回复 {@code assistantMessageId}。
 * 本表只存该轮实际工具返回经 T24/T25 校验后归一化出的 ValidatedDataset；不存模型编造值，
 * 也不引入第二数据链路。表见 {@code sql/mysql/starpivot-t53-adaptive-dataset.sql}。
 */
@TableName("ai_adaptive_turn")
@Data
public class AiAdaptiveTurnDO {

    /** 编号，自增 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 对话编号 */
    private Long conversationId;

    /** 轮次号 = 用户消息编号 ai_chat_message.id */
    private Long turnId;

    /** 本轮助手回复消息编号 */
    private Long assistantMessageId;

    /** 提问者编号（来自登录用户，不信任请求体） */
    private Long userId;

    /** AI 聊天角色编号 */
    private Long roleId;

    /** ValidatedDataset.status：OK / EMPTY_RESULT / QUERY_FAILED / TOOL_MISSING */
    private String status;

    /** 校验模式：FIRST_PASS / REGENERATED_PASS / DEGRADED */
    private String validationMode;

    /** 规范化行集 SHA-256，只由 rows 计算，不包含呈现方案 */
    private String datasetFingerprint;

    /** 数据快照形成时间（服务端时间） */
    private LocalDateTime validatedAt;

    /** ValidatedDataset v1.0 完整 JSON（rows/fields/来源指针/缺失/冲突） */
    private String datasetJson;

    /** 创建时间 */
    private LocalDateTime createTime;

    /** 更新时间 */
    private LocalDateTime updateTime;

}
