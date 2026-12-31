package com.starpivot.module.ai.service.adaptive;

import com.starpivot.framework.common.util.json.JsonUtils;
import com.starpivot.module.ai.dal.dataobject.adaptive.AiAdaptivePlanDO;
import com.starpivot.module.ai.dal.dataobject.adaptive.AiAdaptiveTurnDO;
import com.starpivot.module.ai.dal.dataobject.chat.AiChatConversationDO;
import com.starpivot.module.ai.dal.mysql.adaptive.AiAdaptivePlanMapper;
import com.starpivot.module.ai.dal.mysql.adaptive.AiAdaptiveTurnMapper;
import com.starpivot.module.ai.service.chat.AiChatConversationService;
import com.starpivot.module.ai.service.verifier.AiVerifierService;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * T53 数据集快照服务。
 *
 * <p>ValidatedDataset 由 verifier 的 dataset 子命令（Python 纯标准库）确定性生成：只消费
 * 本轮已经通过 T24/T25 校验的工具结果，不调用模型、不访问数据库、不新增 MCP。落库使用
 * REQUIRES_NEW，快照失败只记 WARN，不影响主对话返回（与 T26 审计落库同一隔离原则）。
 */
@Service
@Slf4j
public class AiAdaptiveTurnServiceImpl implements AiAdaptiveTurnService {

    @Resource
    private AiVerifierService aiVerifierService;
    @Resource
    private AiAdaptiveTurnMapper adaptiveTurnMapper;
    @Resource
    private AiAdaptivePlanMapper adaptivePlanMapper;
    @Resource
    private AiChatConversationService chatConversationService;

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW, rollbackFor = Exception.class)
    public void captureTurn(Long conversationId, Long turnId, Long assistantMessageId, Long userId,
                            Long roleId, String validationMode, List<Map<String, Object>> tools) {
        if (conversationId == null || turnId == null || assistantMessageId == null) {
            return;
        }
        // 秒级截断：dataset.dataRef.validatedAt 字符串与数据库 datetime / API validatedAt 必须同值。
        OffsetDateTime now = OffsetDateTime.now().truncatedTo(ChronoUnit.SECONDS);
        String validatedAt = now.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
        Map<String, Object> dataset = aiVerifierService.buildDataset(
                String.valueOf(turnId), validatedAt, validationMode, tools);
        if (dataset == null) {
            log.warn("[T53] 数据集快照生成失败，跳过落库 conversationId={} turnId={}", conversationId, turnId);
            return;
        }
        Object dataRefObject = dataset.get("dataRef");
        String fingerprint = null;
        if (dataRefObject instanceof Map) {
            Object fp = ((Map<?, ?>) dataRefObject).get("datasetFingerprint");
            fingerprint = fp == null ? null : String.valueOf(fp);
        }
        String datasetJson = JsonUtils.toJsonString(dataset);
        AiAdaptiveTurnDO existing = adaptiveTurnMapper.selectByTurn(conversationId, turnId);
        LocalDateTime nowLocal = now.toLocalDateTime();
        if (existing == null) {
            AiAdaptiveTurnDO turn = new AiAdaptiveTurnDO();
            turn.setConversationId(conversationId);
            turn.setTurnId(turnId);
            turn.setAssistantMessageId(assistantMessageId);
            turn.setUserId(userId);
            turn.setRoleId(roleId);
            turn.setStatus(String.valueOf(dataset.get("status")));
            turn.setValidationMode(validationMode);
            turn.setDatasetFingerprint(fingerprint);
            turn.setValidatedAt(nowLocal);
            turn.setDatasetJson(datasetJson);
            turn.setCreateTime(nowLocal);
            turn.setUpdateTime(nowLocal);
            adaptiveTurnMapper.insert(turn);
        } else {
            existing.setAssistantMessageId(assistantMessageId);
            existing.setUserId(userId);
            existing.setRoleId(roleId);
            existing.setStatus(String.valueOf(dataset.get("status")));
            existing.setValidationMode(validationMode);
            existing.setDatasetFingerprint(fingerprint);
            existing.setValidatedAt(nowLocal);
            existing.setDatasetJson(datasetJson);
            existing.setUpdateTime(nowLocal);
            adaptiveTurnMapper.updateById(existing);
        }
        log.info("[T53] 已绑定轮次数据集 conversationId={} turnId={} assistantMessageId={} status={} rows={} fingerprint={}",
                conversationId, turnId, assistantMessageId, dataset.get("status"),
                dataset.get("rowCount"), fingerprint);
    }

    @Override
    public AiAdaptiveTurnDO getTurn(Long conversationId, Long turnId) {
        if (conversationId == null || turnId == null) {
            return null;
        }
        return adaptiveTurnMapper.selectByTurn(conversationId, turnId);
    }

    @Override
    public List<Map<String, Object>> getHistory(String kind, Long userId) {
        List<Map<String, Object>> result = new ArrayList<>();
        if (userId == null) {
            return result;
        }
        java.util.Set<Long> seen = new java.util.LinkedHashSet<>();
        // 取该类型最近方案（desc），按会话去重并只保留当前用户拥有的会话；最多 20 条。
        for (AiAdaptivePlanDO plan : adaptivePlanMapper.selectRecentByKind(kind, 200)) {
            if (!seen.add(plan.getConversationId())) {
                continue;
            }
            AiChatConversationDO conversation = chatConversationService.getChatConversation(plan.getConversationId());
            if (conversation == null || !Objects.equals(conversation.getUserId(), userId)) {
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("conversationId", conversation.getId());
            item.put("title", conversation.getTitle());
            item.put("roleId", conversation.getRoleId());
            item.put("modelId", conversation.getModelId());
            item.put("model", conversation.getModel());
            item.put("lastTurnId", plan.getTurnId());
            item.put("kind", kind);
            item.put("status", plan.getStatus());
            item.put("stage", plan.getStage());
            item.put("updatedAt", plan.getUpdateTime() == null ? null : plan.getUpdateTime().toString());
            result.add(item);
            if (result.size() >= 20) {
                break;
            }
        }
        return result;
    }

}
