package com.starpivot.module.ai.controller.admin.model.vo.mcpclient;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

@Schema(description = "管理后台 - MCP 客户端绑定的角色 Response VO")
@Data
public class AiMcpClientRoleRespVO {

    @Schema(description = "角色编号", example = "1")
    private Long id;

    @Schema(description = "角色名称", example = "工单追溯")
    private String name;

    @Schema(description = "是否公开", example = "true")
    private Boolean publicStatus;

}
