package com.starpivot.module.ai.controller.admin.model.vo.mcpclient;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

@Schema(description = "管理后台 - MCP 客户端精简 Response VO（下拉用，只含已启用项）")
@Data
public class AiMcpClientSimpleRespVO {

    @Schema(description = "编号", example = "1")
    private Long id;

    @Schema(description = "连接名", example = "starPivot-mes-mcp")
    private String name;

    @Schema(description = "显示名", example = "MES 查询包")
    private String displayName;

    @Schema(description = "工具数量", example = "4")
    private Integer toolCount;

    @Schema(description = "状态", example = "OK")
    private String status;

}
