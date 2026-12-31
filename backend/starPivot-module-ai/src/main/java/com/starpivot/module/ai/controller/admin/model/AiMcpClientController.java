package com.starpivot.module.ai.controller.admin.model;

import com.starpivot.framework.common.pojo.CommonResult;
import com.starpivot.framework.common.pojo.PageResult;
import com.starpivot.framework.common.util.object.BeanUtils;
import com.starpivot.module.ai.controller.admin.model.vo.mcpclient.*;
import com.starpivot.module.ai.dal.dataobject.model.AiMcpClientDO;
import com.starpivot.module.ai.service.mcp.AiMcpClientService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;

import static com.starpivot.framework.common.pojo.CommonResult.success;

/**
 * 管理后台 - MCP 客户端
 *
 * 语义约定：这里是"配置面"，改配置不需要重启；启用才建连，停用就排空断开（需求书 V1.6 6.8）。
 */
@Tag(name = "管理后台 - AI MCP 客户端")
@RestController
@RequestMapping("/ai/mcp-client")
public class AiMcpClientController {

    @Resource
    private AiMcpClientService mcpClientService;

    @PostMapping("/create")
    @Operation(summary = "创建 MCP 客户端")
    @PreAuthorize("@ss.hasPermission('ai:mcp-client:create')")
    public CommonResult<Long> createMcpClient(@Valid @RequestBody AiMcpClientSaveReqVO createReqVO) {
        return success(mcpClientService.createMcpClient(createReqVO));
    }

    @PutMapping("/update")
    @Operation(summary = "更新 MCP 客户端")
    @PreAuthorize("@ss.hasPermission('ai:mcp-client:update')")
    public CommonResult<Boolean> updateMcpClient(@Valid @RequestBody AiMcpClientSaveReqVO updateReqVO) {
        mcpClientService.updateMcpClient(updateReqVO);
        return success(true);
    }

    @DeleteMapping("/delete")
    @Operation(summary = "删除 MCP 客户端")
    @Parameter(name = "id", description = "编号", required = true)
    @PreAuthorize("@ss.hasPermission('ai:mcp-client:delete')")
    public CommonResult<Boolean> deleteMcpClient(@RequestParam("id") Long id) {
        mcpClientService.deleteMcpClient(id);
        return success(true);
    }

    @GetMapping("/get")
    @Operation(summary = "获得 MCP 客户端")
    @Parameter(name = "id", description = "编号", required = true)
    @PreAuthorize("@ss.hasPermission('ai:mcp-client:query')")
    public CommonResult<AiMcpClientRespVO> getMcpClient(@RequestParam("id") Long id) {
        AiMcpClientDO client = mcpClientService.getMcpClient(id);
        return success(BeanUtils.toBean(client, AiMcpClientRespVO.class));
    }

    @GetMapping("/page")
    @Operation(summary = "获得 MCP 客户端分页")
    @PreAuthorize("@ss.hasPermission('ai:mcp-client:query')")
    public CommonResult<PageResult<AiMcpClientRespVO>> getMcpClientPage(@Valid AiMcpClientPageReqVO pageReqVO) {
        PageResult<AiMcpClientDO> pageResult = mcpClientService.getMcpClientPage(pageReqVO);
        return success(BeanUtils.toBean(pageResult, AiMcpClientRespVO.class));
    }

    @GetMapping("/simple-list")
    @Operation(summary = "获得已启用的 MCP 客户端精简列表（角色下拉用）")
    public CommonResult<List<AiMcpClientSimpleRespVO>> getEnabledMcpClientList() {
        List<AiMcpClientDO> list = mcpClientService.getEnabledMcpClientList();
        return success(BeanUtils.toBean(list, AiMcpClientSimpleRespVO.class));
    }

    @PostMapping("/test")
    @Operation(summary = "测试已保存的配置")
    @Parameter(name = "id", description = "编号", required = true)
    @PreAuthorize("@ss.hasPermission('ai:mcp-client:test')")
    public CommonResult<AiMcpClientTestRespVO> testMcpClient(@RequestParam("id") Long id) {
        return success(mcpClientService.testMcpClient(id));
    }

    @PostMapping("/test-config")
    @Operation(summary = "测试尚未保存的配置（表单用）")
    @PreAuthorize("@ss.hasPermission('ai:mcp-client:test')")
    public CommonResult<AiMcpClientTestRespVO> testMcpClientConfig(@RequestBody AiMcpClientSaveReqVO reqVO) {
        return success(mcpClientService.testMcpClientConfig(reqVO.getConfigJson()));
    }

    @PutMapping("/enable")
    @Operation(summary = "启用（启用前会先测通）")
    @Parameter(name = "id", description = "编号", required = true)
    @PreAuthorize("@ss.hasPermission('ai:mcp-client:enable')")
    public CommonResult<Boolean> enableMcpClient(@RequestParam("id") Long id) {
        mcpClientService.enableMcpClient(id);
        return success(true);
    }

    @PutMapping("/disable")
    @Operation(summary = "停用（排空在途调用后断开）")
    @Parameter(name = "id", description = "编号", required = true)
    @PreAuthorize("@ss.hasPermission('ai:mcp-client:enable')")
    public CommonResult<Boolean> disableMcpClient(@RequestParam("id") Long id) {
        mcpClientService.disableMcpClient(id);
        return success(true);
    }

    @GetMapping("/tools")
    @Operation(summary = "获得该 MCP 客户端的工具清单")
    @Parameter(name = "id", description = "编号", required = true)
    @PreAuthorize("@ss.hasPermission('ai:mcp-client:query')")
    public CommonResult<List<AiMcpClientToolRespVO>> getMcpClientTools(@RequestParam("id") Long id) {
        return success(mcpClientService.getMcpClientTools(id));
    }

    @PutMapping("/refresh-tools")
    @Operation(summary = "重新拉取工具清单")
    @Parameter(name = "id", description = "编号", required = true)
    @PreAuthorize("@ss.hasPermission('ai:mcp-client:test')")
    public CommonResult<List<AiMcpClientToolRespVO>> refreshMcpClientTools(@RequestParam("id") Long id) {
        return success(mcpClientService.refreshMcpClientTools(id));
    }

    @PostMapping("/import")
    @Operation(summary = "批量导入 mcpServers 配置")
    @PreAuthorize("@ss.hasPermission('ai:mcp-client:create')")
    public CommonResult<Integer> importMcpClients(@Valid @RequestBody AiMcpClientImportReqVO importReqVO) {
        return success(mcpClientService.importMcpClients(importReqVO));
    }

    @GetMapping("/roles")
    @Operation(summary = "获得引用该 MCP 客户端的角色")
    @Parameter(name = "id", description = "编号", required = true)
    @PreAuthorize("@ss.hasPermission('ai:mcp-client:query')")
    public CommonResult<List<AiMcpClientRoleRespVO>> getMcpClientRoles(@RequestParam("id") Long id) {
        return success(mcpClientService.getMcpClientRoles(id));
    }

    @PutMapping("/assign-roles")
    @Operation(summary = "绑定角色（覆盖式）")
    @PreAuthorize("@ss.hasPermission('ai:mcp-client:update')")
    public CommonResult<Boolean> assignMcpClientRoles(@Valid @RequestBody AiMcpClientAssignRolesReqVO reqVO) {
        mcpClientService.assignMcpClientRoles(reqVO);
        return success(true);
    }

}
