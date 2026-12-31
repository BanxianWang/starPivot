package com.starpivot.module.ai.controller.admin.chat;

import com.starpivot.framework.common.pojo.CommonResult;
import com.starpivot.module.ai.dal.dataobject.focus.AiChatFocusDO;
import com.starpivot.module.ai.service.focus.AiChatFocusService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.starpivot.framework.common.pojo.CommonResult.success;

/**
 * 会话焦点栈查询（T27 / FR-28）：用于观察每个会话的工单/批次/订单焦点及时间戳。
 */
@Tag(name = "管理后台 - 会话焦点栈")
@RestController
@RequestMapping("/ai/chat-focus")
public class AiChatFocusController {

    @Resource
    private AiChatFocusService chatFocusService;

    @Operation(summary = "查看会话焦点栈（同类型按 stackOrder 从栈顶到栈底）")
    @GetMapping("/list")
    @PreAuthorize("@ss.hasPermission('ai:chat-conversation:query')")
    public CommonResult<List<AiChatFocusDO>> list(@RequestParam("conversationId") Long conversationId) {
        return success(chatFocusService.listByConversation(conversationId));
    }

    @Operation(summary = "预览本会话注入 Prompt 的会话焦点栈系统块")
    @GetMapping("/prompt-preview")
    @PreAuthorize("@ss.hasPermission('ai:chat-conversation:query')")
    public CommonResult<Map<String, Object>> promptPreview(@RequestParam("conversationId") Long conversationId) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("conversationId", conversationId);
        result.put("promptBlock", chatFocusService.buildPromptBlock(conversationId));
        return success(result);
    }

}
