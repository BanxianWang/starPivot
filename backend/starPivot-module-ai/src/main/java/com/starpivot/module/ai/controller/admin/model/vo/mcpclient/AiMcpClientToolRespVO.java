package com.starpivot.module.ai.controller.admin.model.vo.mcpclient;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

@Schema(description = "管理后台 - MCP 工具 Response VO")
@Data
public class AiMcpClientToolRespVO {

    @Schema(description = "工具名（保证为查询语义、无写动词）", example = "mes_get_wo_routing")
    private String name;

    @Schema(description = "标题")
    private String title;

    @Schema(description = "描述")
    private String description;

    @Schema(description = "入参结构（JSON Schema 字符串）")
    private String inputSchema;

}
