package com.starpivot.module.ai.controller.admin.model.vo.mcpclient;

import com.starpivot.framework.common.pojo.PageParam;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;
import lombok.EqualsAndHashCode;

@Schema(description = "管理后台 - MCP 客户端分页 Request VO")
@Data
@EqualsAndHashCode(callSuper = true)
public class AiMcpClientPageReqVO extends PageParam {

    @Schema(description = "连接名", example = "mes")
    private String name;

    @Schema(description = "显示名", example = "MES")
    private String displayName;

    @Schema(description = "传输方式", example = "sse")
    private String transport;

    @Schema(description = "是否启用")
    private Boolean enabled;

    @Schema(description = "状态", example = "OK")
    private String status;

}
