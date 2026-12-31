package com.starpivot.module.ai.service.focus;

import com.starpivot.module.ai.dal.dataobject.focus.AiEntityRuleDO;
import com.starpivot.module.ai.dal.mysql.focus.AiEntityRuleMapper;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * 实体识别规则注册表（T27 / FR-28）。
 *
 * <p>规则由各业务系统在 ai_entity_rule 表中声明（MES 工单号、WMS 批号、ERP 订单号…）。
 * 识别时按需读取全部启用规则并逐条做正则匹配，**不做缓存**：新增/停用一条规则立即生效，
 * 不需要改 Java 代码或提示词，也不需要重启。
 *
 * <p>ASCII 字母数字/连字符边界：避免把 SO-2026-0101 这样的子串从更长的编号中间截出来。
 */
@Slf4j
@Service
public class AiEntityRuleService {

    @Resource
    private AiEntityRuleMapper ruleMapper;

    /** 一条命中：哪个类型、完整值、哪个系统/规则、起始位置。 */
    public record EntityMatch(String entityType, String entityLabel, String entityValue,
                              String systemCode, String ruleCode, int start, int end, int priority) {
    }

    public List<AiEntityRuleDO> listRules(String entityType, Boolean enabled) {
        return ruleMapper.selectRuleList(entityType, enabled);
    }

    public Long createRule(AiEntityRuleDO rule) {
        if (rule == null) {
            throw new IllegalArgumentException("规则不能为空");
        }
        if (isBlank(rule.getRuleCode()) || isBlank(rule.getSystemCode()) || isBlank(rule.getEntityType())
                || isBlank(rule.getRuleName()) || isBlank(rule.getRulePattern())) {
            throw new IllegalArgumentException("ruleCode / systemCode / entityType / ruleName / pattern 均必填");
        }
        if (rule.getPriorityNo() == null) {
            rule.setPriorityNo(100);
        }
        if (rule.getEnabled() == null) {
            rule.setEnabled(Boolean.TRUE);
        }
        validatePattern(rule.getRulePattern());
        if (ruleMapper.selectByRuleCode(rule.getRuleCode()) != null) {
            throw new IllegalArgumentException("规则编码已存在：" + rule.getRuleCode());
        }
        if (isBlank(rule.getEntityLabel())) {
            rule.setEntityLabel(defaultLabel(rule.getEntityType()));
        }
        LocalDateTime now = LocalDateTime.now();
        rule.setId(null);
        rule.setCreateTime(now);
        rule.setUpdateTime(now);
        ruleMapper.insert(rule);
        return rule.getId();
    }

    public void deleteRule(Long id) {
        ruleMapper.deleteById(id);
    }

    /** 按当前启用的规则扫描文本，返回不重复的命中（按首次出现位置 + priority 排序）。 */
    public List<EntityMatch> extract(String text) {
        if (text == null || text.isEmpty()) {
            return List.of();
        }
        List<AiEntityRuleDO> rules = ruleMapper.selectEnabledOrdered();
        List<EntityMatch> raw = new ArrayList<>();
        for (AiEntityRuleDO rule : rules) {
            if (rule == null || isBlank(rule.getRulePattern())) {
                continue;
            }
            Pattern pattern;
            try {
                pattern = Pattern.compile(rule.getRulePattern(), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
            } catch (PatternSyntaxException e) {
                log.warn("[EntityRule] 规则 {} 的正则无效，已跳过：{}", rule.getRuleCode(), e.getMessage());
                continue;
            }
            Matcher matcher = pattern.matcher(text);
            while (matcher.find()) {
                int start = matcher.start();
                int end = matcher.end();
                if (start == end || !isAsciiBoundary(text, start, end)) {
                    continue;
                }
                raw.add(new EntityMatch(rule.getEntityType(),
                        isBlank(rule.getEntityLabel()) ? defaultLabel(rule.getEntityType()) : rule.getEntityLabel(),
                        matcher.group().toUpperCase(Locale.ROOT), rule.getSystemCode(), rule.getRuleCode(),
                        start, end, rule.getPriorityNo() == null ? 100 : rule.getPriorityNo()));
            }
        }
        raw.sort(Comparator.comparingInt(EntityMatch::start)
                .thenComparingInt(EntityMatch::priority)
                .thenComparing(EntityMatch::ruleCode));
        // 同一类型 + 同一个值只保留一个命中（保留首次出现的位置）
        LinkedHashMap<String, EntityMatch> unique = new LinkedHashMap<>();
        for (EntityMatch match : raw) {
            unique.putIfAbsent(match.entityType() + "|" + match.entityValue(), match);
        }
        return new ArrayList<>(unique.values());
    }

    /** 各系统的编码值均为 ASCII 大写，统一转大写后比较；边界只按 ASCII 字母数字/连字符判断（中文紧邻也算边界）。 */
    private static boolean isAsciiBoundary(String text, int start, int end) {
        if (start > 0 && isCodeChar(text.charAt(start - 1), true)) {
            return false;
        }
        return end >= text.length() || !isCodeChar(text.charAt(end), false);
    }

    private static boolean isCodeChar(char c, boolean previous) {
        boolean asciiAlnum = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9');
        return asciiAlnum || c == '-';
    }

    private static void validatePattern(String pattern) {
        try {
            Pattern.compile(pattern);
        } catch (PatternSyntaxException e) {
            throw new IllegalArgumentException("规则正则无效：" + e.getMessage());
        }
    }

    public static String defaultLabel(String entityType) {
        if (AiChatFocusService.TYPE_WORK_ORDER.equals(entityType)) {
            return "工单";
        }
        if (AiChatFocusService.TYPE_BATCH.equals(entityType)) {
            return "批次";
        }
        if (AiChatFocusService.TYPE_ORDER.equals(entityType)) {
            return "订单";
        }
        return entityType;
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

}
