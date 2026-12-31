package com.starpivot.module.ai.controller.admin.model.vo.mcpclient;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.time.LocalDateTime;

@Schema(description = "管理后台 - MCP 客户端 Response VO")
@Data
public class AiMcpClientRespVO {

    @Schema(description = "编号", example = "1")
    private Long id;

    @Schema(description = "连接名", example = "starPivot-mes-mcp")
    private String name;

    @Schema(description = "显示名", example = "MES 查询包")
    private String displayName;

    @Schema(description = "连接配置（mcpServers JSON 原文）")
    private String configJson;

    @Schema(description = "传输方式：stdio / sse / streamable-http", example = "sse")
    private String transport;

    @Schema(description = "目标地址（派生）", example = "http://127.0.0.1:48090/sse")
    private String target;

    @Schema(description = "是否启用")
    private Boolean enabled;

    @Schema(description = "状态：UNTESTED / OK / FAILED / DEGRADED / DRAINING", example = "OK")
    private String status;

    @Schema(description = "最近一次测试时间")
    private LocalDateTime lastTestTime;

    @Schema(description = "最近一次测试耗时（毫秒）")
    private Integer lastTestCostMs;

    @Schema(description = "最近一次失败原因")
    private String lastError;

    @Schema(description = "工具数量")
    private Integer toolCount;

    @Schema(description = "工具清单快照（JSON）")
    private String toolSnapshotJson;

    @Schema(description = "工具快照时间")
    private LocalDateTime toolSnapshotTime;

    @Schema(description = "排序")
    private Integer sort;

    @Schema(description = "备注")
    private String remark;

    @Schema(description = "创建时间")
    private LocalDateTime createTime;

}
