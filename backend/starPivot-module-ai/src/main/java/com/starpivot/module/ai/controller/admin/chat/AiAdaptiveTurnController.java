package com.starpivot.module.ai.controller.admin.chat;

import com.fasterxml.jackson.databind.JsonNode;
import com.starpivot.framework.common.exception.ServiceException;
import com.starpivot.framework.common.pojo.CommonResult;
import com.starpivot.framework.common.util.json.JsonUtils;
import com.starpivot.module.ai.controller.admin.chat.vo.adaptive.AiAdaptiveTurnRespVO;
import com.starpivot.module.ai.controller.admin.chat.vo.adaptive.AiAdaptivePlanReqVO;
import com.starpivot.module.ai.dal.dataobject.adaptive.AiAdaptivePlanDO;
import com.starpivot.module.ai.dal.dataobject.adaptive.AiAdaptiveTurnDO;
import com.starpivot.module.ai.dal.dataobject.chat.AiChatConversationDO;
import com.starpivot.module.ai.service.adaptive.AiAdaptiveAccessGuard;
import com.starpivot.module.ai.service.adaptive.AiAdaptivePlanService;
import com.starpivot.module.ai.service.adaptive.AiAdaptiveTurnService;
import com.starpivot.module.ai.service.chat.AiChatConversationService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static com.starpivot.framework.common.pojo.CommonResult.success;
import static com.starpivot.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId;

/**
 * T53 / T54 / T61：AI 自适应成果读取、规划与历史会话入口。
 *
 * <p>只返回当前登录用户拥有的对话；菜单权限按 kind 判定（AI 报表 ai:report:query / AI 图表 ai:chart:query）；
 * 读取与规划前按对话绑定角色当前 fieldScopes 再校验一次受保护字段（T61 / FR-52）。
 * 他人对话或不存在时返回 success(null)，不泄露存在性。
 */
@Tag(name = "管理后台 - AI 自适应成果")
@RestController
@RequestMapping("/ai/adaptive")
public class AiAdaptiveTurnController {

    @Resource
    private AiAdaptiveTurnService adaptiveTurnService;
    @Resource
    private AiChatConversationService chatConversationService;
    @Resource
    private AiAdaptivePlanService adaptivePlanService;
    @Resource
    private AiAdaptiveAccessGuard accessGuard;

    @Operation(summary = "按对话 + 轮次获得已校验数据集与已持久化成果（同源绑定）")
    @GetMapping("/turn-result")
    @Parameter(name = "conversationId", description = "对话编号", required = true)
    @Parameter(name = "turnId", description = "轮次号（用户消息编号）", required = true)
    public CommonResult<AiAdaptiveTurnRespVO> getTurnResult(@RequestParam("conversationId") Long conversationId,
                                                            @RequestParam("turnId") Long turnId,
                                                            @RequestParam(value = "kind", required = false, defaultValue = "report") String kind) {
        String normalizedKind = accessGuard.normalizeKind(kind);
        accessGuard.checkMenu(normalizedKind);
        AiChatConversationDO conversation = chatConversationService.getChatConversation(conversationId);
        if (conversation == null || !Objects.equals(conversation.getUserId(), getLoginUserId())) {
            return success(null);
        }
        AiAdaptiveTurnDO turn = adaptiveTurnService.getTurn(conversationId, turnId);
        if (turn == null) {
            return success(null);
        }
        Map<String, Object> dataset;
        JsonNode datasetNode;
        try {
            dataset = JsonUtils.parseMap(turn.getDatasetJson());
            datasetNode = JsonUtils.parseTree(turn.getDatasetJson());
        } catch (Exception e) {
            throw new ServiceException(400, "该轮已校验数据快照无法解析，无法读取成果");
        }
        // T54/T57：若该轮已有持久化的 AI 呈现方案，则连同生成配置一起返回；否则保持 T53 数据快照语义。
        AiAdaptivePlanDO plan = adaptivePlanService.getPlan(conversationId, turnId, normalizedKind);
        JsonNode presentationNode = null;
        if (plan != null && plan.getPresentationJson() != null && !plan.getPresentationJson().trim().isEmpty()) {
            try {
                presentationNode = JsonUtils.parseTree(plan.getPresentationJson());
            } catch (Exception ignored) {
                presentationNode = null;
            }
        }
        // T61 / FR-52：按角色当前字段授权复检历史快照（撤权后旧成果不得继续读取）。
        accessGuard.checkRoleDatasetScope(turn.getRoleId(), datasetNode, presentationNode);

        AiAdaptiveTurnRespVO resp = new AiAdaptiveTurnRespVO();
        resp.setTurnId(turn.getTurnId());
        resp.setAssistantMessageId(turn.getAssistantMessageId());
        resp.setConversationId(turn.getConversationId());
        resp.setStatus(turn.getStatus());
        resp.setValidationMode(turn.getValidationMode());
        resp.setDataset(dataset);
        if (plan != null) {
            resp.setStatus(plan.getStatus());
            resp.setPresentation(plan.getPresentationJson() == null ? null
                    : JsonUtils.parseMap(plan.getPresentationJson()));
            Map<String, Object> planGeneration = plan.getGenerationJson() == null ? null
                    : JsonUtils.parseMap(plan.getGenerationJson());
            if (planGeneration != null) {
                resp.setGeneration(planGeneration);
                resp.setReason(plan.getReason());
                return success(resp);
            }
        }
        resp.setPresentation(null);
        Object dataRefObject = dataset == null ? null : dataset.get("dataRef");
        Object validatedAt = dataRefObject instanceof Map ? ((Map<?, ?>) dataRefObject).get("validatedAt") : null;
        resp.setValidatedAt(validatedAt == null ? null : String.valueOf(validatedAt));
        Map<String, Object> generation = new LinkedHashMap<>();
        generation.put("configVersion", "1.0");
        generation.put("stage", "DATASET_CAPTURED");
        generation.put("validationMode", turn.getValidationMode());
        generation.put("planner", null);
        generation.put("modelId", null);
        generation.put("promptVersion", null);
        generation.put("attempt", 0);
        generation.put("generatedAt", resp.getValidatedAt());
        generation.put("planFingerprint", null);
        resp.setGeneration(generation);
        return success(resp);
    }

    @Operation(summary = "历史会话：当前用户拥有且生成过该类型成果的最近会话（T64 / FR-54）")
    @GetMapping("/history")
    public CommonResult<List<Map<String, Object>>> getHistory(@RequestParam(value = "kind", required = false, defaultValue = "report") String kind) {
        String normalizedKind = accessGuard.normalizeKind(kind);
        accessGuard.checkMenu(normalizedKind);
        return success(adaptiveTurnService.getHistory(normalizedKind, getLoginUserId()));
    }

    @Operation(summary = "生成/更新当前轮 AI 报表或看板呈现方案（T54/T57/T61）")
    @PostMapping("/plan")
    public CommonResult<Map<String, Object>> plan(@RequestBody @jakarta.validation.Valid AiAdaptivePlanReqVO reqVO) {
        Map<String, Object> result = adaptivePlanService.plan(
                reqVO.getConversationId(), reqVO.getTurnId(), reqVO.getKind(), getLoginUserId());
        if (result == null) {
            return success(null);
        }
        return success(result);
    }

}
