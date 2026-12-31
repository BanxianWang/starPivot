package com.starpivot.module.ai.service.focus;

import com.starpivot.module.ai.dal.dataobject.focus.AiChatFocusDO;
import com.starpivot.module.ai.dal.mysql.focus.AiChatFocusMapper;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 会话焦点栈（T27 / FR-28 / FR-05）。
 *
 * <p>维护三类焦点：工单 WORK_ORDER、批次 BATCH、订单 ORDER。每个会话每种类型是一条栈：
 * stack_order 越大越新，栈顶是最近被提及/发现的完整编号。
 * <ul>
 *   <li>用户本轮明确写出的实体：命中注册表规则就压入对应类型的栈顶（source=QUESTION）；</li>
 *   <li>工具返回中的实体：只对“本轮未明确提及且当前没有焦点”的类型，且全部工具返回去重后恰好
 *       只有一个候选时，才补为栈顶（source=TOOL_RESULT）；有多个候选视为歧义，不自动占用焦点，
 *       以此保证焦点不会在追问中漂移。</li>
 * </ul>
 * 每轮构建 Prompt 时把焦点栈作为独立的 SystemMessage 注入（不修改各角色的 system_prompt，
 * 实体规则也不写在提示词里），用于指代消解；业务数值仍以工具返回为唯一来源。
 */
@Slf4j
@Service
public class AiChatFocusService {

    public static final String TYPE_WORK_ORDER = "WORK_ORDER";
    public static final String TYPE_BATCH = "BATCH";
    public static final String TYPE_ORDER = "ORDER";

    public static final String SOURCE_QUESTION = "QUESTION";
    public static final String SOURCE_TOOL_RESULT = "TOOL_RESULT";

    private static final List<String> FOCUS_TYPES = List.of(TYPE_WORK_ORDER, TYPE_BATCH, TYPE_ORDER);
    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    @Resource
    private AiChatFocusMapper focusMapper;
    @Resource
    private AiEntityRuleService ruleService;

    /**
     * 处理用户本轮问题：按注册表提取实体并压栈（后面的值覆盖为更近的栈顶）。
     *
     * @return 本轮明确提及的焦点类型集合（供工具返回候选的过滤，避免重复补焦点）
     */
    public Set<String> applyUserMessage(Long conversationId, Long userMessageId, String content) {
        Set<String> explicitTypes = new LinkedHashSet<>();
        List<AiEntityRuleService.EntityMatch> matches = ruleService.extract(content);
        if (matches.isEmpty()) {
            return explicitTypes;
        }
        LocalDateTime now = LocalDateTime.now();
        for (AiEntityRuleService.EntityMatch match : matches) {
            push(conversationId, userMessageId, match, SOURCE_QUESTION, now);
            explicitTypes.add(match.entityType());
        }
        log.info("[Focus] conversationId={} userMessageId={} explicitTypes={} matches={}", conversationId,
                userMessageId, explicitTypes, matches.stream()
                        .map(m -> m.entityType() + ":" + m.entityValue()).collect(Collectors.joining(",")));
        return explicitTypes;
    }

    /**
     * 从本轮工具返回中补全“用户没提、目前也没有焦点”的实体类型。
     * 只有唯一候选才补；多候选不猜，保持既有焦点不动。
     */
    public void applyToolResults(Long conversationId, Long userMessageId, List<String> payloads,
                                 Set<String> explicitTypes) {
        if (payloads == null || payloads.isEmpty()) {
            return;
        }
        Map<String, LinkedHashMap<String, AiEntityRuleService.EntityMatch>> candidates = new LinkedHashMap<>();
        for (String payload : payloads) {
            if (payload == null || payload.isEmpty()) {
                continue;
            }
            for (AiEntityRuleService.EntityMatch match : ruleService.extract(payload)) {
                candidates.computeIfAbsent(match.entityType(), key -> new LinkedHashMap<>())
                        .putIfAbsent(match.entityValue(), match);
            }
        }
        if (candidates.isEmpty()) {
            return;
        }
        Set<String> existingTypes = focusMapper.selectByConversationId(conversationId).stream()
                .map(AiChatFocusDO::getEntityType).collect(Collectors.toSet());
        LocalDateTime now = LocalDateTime.now();
        for (Map.Entry<String, LinkedHashMap<String, AiEntityRuleService.EntityMatch>> entry : candidates.entrySet()) {
            String type = entry.getKey();
            if ((explicitTypes != null && explicitTypes.contains(type)) || existingTypes.contains(type)) {
                continue;
            }
            if (entry.getValue().size() != 1) {
                log.info("[Focus] conversationId={} type={} 工具返回有 {} 个候选，歧义不自动设焦点：{}",
                        conversationId, type, entry.getValue().size(), entry.getValue().keySet());
                continue;
            }
            AiEntityRuleService.EntityMatch match = entry.getValue().values().iterator().next();
            push(conversationId, userMessageId, match, SOURCE_TOOL_RESULT, now);
            existingTypes.add(type);
            log.info("[Focus] conversationId={} type={} 从工具返回唯一候选补为焦点 {}", conversationId,
                    type, match.entityValue());
        }
    }

    public List<AiChatFocusDO> listByConversation(Long conversationId) {
        return focusMapper.selectByConversationId(conversationId);
    }

    /**
     * 构建注入 Prompt 的「会话焦点栈」系统块；没有任何焦点时返回 null（不打扰原对话）。
     * 同类型栈顶显式列出，更早的历史焦点列最多 3 条；时间戳为 last_seen_at。
     */
    public String buildPromptBlock(Long conversationId) {
        List<AiChatFocusDO> rows = focusMapper.selectByConversationId(conversationId);
        if (rows.isEmpty()) {
            return null;
        }
        Map<String, List<AiChatFocusDO>> grouped = new LinkedHashMap<>();
        for (String type : FOCUS_TYPES) {
            grouped.put(type, new ArrayList<>());
        }
        for (AiChatFocusDO row : rows) {
            grouped.computeIfAbsent(row.getEntityType(), key -> new ArrayList<>()).add(row);
        }
        StringBuilder sb = new StringBuilder();
        sb.append("【会话焦点栈（T27 / FR-28，系统维护的指代上下文）】\n");
        sb.append("说明：这不是用户本轮输入，也不是业务数据来源；只用于把“它/这个/那个/上一轮/这批料/这单”等指代解析为对应类型栈顶的完整编号。所有业务数值仍必须来自本轮工具返回并标注来源。\n");
        for (Map.Entry<String, List<AiChatFocusDO>> entry : grouped.entrySet()) {
            String type = entry.getKey();
            List<AiChatFocusDO> list = entry.getValue();
            String label = list.isEmpty() ? AiEntityRuleService.defaultLabel(type) : list.get(0).getEntityLabel();
            if (list.isEmpty()) {
                sb.append("- ").append(label).append("（").append(type).append("）：当前无焦点\n");
                continue;
            }
            AiChatFocusDO top = list.get(0);
            sb.append("- ").append(label).append("（").append(type).append("）栈顶：").append(top.getEntityValue())
                    .append("｜最近提及 ").append(top.getLastSeenAt() == null ? "" : TIME_FMT.format(top.getLastSeenAt()))
                    .append("｜来源 ").append(sourceLabel(top.getSource())).append("\n");
            if (list.size() > 1) {
                sb.append("  同类型更早焦点（从新到旧）：");
                for (int i = 1; i < Math.min(list.size(), 4); i++) {
                    AiChatFocusDO old = list.get(i);
                    if (i > 1) {
                        sb.append("；");
                    }
                    sb.append(old.getEntityValue()).append("（")
                            .append(old.getLastSeenAt() == null ? "" : TIME_FMT.format(old.getLastSeenAt())).append("）");
                }
                if (list.size() > 4) {
                    sb.append(" 等共 ").append(list.size()).append(" 条");
                }
                sb.append("\n");
            }
        }
        sb.append("指代消解规则（必须遵守）：\n");
        sb.append("1）用户未写完整编号而用“它 / 这个 / 那个 / 上一轮 / 这张单 / 这批料”等指代时，按语义匹配的实体类型取该类型栈顶，并在工具查询中使用完整编号。\n");
        sb.append("2）“这个工单 / 该工单” → WORK_ORDER 栈顶；“这批料 / 这个批次 / 该批” → BATCH 栈顶；“这个订单 / 这单” → ORDER 栈顶；不得混用不同类型的编号，不得把工单号当批号或订单号。\n");
        sb.append("3）某类型“当前无焦点”时不得猜测该类型的实体，应向用户询问完整编号。\n");
        sb.append("4）用户本轮明确写出新的完整编号时以本轮新值为准（已压入栈顶）；旧值只在用户明确回指更早轮次时使用。\n");
        String block = sb.toString();
        log.info("[Focus] prompt block conversationId={} block={}", conversationId, block.replace("\n", " | "));
        return block;
    }

    private void push(Long conversationId, Long userMessageId, AiEntityRuleService.EntityMatch match,
                      String source, LocalDateTime now) {
        AiChatFocusDO existing = focusMapper.selectByValue(conversationId, match.entityType(), match.entityValue());
        long order = focusMapper.nextStackOrder(conversationId);
        if (existing != null) {
            existing.setEntityLabel(match.entityLabel());
            existing.setSystemCode(match.systemCode());
            existing.setRuleCode(match.ruleCode());
            existing.setSource(source);
            existing.setLastSeenAt(now);
            existing.setHitCount((existing.getHitCount() == null ? 1 : existing.getHitCount()) + 1);
            existing.setStackOrder(order);
            existing.setLastMessageId(userMessageId);
            focusMapper.updateById(existing);
            return;
        }
        AiChatFocusDO row = new AiChatFocusDO();
        row.setConversationId(conversationId);
        row.setEntityType(match.entityType());
        row.setEntityLabel(match.entityLabel());
        row.setEntityValue(match.entityValue());
        row.setSystemCode(match.systemCode());
        row.setRuleCode(match.ruleCode());
        row.setSource(source);
        row.setFirstSeenAt(now);
        row.setLastSeenAt(now);
        row.setHitCount(1);
        row.setStackOrder(order);
        row.setLastMessageId(userMessageId);
        focusMapper.insert(row);
    }

    private static String sourceLabel(String source) {
        if (SOURCE_QUESTION.equals(source)) {
            return "用户提问";
        }
        if (SOURCE_TOOL_RESULT.equals(source)) {
            return "工具返回";
        }
        return source == null ? "" : source;
    }

}
