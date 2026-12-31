package com.starpivot.module.ai.controller.admin.model.vo.mcpclient;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotEmpty;
import lombok.Data;

@Schema(description = "管理后台 - MCP 客户端批量导入 Request VO")
@Data
public class AiMcpClientImportReqVO {

    @Schema(description = "含多个 server 的 mcpServers JSON", requiredMode = Schema.RequiredMode.REQUIRED)
    @NotEmpty(message = "连接配置不能为空")
    private String configJson;

    @Schema(description = "同名时是否覆盖", example = "false")
    private Boolean overwrite;

}
