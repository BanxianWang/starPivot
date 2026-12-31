package com.starpivot.module.ai.controller.admin.model.vo.mcpclient;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.util.List;

@Schema(description = "管理后台 - MCP 客户端连接测试 Response VO")
@Data
public class AiMcpClientTestRespVO {

    @Schema(description = "是否连通", example = "true")
    private Boolean ok;

    @Schema(description = "耗时（毫秒）", example = "320")
    private Long costMs;

    @Schema(description = "工具数量", example = "4")
    private Integer toolCount;

    @Schema(description = "失败分类", example = "连接被拒绝")
    private String errorType;

    @Schema(description = "失败原因")
    private String error;

    @Schema(description = "工具清单")
    private List<AiMcpClientToolRespVO> tools;

}
