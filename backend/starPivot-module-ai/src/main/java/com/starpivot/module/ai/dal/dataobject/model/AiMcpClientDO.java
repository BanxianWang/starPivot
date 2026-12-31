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

import java.time.LocalDateTime;

/**
 * AI MCP 客户端 DO
 *
 * 连接信息只保留一段 {@link #configJson}（MCP 原生 mcpServers 结构），
 * {@link #transport} 与 {@link #target} 是解析后的派生列，仅用于列表展示与检索。
 *
 * 需求来源：项目原始需求说明书 V1.6 第 6.8 节
 */
@TableName(value = "ai_mcp_client", autoResultMap = true)
@Data
@EqualsAndHashCode(callSuper = true)
@ToString(callSuper = true)
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AiMcpClientDO extends TenantBaseDO {

    /**
     * 自增主键
     */
    @TableId
    private Long id;

    /**
     * 唯一键，即 mcpServers 里的 server 名，[A-Za-z0-9_-]
     *
     * 角色绑定与运行时都用它作为稳定的引用标识，不允许改名；改名等同于新建 + 迁移绑定
     */
    private String name;

    /**
     * 展示名，为空时前端展示 {@link #name}
     */
    private String displayName;

    /**
     * 连接配置原文（兼容 mcpServers 结构），不拆列
     */
    private String configJson;

    /**
     * 派生：stdio / sse / streamable-http
     */
    private String transport;

    /**
     * 派生：命令首词，或 url（含 sseEndpoint）
     */
    private String target;

    /**
     * 启用态：唯一决定「是否出现在角色下拉」与「运行时是否持有连接」
     */
    private Boolean enabled;

    /**
     * 状态：UNTESTED / OK / FAILED / DEGRADED / DRAINING
     */
    private String status;

    /**
     * 最近一次测试时间
     */
    private LocalDateTime lastTestTime;

    /**
     * 最近一次测试耗时（毫秒）
     */
    private Integer lastTestCostMs;

    /**
     * 最近一次失败原因（分类 + 原文，脱敏后最多 512 字符）
     */
    private String lastError;

    /**
     * 工具数量快照
     */
    private Integer toolCount;

    /**
     * 工具清单快照：name / description / inputSchema
     */
    private String toolSnapshotJson;

    /**
     * 快照时间
     */
    private LocalDateTime toolSnapshotTime;

    /**
     * 列表排序
     */
    private Integer sort;

    /**
     * 备注
     */
    private String remark;

}
