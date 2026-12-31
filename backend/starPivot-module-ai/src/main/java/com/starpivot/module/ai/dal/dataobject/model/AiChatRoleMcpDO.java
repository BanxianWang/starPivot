package com.starpivot.module.ai.dal.dataobject.model;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.starpivot.framework.tenant.core.db.TenantBaseDO;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;
import lombok.ToString;

/**
 * AI 角色与 MCP 客户端关联 DO
 *
 * 多对多：一个角色可引用多个 MCP 客户端，一个客户端可被多个角色引用。
 * 关联的唯一性由 {@code uk_ai_chat_role_mcp(role_id, mcp_client_id, deleted)} 保证。
 */
@TableName(value = "ai_chat_role_mcp", autoResultMap = true)
@Data
@EqualsAndHashCode(callSuper = true)
@ToString(callSuper = true)
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AiChatRoleMcpDO extends TenantBaseDO {

    /**
     * 自增主键
     */
    @TableId
    private Long id;

    /**
     * 角色编号
     *
     * 关联 {@link AiChatRoleDO#getId()} 字段
     */
    private Long roleId;

    /**
     * MCP 客户端编号
     *
     * 关联 {@link AiMcpClientDO#getId()} 字段
     */
    private Long mcpClientId;

    /**
     * 同一角色内的展示顺序
     */
    private Integer sort;

}
