package com.starpivot.module.ai.controller.admin.chat;

import com.starpivot.framework.common.pojo.CommonResult;
import com.starpivot.framework.common.pojo.PageResult;
import com.starpivot.module.ai.controller.admin.chat.vo.audit.AiChatAuditPageReqVO;
import com.starpivot.module.ai.dal.dataobject.audit.AiChatAuditDO;
import com.starpivot.module.ai.service.audit.AiChatAuditService;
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
 * AI 对话审计查询（T26 / FR-19）：每次会话均可按提问者、角色、会话、工具、时间检索。
 */
@Tag(name = "管理后台 - AI 对话审计")
@RestController
@RequestMapping("/ai/chat-audit")
@Validated
public class AiChatAuditController {

    @Resource
    private AiChatAuditService chatAuditService;

    @Operation(summary = "获得 AI 对话审计分页")
    @GetMapping("/page")
    @PreAuthorize("@ss.hasPermission('ai:chat-conversation:query')")
    public CommonResult<PageResult<AiChatAuditDO>> getAuditPage(@Valid AiChatAuditPageReqVO pageReqVO) {
        return success(chatAuditService.getAuditPage(pageReqVO));
    }

    @Operation(summary = "获得 AI 对话审计详情")
    @GetMapping("/get")
    @Parameter(name = "id", description = "审计记录编号", required = true)
    @PreAuthorize("@ss.hasPermission('ai:chat-conversation:query')")
    public CommonResult<AiChatAuditDO> getAudit(@RequestParam("id") Long id) {
        return success(chatAuditService.getAudit(id));
    }

}
