package com.starpivot.mcp.erp.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.starpivot.mcp.erp.dto.SalesOrderView;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.mcp.McpToolUtils;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * ERP 工具包的字段级权限裁剪（T26 / FR-27）。
 *
 * <p>链路：应用基座按 AI 聊天角色把获授权的字段组（ai_chat_role.field_scopes）放进
 * {@code X-StarPivot-Field-Scopes} 请求头 → ERP-MCP 的 Streamable HTTP 传输层用
 * contextExtractor 把请求头放进 McpTransportContext → Spring AI 把 McpSyncServerExchange
 * 放进 @Tool 方法的 ToolContext → 本类读取并执行字段级裁剪。
 *
 * <p>安全默认：没有身份头（例如绕过基座直接调用 /mcp，或由其他 MCP 包代取）时
 * 视为「未授权」，金额字段整体省略，而不是返回原值。这是最小权限原则。
 *
 * <p>裁剪只发生在金额字段组 {@link #FIELD_GROUP_AMOUNT}（订单头 totalAmount、行
 * unitPrice / lineAmount）：无权限时把这些键从返回 JSON 中删掉（不是置 0、不是置 null），
 * 同时以 amountRestriction + FIELD_TRIMMED 告警说明「因角色权限被裁剪，不是字段缺失」。
 * 应用基座解析到这个结构化标识后把裁剪行为写入 ai_chat_audit.trimming。
 */
public final class FieldAccessGuard {

    /** 字段组：ERP 销售订单金额（totalAmount / lines[].unitPrice / lines[].lineAmount） */
    public static final String FIELD_GROUP_AMOUNT = "erp.sales_order.amount";

    /** 请求头键名（McpTransportContext 里统一使用小写） */
    public static final String HEADER_USER_ID = "x-starpivot-user-id";
    public static final String HEADER_ROLE_ID = "x-starpivot-role-id";
    public static final String HEADER_ROLE_NAME = "x-starpivot-role-name";
    public static final String HEADER_FIELD_SCOPES = "x-starpivot-field-scopes";
    public static final String HEADER_CONVERSATION_ID = "x-starpivot-conversation-id";

    private static final ObjectMapper JSON = new ObjectMapper();

    private static final List<String> TRIMMED_FIELDS = List.of(
            "detail.totalAmount", "detail.lines[].unitPrice", "detail.lines[].lineAmount");

    private FieldAccessGuard() {
    }

    /** 当前工具调用解析出的字段权限（默认拒绝）。 */
    public record Access(boolean amountAllowed, String roleLabel, String roleId, String scopes) {
    }

    /**
     * 从 ToolContext 里的 MCP 交换对象读取请求头并算出权限。
     * 拿不到 exchange / transportContext / 请求头时返回默认拒绝。
     */
    public static Access resolve(ToolContext toolContext) {
        String scopes = null;
        String roleName = null;
        String roleId = null;
        if (toolContext != null) {
            Optional<McpSyncServerExchange> exchange = McpToolUtils.getMcpExchange(toolContext);
            if (exchange.isPresent()) {
                McpTransportContext transportContext = exchange.get().transportContext();
                if (transportContext != null) {
                    scopes = text(transportContext.get(HEADER_FIELD_SCOPES));
                    roleName = urlDecode(text(transportContext.get(HEADER_ROLE_NAME)));
                    roleId = text(transportContext.get(HEADER_ROLE_ID));
                }
            }
        }
        boolean amountAllowed = false;
        if (scopes != null) {
            for (String scope : scopes.split(",")) {
                if (FIELD_GROUP_AMOUNT.equals(scope.trim())) {
                    amountAllowed = true;
                    break;
                }
            }
        }
        String roleLabel;
        if (roleName != null && !roleName.isBlank()) {
            roleLabel = roleName;
        } else if (roleId != null && !roleId.isBlank()) {
            roleLabel = "role#" + roleId;
        } else {
            roleLabel = "未识别角色";
        }
        return new Access(amountAllowed, roleLabel, roleId, scopes);
    }

    /**
     * 按权限处理销售订单返回：无金额权限时对返回 JSON 做字段级裁剪并给出原因。
     * 有权限时也把 amountRestriction 标为 enforced=true / visible=true，证明权限已被评估。
     */
    public static JsonNode applySalesOrder(SalesOrderView.Result result, Access access) {
        ObjectNode root = JSON.valueToTree(result);
        if (result == null || !result.found() || result.detail() == null) {
            return root;
        }
        JsonNode detailNode = root.get("detail");
        if (!(detailNode instanceof ObjectNode detail)) {
            return root;
        }
        boolean allowed = access != null && access.amountAllowed();
        String roleLabel = access == null ? "未识别角色" : access.roleLabel();
        if (allowed) {
            detail.set("amountRestriction", amountRestrictionNode(access, true, List.of(),
                    "当前角色（" + roleLabel + "）已获金额字段查看权限（" + FIELD_GROUP_AMOUNT
                            + "），金额字段原样返回。"));
            return root;
        }

        // 1) 真正从返回 JSON 中省略金额字段（不是置 0、不是置 null）
        detail.remove("totalAmount");
        JsonNode lines = detail.get("lines");
        if (lines instanceof ArrayNode lineArray) {
            for (JsonNode line : lineArray) {
                if (line instanceof ObjectNode lineObject) {
                    lineObject.remove("unitPrice");
                    lineObject.remove("lineAmount");
                }
            }
        }

        String reason = "当前角色（" + roleLabel + "）无金额字段查看权限（字段组 " + FIELD_GROUP_AMOUNT
                + " 未授权），已按角色权限整体省略 totalAmount / unitPrice / lineAmount。"
                + "这是权限裁剪，不是字段缺失，也不是 0；不得猜测、反推或用其他字段推算金额。"
                + "请直接向用户说明该字段因当前角色权限被裁剪。";

        // 2) 去掉与金额缺失/登记项有关的告警，避免和「权限裁剪」的口径混淆（不改动其他告警）
        JsonNode warnings = detail.get("warnings");
        if (warnings instanceof ArrayNode warningArray) {
            ArrayNode kept = JSON.createArrayNode();
            for (JsonNode warning : warningArray) {
                if (!isAmountRelated(warning.path("field").asText(""))) {
                    kept.add(warning);
                }
            }
            ObjectNode trimmedWarning = JSON.createObjectNode();
            trimmedWarning.put("code", "FIELD_TRIMMED");
            trimmedWarning.put("field", "totalAmount, unitPrice, lineAmount");
            trimmedWarning.put("detail", "金额字段已被权限裁剪并整体省略：字段组 " + FIELD_GROUP_AMOUNT
                    + " 未授权给当前角色（" + roleLabel + "）。这不是字段缺失，不得补 0 或推算。");
            kept.add(trimmedWarning);
            detail.set("warnings", kept);
        }
        JsonNode issues = detail.get("registeredIssues");
        if (issues instanceof ArrayNode issueArray) {
            ArrayNode kept = JSON.createArrayNode();
            for (JsonNode issue : issueArray) {
                if (!isAmountRelated(issue.path("fieldName").asText(""))) {
                    kept.add(issue);
                }
            }
            detail.set("registeredIssues", kept);
        }

        // 3) 把裁剪行为作为结构化事实返回给应用基座（由它写入审计）
        detail.set("amountRestriction", amountRestrictionNode(access, false, TRIMMED_FIELDS, reason));
        return root;
    }

    private static ObjectNode amountRestrictionNode(Access access, boolean visible, List<String> trimmedFields,
                                                    String note) {
        ObjectNode node = JSON.createObjectNode();
        node.put("enforced", true);
        node.put("visible", visible);
        node.put("fieldGroup", FIELD_GROUP_AMOUNT);
        node.put("roleId", access == null ? null : access.roleId());
        node.put("role", access == null ? null : access.roleLabel());
        ArrayNode trimmed = JSON.createArrayNode();
        for (String field : trimmedFields) {
            trimmed.add(field);
        }
        node.set("trimmedFields", trimmed);
        node.put("note", note);
        return node;
    }

    private static boolean isAmountRelated(String field) {
        if (field == null || field.isBlank()) {
            return false;
        }
        String normalized = field.toLowerCase(Locale.ROOT).replace("_", "");
        return normalized.contains("totalamount") || normalized.contains("unitprice")
                || normalized.contains("lineamount");
    }

    private static String text(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static String urlDecode(String value) {
        if (value == null) {
            return null;
        }
        try {
            return URLDecoder.decode(value, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return value;
        }
    }

}
