package com.starpivot.module.ai.controller.admin.model.vo.mcpclient;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.util.List;

@Schema(description = "管理后台 - MCP 客户端绑定角色 Request VO")
@Data
public class AiMcpClientAssignRolesReqVO {

    @Schema(description = "MCP 客户端编号", requiredMode = Schema.RequiredMode.REQUIRED, example = "1")
    @NotNull(message = "MCP 客户端编号不能为空")
    private Long id;

    @Schema(description = "要绑定的角色编号列表（覆盖式）", example = "[1,2]")
    private List<Long> roleIds;

}
