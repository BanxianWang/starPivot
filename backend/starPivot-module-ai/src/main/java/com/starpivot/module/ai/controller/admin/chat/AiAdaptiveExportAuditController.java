package com.starpivot.module.ai.controller.admin.chat;

import com.starpivot.framework.common.pojo.CommonResult;
import com.starpivot.framework.common.pojo.PageResult;
import com.starpivot.module.ai.controller.admin.chat.vo.audit.AiAdaptiveExportAuditPageReqVO;
import com.starpivot.module.ai.dal.dataobject.audit.AiAdaptiveExportAuditDO;
import com.starpivot.module.ai.service.audit.AiAdaptiveExportAuditService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import static com.starpivot.framework.common.pojo.CommonResult.success;

/**
 * 导出审计查询（T63 / FR-53 / AC-12）：按操作人、菜单、格式、结果、会话/轮次与时间检索。
 * 审计行包含自适应呈现定义、筛选与调整，不包含完整导出文件内容。
 */
@Tag(name = "管理后台 - AI 自适应导出审计")
@RestController
@RequestMapping("/ai/adaptive/export-audit")
@Validated
public class AiAdaptiveExportAuditController {

    @Resource
    private AiAdaptiveExportAuditService exportAuditService;

    @Operation(summary = "获得导出审计分页")
    @GetMapping("/page")
    @PreAuthorize("@ss.hasPermission('ai:chat-conversation:query')")
    public CommonResult<PageResult<AiAdaptiveExportAuditDO>> getAuditPage(
            @Valid AiAdaptiveExportAuditPageReqVO reqVO) {
        return success(exportAuditService.getAuditPage(reqVO));
    }

    @Operation(summary = "获得导出审计详情")
    @GetMapping("/get")
    @Parameter(name = "id", description = "审计记录编号", required = true)
    @PreAuthorize("@ss.hasPermission('ai:chat-conversation:query')")
    public CommonResult<AiAdaptiveExportAuditDO> getAudit(@RequestParam("id") Long id) {
        return success(exportAuditService.getAudit(id));
    }

}
