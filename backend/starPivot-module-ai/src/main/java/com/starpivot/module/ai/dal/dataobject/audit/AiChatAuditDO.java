package com.starpivot.module.ai.dal.dataobject.audit;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * AI 对话审计记录（T26 / FR-19 / FR-27）。
 *
 * <p>一次「提问 → 模型调用 → 工具调用 → 最终输出」对应一条记录。只保存调用元数据与必要摘要：
 * 工具返回只保留字符数、顶层字段与限定长度的预览，不保存完整业务明细。
 * 表格见 {@code sql/mysql/starpivot-t26-audit.sql}。
 */
@TableName("ai_chat_audit")
@Data
public class AiChatAuditDO {

    /** 编号，自增 */
    @TableId
    private Long id;

    /** 对话编号 */
    private Long conversationId;

    /** 提问者编号（system_users.id） */
    private Long userId;

    /** 提问者昵称（快照，便于审计检索不依赖用户表） */
    private String userName;

    /** AI 聊天角色编号（ai_chat_role.id） */
    private Long roleId;

    /** AI 聊天角色名称快照 */
    private String roleName;

    /** 提问原文 */
    private String question;

    /** 模型标识 */
    private String model;

    /** 本次调用的工具名清单（去重、按首次调用顺序，逗号分隔） */
    private String toolNames;

    /** 调用工具明细 JSON：[{seq,tool,input,status,elapsedMs,resultChars,resultKeys,resultPreview,error}] */
    private String toolCalls;

    /** 返回摘要（人可读的逐工具摘要） */
    private String returnSummary;

    /**
     * 最终输出（经过校验/重生成/降级后的答案）。
     *
     * <p>列名与属性名都避开 {@code output}：MyBatis-Plus 会把 {@code final_output AS output} 写进 SELECT 列表，
     * 而 MyBatis-Plus 自带的 JSqlParser 把 OUTPUT 当关键字，会导致租户拦截器解析 SQL 失败（T26 实测）。
     */
    private String finalOutput;

    /** 校验结果 JSON：{mode,passed,status,reasons,summary} */
    private String verification;

    /** 字段裁剪记录 JSON：[{tool,roleId,roleName,fieldGroup,enforced,visible,trimmedFields,reason}]，未裁剪时为 null */
    private String trimming;

    /** 请求总耗时（毫秒） */
    private Long elapsedMs;

    /** SUCCESS / FAILED */
    private String status;

    /** 失败时的错误摘要，成功为 null */
    private String errorMessage;

    /** 创建时间 */
    private LocalDateTime createTime;

}
