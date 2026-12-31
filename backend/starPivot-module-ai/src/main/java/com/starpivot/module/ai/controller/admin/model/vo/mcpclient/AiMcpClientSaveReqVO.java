package com.starpivot.module.ai.controller.admin.model.vo.mcpclient;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Schema(description = "管理后台 - MCP 客户端新增/修改 Request VO")
@Data
public class AiMcpClientSaveReqVO {

    @Schema(description = "编号", example = "1")
    private Long id;

    @Schema(description = "连接名（唯一，即 mcpServers 的 server 名）", requiredMode = Schema.RequiredMode.REQUIRED, example = "starPivot-mes-mcp")
    @NotEmpty(message = "连接名不能为空")
    @Size(max = 64, message = "连接名不能超过 64 个字符")
    @Pattern(regexp = "^[A-Za-z0-9_-]+$", message = "连接名只能包含字母、数字、下划线和中划线")
    private String name;

    @Schema(description = "显示名", example = "MES 查询包")
    @Size(max = 64, message = "显示名不能超过 64 个字符")
    private String displayName;

    @Schema(description = "连接配置（mcpServers JSON 原文）", requiredMode = Schema.RequiredMode.REQUIRED)
    @NotEmpty(message = "连接配置不能为空")
    private String configJson;

    @Schema(description = "排序", example = "1")
    private Integer sort;

    @Schema(description = "备注")
    @Size(max = 255, message = "备注不能超过 255 个字符")
    private String remark;

}
