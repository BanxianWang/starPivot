package com.starpivot.module.ai.dal.dataobject.focus;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 会话焦点栈的一条记录（T27 / FR-28）。
 *
 * <p>同一会话同一焦点类型可有多条历史记录：stack_order 越大越靠近栈顶（越新）。
 * 用户本轮明确写出的实体来源为 QUESTION；某类型尚无焦点时从工具返回的唯一候选补全来源为 TOOL_RESULT。
 * first_seen_at 为首次出现时间，last_seen_at 为最近一次被提及的时间戳。
 */
@TableName("ai_chat_focus")
@Data
public class AiChatFocusDO {

    @TableId
    private Long id;

    /** 会话编号（ai_chat_conversation.id） */
    private Long conversationId;

    /** 焦点类型：WORK_ORDER / BATCH / ORDER */
    private String entityType;

    /** 展示名：工单 / 批次 / 订单 */
    private String entityLabel;

    /** 归一后的完整实体值（大写） */
    private String entityValue;

    /** 声明该编码规则的系统 */
    private String systemCode;

    /** 命中的规则编码 */
    private String ruleCode;

    /** 来源：QUESTION（用户本轮明确提及）/ TOOL_RESULT（工具返回的唯一候选） */
    private String source;

    /** 首次出现时间 */
    private LocalDateTime firstSeenAt;

    /** 最近提及时间（时间戳） */
    private LocalDateTime lastSeenAt;

    /** 累计提及次数 */
    private Integer hitCount;

    /** 栈位：越大越新（栈顶最大） */
    private Long stackOrder;

    /** 最近一次提及所在的消息编号 */
    private Long lastMessageId;

}
