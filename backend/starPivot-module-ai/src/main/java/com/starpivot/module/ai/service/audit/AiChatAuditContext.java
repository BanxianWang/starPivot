package com.starpivot.module.ai.service.audit;

import com.fasterxml.jackson.databind.JsonNode;
import com.starpivot.framework.common.util.json.JsonUtils;
import com.starpivot.module.ai.dal.dataobject.audit.AiChatAuditDO;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * T26 单次对话请求的审计 / 权限上下文（ThreadLocal）。
 *
 * <p>一次 {@code sendMessage} 内只有这一个实例：{@link #open} 时登记提问者、AI 角色与字段权限范围；
 * MCP 客户端在每次工具 HTTP 请求上从当前线程读取身份，写入 {@code X-StarPivot-*} 请求头；
 * {@code TrackedToolCallback} 把每次工具调用的参数、返回摘要、耗时记进来；
 * {@code verifyAndProtect} 把校验结果记进来；请求结束时 {@link #toAuditDO()} 生成审计落库行。
 *
 * <p>线程边界：对话调用（{@code chatModel.call}）与工具调用在同一请求线程内同步完成，
 * 因此 ThreadLocal 足够；重生成复用同一个上下文，工具调用累计进同一条审计。
 *
 * <p>裁剪识别：ERP 工具包在无金额字段权限时返回 {@code detail.amountRestriction}
 * （{@code enforced=true, visible=false, trimmedFields=[...], note=原因}），这里把它抽成
 * {@code trimming} 审计明细，与提示词无关，属于工具返回的结构化事实。
 */
public final class AiChatAuditContext {

    /** 身份透传请求头：提问者编号（system_users.id） */
    public static final String HEADER_USER_ID = "X-StarPivot-User-Id";
    /** 身份透传请求头：AI 聊天角色编号（ai_chat_role.id） */
    public static final String HEADER_ROLE_ID = "X-StarPivot-Role-Id";
    /** 身份透传请求头：AI 聊天角色名称（URL 编码，避免非 ASCII 头值被 java.net.http 拒绝） */
    public static final String HEADER_ROLE_NAME = "X-StarPivot-Role-Name";
    /** 身份透传请求头：该角色获授权的字段组（逗号分隔；缺省 = 默认拒绝） */
    public static final String HEADER_FIELD_SCOPES = "X-StarPivot-Field-Scopes";
    /** 身份透传请求头：对话编号（排障用） */
    public static final String HEADER_CONVERSATION_ID = "X-StarPivot-Conversation-Id";

    public static final String STATUS_RUNNING = "RUNNING";
    public static final String STATUS_SUCCESS = "SUCCESS";
    public static final String STATUS_FAILED = "FAILED";

    private static final ThreadLocal<AiChatAuditContext> CURRENT = new ThreadLocal<>();

    private final Long userId;
    private final String userName;
    private final Long roleId;
    private final String roleName;
    private final List<String> fieldScopes;
    private final Long conversationId;
    private final String question;
    private final String model;
    private final long startedAtMs = System.currentTimeMillis();

    private final List<Map<String, Object>> toolCalls = Collections.synchronizedList(new ArrayList<>());
    private final List<Map<String, Object>> trimming = Collections.synchronizedList(new ArrayList<>());
    /** T27：本轮工具成功返回的业务 JSON 原文（仅在内存中，供焦点栈候选提取；不落审计）。 */
    private final List<String> toolPayloads = Collections.synchronizedList(new ArrayList<>());

    private volatile Map<String, Object> verification;
    private volatile String output;
    private volatile String status = STATUS_RUNNING;
    private volatile String errorMessage;

    private AiChatAuditContext(Long userId, String userName, Long roleId, String roleName,
                               List<String> fieldScopes, Long conversationId, String question, String model) {
        this.userId = userId;
        this.userName = userName;
        this.roleId = roleId;
        this.roleName = roleName;
        this.fieldScopes = fieldScopes == null ? Collections.emptyList() : new ArrayList<>(fieldScopes);
        this.conversationId = conversationId;
        this.question = question;
        this.model = model;
    }

    /** 在请求线程打开上下文；同一线程重复调用以最后一次为准。 */
    public static AiChatAuditContext open(Long userId, String userName, Long roleId, String roleName,
                                          List<String> fieldScopes, Long conversationId,
                                          String question, String model) {
        AiChatAuditContext context = new AiChatAuditContext(userId, userName, roleId, roleName,
                fieldScopes, conversationId, question, model);
        CURRENT.set(context);
        return context;
    }

    public static AiChatAuditContext current() {
        return CURRENT.get();
    }

    public void close() {
        if (CURRENT.get() == this) {
            CURRENT.remove();
        }
    }

    public Long getUserId() {
        return userId;
    }

    public String getUserName() {
        return userName;
    }

    public Long getRoleId() {
        return roleId;
    }

    public String getRoleName() {
        return roleName;
    }

    public List<String> getFieldScopes() {
        return fieldScopes;
    }

    public Long getConversationId() {
        return conversationId;
    }

    public String getQuestion() {
        return question;
    }

    public String getModel() {
        return model;
    }

    /** 记一次成功的工具调用（只保留摘要，不保留完整业务明细）。 */
    public void recordToolSuccess(String tool, String input, String output, long elapsedMs) {
        Map<String, Object> rec = new LinkedHashMap<>();
        synchronized (toolCalls) {
            rec.put("seq", toolCalls.size() + 1);
        }
        rec.put("tool", tool);
        rec.put("input", truncate(input, 2000));
        rec.put("status", "SUCCESS");
        rec.put("elapsedMs", elapsedMs);
        // SyncMcpToolCallback 的 output 是 MCP 的 content block 数组文本（[{"text":"{...}"}]），
        // 审计要记录的是工具业务返回本身：先拆出 text 再解析（T24 verifier 的 normalize_tool_entries 同口径）。
        JsonNode payload = payloadNode(output);
        int chars = payload != null ? payload.toString().length() : (output == null ? 0 : output.length());
        rec.put("resultChars", chars);
        rec.put("resultKeys", topLevelKeys(payload));
        rec.put("resultPreview", payload != null ? truncate(payload.toString(), 240) : truncate(output, 240));
        toolCalls.add(rec);
        detectTrimming(tool, input, payload);
        if (payload != null) {
            toolPayloads.add(payload.toString());
        }
    }

    /** 记一次失败的工具调用。 */
    public void recordToolFailure(String tool, String input, String error, long elapsedMs) {
        Map<String, Object> rec = new LinkedHashMap<>();
        synchronized (toolCalls) {
            rec.put("seq", toolCalls.size() + 1);
        }
        rec.put("tool", tool);
        rec.put("input", truncate(input, 2000));
        rec.put("status", "FAILED");
        rec.put("elapsedMs", elapsedMs);
        rec.put("error", truncate(error, 600));
        toolCalls.add(rec);
    }

    /** 记录一次「按角色裁剪字段」的结构化事实；由 ERP 工具返回的 amountRestriction 触发。 */
    private void detectTrimming(String tool, String input, JsonNode root) {
        if (root == null) {
            return;
        }
        JsonNode restriction = root.path("detail").path("amountRestriction");
        if (!restriction.isObject() || !restriction.path("enforced").asBoolean(false)
                || !restriction.has("visible") || restriction.path("visible").asBoolean(true)) {
            return;
        }
        Map<String, Object> trim = new LinkedHashMap<>();
        trim.put("tool", tool);
        trim.put("input", truncate(input, 600));
        trim.put("roleId", roleId);
        trim.put("roleName", roleName);
        trim.put("fieldGroup", restriction.path("fieldGroup").asText(null));
        trim.put("enforced", true);
        trim.put("visible", false);
        List<String> trimmedFields = new ArrayList<>();
        JsonNode fields = restriction.path("trimmedFields");
        if (fields.isArray()) {
            fields.forEach(node -> trimmedFields.add(node.asText()));
        }
        trim.put("trimmedFields", trimmedFields);
        trim.put("reason", restriction.path("note").asText(null));
        trimming.add(trim);
    }

    /** 校验结果（T24/T25 的 Verifier）：mode = FIRST_PASS / REGENERATED_PASS / DEGRADED / DISABLED。 */
    public void setVerification(String mode, Map<String, Object> verdict) {
        Map<String, Object> record = new LinkedHashMap<>();
        record.put("mode", mode);
        if (verdict != null) {
            record.put("passed", verdict.get("passed"));
            record.put("status", verdict.get("status"));
            record.put("reasons", verdict.get("reasons"));
            record.put("summary", verdict.get("summary"));
        }
        this.verification = record;
    }

    public void markSuccess(String finalOutput) {
        this.output = finalOutput;
        this.status = STATUS_SUCCESS;
    }

    public void markFailed(Throwable e) {
        this.status = STATUS_FAILED;
        String message = e == null ? "unknown error" : e.getClass().getSimpleName() + ": " + e.getMessage();
        this.errorMessage = truncate(message, 900);
    }

    public String getStatus() {
        return status;
    }

    public String getErrorMessage() {
        return errorMessage;
    }

    public List<Map<String, Object>> snapshotToolCalls() {
        synchronized (toolCalls) {
            List<Map<String, Object>> copy = new ArrayList<>(toolCalls.size());
            for (Map<String, Object> call : toolCalls) {
                copy.add(new LinkedHashMap<>(call));
            }
            return copy;
        }
    }

    public List<Map<String, Object>> snapshotTrimming() {
        synchronized (trimming) {
            List<Map<String, Object>> copy = new ArrayList<>(trimming.size());
            for (Map<String, Object> item : trimming) {
                copy.add(new LinkedHashMap<>(item));
            }
            return copy;
        }
    }

    /** T27：本轮（含首次与重生成）所有成功工具返回的业务 JSON 原文，用于焦点候选提取。 */
    public List<String> snapshotToolPayloads() {
        synchronized (toolPayloads) {
            return new ArrayList<>(toolPayloads);
        }
    }

    /** 生成审计落库行（T26 / FR-19）。每一列都有明确来源：谁、问了什么、调了什么、结果、输出、耗时。 */
    public AiChatAuditDO toAuditDO() {
        long elapsedMs = System.currentTimeMillis() - startedAtMs;
        List<Map<String, Object>> calls = snapshotToolCalls();
        List<Map<String, Object>> trims = snapshotTrimming();
        AiChatAuditDO audit = new AiChatAuditDO();
        audit.setConversationId(conversationId);
        audit.setUserId(userId);
        audit.setUserName(userName);
        audit.setRoleId(roleId);
        audit.setRoleName(roleName);
        audit.setQuestion(question);
        audit.setModel(model);
        Set<String> toolNames = new LinkedHashSet<>();
        for (Map<String, Object> call : calls) {
            toolNames.add(String.valueOf(call.get("tool")));
        }
        audit.setToolNames(String.join(",", toolNames));
        audit.setToolCalls(JsonUtils.toJsonString(calls));
        audit.setReturnSummary(buildReturnSummary(calls));
        audit.setFinalOutput(output);
        audit.setVerification(verification == null ? null : JsonUtils.toJsonString(verification));
        audit.setTrimming(trims.isEmpty() ? null : JsonUtils.toJsonString(trims));
        audit.setElapsedMs(elapsedMs);
        audit.setStatus(status);
        audit.setErrorMessage(errorMessage);
        audit.setCreateTime(LocalDateTime.now());
        return audit;
    }

    private static String buildReturnSummary(List<Map<String, Object>> calls) {
        if (calls.isEmpty()) {
            return "本次请求未调用工具";
        }
        StringBuilder sb = new StringBuilder();
        for (Map<String, Object> call : calls) {
            if (sb.length() > 0) {
                sb.append("\n");
            }
            sb.append("#").append(call.get("seq")).append(" ").append(call.get("tool"))
                    .append(" ").append(call.get("status")).append(" ").append(call.get("elapsedMs")).append("ms");
            if (call.get("error") != null) {
                sb.append(" error=").append(call.get("error"));
            } else {
                sb.append(" ").append(call.get("resultChars")).append("字符 keys=").append(call.get("resultKeys"));
            }
        }
        return sb.toString();
    }

    private static String topLevelKeys(String output) {
        if (output == null || output.isEmpty()) {
            return "[]";
        }
        return topLevelKeys(payloadNode(output));
    }

    private static String topLevelKeys(JsonNode root) {
        if (root == null) {
            return "[]";
        }
        List<String> keys = new ArrayList<>();
        if (root.isObject()) {
            root.fieldNames().forEachRemaining(keys::add);
        } else if (root.isArray()) {
            keys.add("[array:" + root.size() + "]");
        }
        return String.join("|", keys);
    }

    /** MCP content block 数组（[{"text":"{...}"}]）→ 业务 JSON；不是该形态时原样返回解析结果。 */
    private static JsonNode payloadNode(String output) {
        if (output == null || output.isEmpty()) {
            return null;
        }
        try {
            JsonNode root = JsonUtils.parseTree(output);
            if (root != null && root.isArray()) {
                for (JsonNode block : root) {
                    JsonNode text = block.path("text");
                    if (text.isTextual()) {
                        String inner = text.asText();
                        if (inner != null && !inner.isEmpty()
                                && (inner.charAt(0) == '{' || inner.charAt(0) == '[')) {
                            try {
                                return JsonUtils.parseTree(inner);
                            } catch (Exception ignored) {
                                // 继续找下一个 text block
                            }
                        }
                    }
                }
            }
            return root;
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }

}
