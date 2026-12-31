package com.starpivot.module.ai.controller.admin.chat;

import com.starpivot.framework.common.pojo.CommonResult;
import com.starpivot.module.ai.dal.dataobject.focus.AiEntityRuleDO;
import com.starpivot.module.ai.service.focus.AiEntityRuleService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

import static com.starpivot.framework.common.pojo.CommonResult.success;

/**
 * 实体识别规则注册表（T27 / FR-28）。
 *
 * <p>规则由各系统声明在 ai_entity_rule 表：MES 工单号、WMS 批号、ERP 订单号等。
 * 管理端可查看规则、预览文本命中、并新增/删除规则（新增一条规则即刻生效，无需改代码或重启）。
 */
@Tag(name = "管理后台 - 实体识别规则注册表")
@RestController
@RequestMapping("/ai/entity-rule")
@Slf4j
public class AiEntityRuleController {

    @Resource
    private AiEntityRuleService entityRuleService;

    @Operation(summary = "查看实体识别规则")
    @GetMapping("/list")
    @PreAuthorize("@ss.hasPermission('ai:chat-conversation:query')")
    public CommonResult<List<AiEntityRuleDO>> list(@RequestParam(value = "entityType", required = false) String entityType,
                                                   @RequestParam(value = "enabled", required = false) Boolean enabled) {
        return success(entityRuleService.listRules(entityType, enabled));
    }

    @Operation(summary = "预览文本的实体命中结果")
    @GetMapping("/extract")
    @PreAuthorize("@ss.hasPermission('ai:chat-conversation:query')")
    public CommonResult<List<AiEntityRuleService.EntityMatch>> extract(@RequestParam("text") String text) {
        return success(entityRuleService.extract(text));
    }

    @Operation(summary = "新增实体识别规则（即时生效，无需重启）")
    @PostMapping("/create")
    @PreAuthorize("@ss.hasPermission('ai:chat-conversation:query')")
    public CommonResult<Long> create(@RequestBody AiEntityRuleDO rule) {
        return success(entityRuleService.createRule(rule));
    }

    @Operation(summary = "删除实体识别规则")
    @DeleteMapping("/delete")
    @PreAuthorize("@ss.hasPermission('ai:chat-conversation:query')")
    public CommonResult<Boolean> delete(@RequestParam("id") Long id) {
        entityRuleService.deleteRule(id);
        return success(true);
    }

}
