package com.starpivot.module.ai.service.adaptive;

import com.fasterxml.jackson.databind.JsonNode;
import com.starpivot.framework.common.exception.ServiceException;
import com.starpivot.framework.security.core.service.SecurityFrameworkService;
import com.starpivot.module.ai.dal.dataobject.model.AiChatRoleDO;
import com.starpivot.module.ai.service.model.AiChatRoleService;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Service;

import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * T61 / FR-52：AI 报表与 AI 图表的数据范围守卫。
 *
 * <p>三层约束：
 * <ol>
 *   <li>菜单权限：report 需要 {@code ai:report:query}，chart 需要 {@code ai:chart:query}；
 *       由 system_menu.permission 承载，角色没有菜单授权即无此权限（超管除外）。</li>
 *   <li>字段级裁剪：读取已持久化的数据集/呈现方案时，按对话绑定角色当前的 fieldScopes
 *       再校验一次；角色失去金额字段组后，含 totalAmount / unitPrice / lineAmount 的旧成果
 *       不得继续在右栏显示或导出，避免“查询时有权限、导出时已撤权”仍泄露。</li>
 *   <li>会话归属由各控制器按 conversation.userId 校验；本守卫只做菜单与字段范围。</li>
 * </ol>
 *
 * <p>本守卫不修改数据，不调用模型或 MCP。抛出 code=403 的 ServiceException，消息为可读原因。
 */
@Service
public class AiAdaptiveAccessGuard {

    public static final String KIND_REPORT = "report";
    public static final String KIND_CHART = "chart";
    public static final String PERMISSION_REPORT = "ai:report:query";
    public static final String PERMISSION_CHART = "ai:chart:query";

    /** 字段组 → 受保护字段叶名（小写）；与 ERP FieldAccessGuard 的 amount 字段组保持一致。 */
    private static final Map<String, List<String>> FIELD_GROUP_LEAVES = Map.of(
            "erp.sales_order.amount", List.of("totalamount", "unitprice", "lineamount"));

    /** 展示文案类字段不参与“字段引用”扫描，避免说明性文字提到字段名被误判为泄露。 */
    private static final Set<String> SAFE_TEXT_KEYS = Set.of(
            "title", "subtitle", "label", "display", "notes", "note", "reason", "description",
            "dataAsOf", "sources", "fallback", "degreereason");

    @Resource
    private SecurityFrameworkService securityFrameworkService;
    @Resource
    private AiChatRoleService chatRoleService;

    /** 归一化 kind；非法值抛 400。 */
    public String normalizeKind(String kind) {
        String k = kind == null || kind.trim().isEmpty() ? KIND_REPORT : kind.trim().toLowerCase(Locale.ROOT);
        if (!KIND_REPORT.equals(k) && !KIND_CHART.equals(k)) {
            throw new ServiceException(400, "不支持的成果类型：" + kind + "（仅支持 report / chart）");
        }
        return k;
    }

    public String menuName(String kind) {
        return KIND_CHART.equals(normalizeKind(kind)) ? "AI 图表" : "AI 报表";
    }

    public String permission(String kind) {
        return KIND_CHART.equals(normalizeKind(kind)) ? PERMISSION_CHART : PERMISSION_REPORT;
    }

    /** 菜单权限守卫：当前登录账号缺菜单权限时抛出可读 403。 */
    public void checkMenu(String kind) {
        String k = normalizeKind(kind);
        String perm = permission(k);
        if (!securityFrameworkService.hasPermission(perm)) {
            throw new ServiceException(403, "无权访问 " + menuName(k) + "：当前账号缺少菜单权限 " + perm
                    + "，请联系管理员为角色授予该菜单");
        }
    }

    /**
     * 按对话绑定的 AI 聊天角色当前的字段授权，复检数据集与呈现方案是否包含受保护字段。
     * 任一受保护字段出现在数据字段/行键或方案的结构化字段引用中即拒绝（403）。
     */
    public void checkRoleDatasetScope(Long roleId, JsonNode datasetNode, JsonNode presentationNode) {
        List<String> scopes = List.of();
        String roleLabel = "未绑定角色";
        if (roleId != null) {
            AiChatRoleDO role = chatRoleService.getChatRole(roleId);
            if (role == null) {
                throw new ServiceException(403, "对话绑定的分析角色不存在或已停用，无法读取或导出该成果");
            }
            roleLabel = role.getName() == null ? ("role#" + roleId) : role.getName();
            scopes = role.getFieldScopes() == null ? List.of() : role.getFieldScopes();
        }
        for (Map.Entry<String, List<String>> group : FIELD_GROUP_LEAVES.entrySet()) {
            if (scopes.contains(group.getKey())) {
                continue;
            }
            List<String> leaves = group.getValue();
            String leakedField = findDatasetField(datasetNode, leaves);
            if (leakedField != null) {
                throw new ServiceException(403, "无权读取该成果：当前角色（" + roleLabel + "）缺少字段组 "
                        + group.getKey() + " 的授权，数据中包含受保护字段 " + leakedField + "，已拒绝读取与导出");
            }
            String leakedRef = findPresentationRef(presentationNode, leaves);
            if (leakedRef != null) {
                throw new ServiceException(403, "无权读取该成果：当前角色（" + roleLabel + "）缺少字段组 "
                        + group.getKey() + " 的授权，呈现配置引用了受保护字段 " + leakedRef + "，已拒绝读取与导出");
            }
        }
    }

    private static String findDatasetField(JsonNode datasetNode, List<String> leaves) {
        if (datasetNode == null || datasetNode.isNull()) {
            return null;
        }
        JsonNode fields = datasetNode.path("fields");
        if (fields.isArray()) {
            for (JsonNode f : fields) {
                String path = f.path("path").asText("");
                if (matchesLeaf(path, leaves)) {
                    return path;
                }
            }
        }
        JsonNode rows = datasetNode.path("rows");
        if (rows.isArray()) {
            for (JsonNode row : rows) {
                if (!row.isObject()) {
                    continue;
                }
                Iterator<String> names = row.fieldNames();
                while (names.hasNext()) {
                    String name = names.next();
                    if (matchesLeaf(name, leaves)) {
                        return name;
                    }
                }
            }
        }
        return null;
    }

    private static String findPresentationRef(JsonNode node, List<String> leaves) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (node.isTextual()) {
            return matchesLeaf(node.asText(), leaves) ? node.asText() : null;
        }
        if (node.isArray()) {
            for (JsonNode child : node) {
                String hit = findPresentationRef(child, leaves);
                if (hit != null) {
                    return hit;
                }
            }
            return null;
        }
        if (node.isObject()) {
            Iterator<Map.Entry<String, JsonNode>> it = node.fields();
            while (it.hasNext()) {
                Map.Entry<String, JsonNode> e = it.next();
                if (SAFE_TEXT_KEYS.contains(e.getKey())) {
                    continue;
                }
                if (matchesLeaf(e.getKey(), leaves)) {
                    return e.getKey();
                }
                String hit = findPresentationRef(e.getValue(), leaves);
                if (hit != null) {
                    return hit;
                }
            }
        }
        return null;
    }

    private static boolean matchesLeaf(String text, List<String> leaves) {
        if (text == null) {
            return false;
        }
        String s = text.trim();
        int dot = s.lastIndexOf('.');
        if (dot >= 0) {
            s = s.substring(dot + 1);
        }
        String leaf = s.replace("[]", "").replace("[", "").replace("]", "").toLowerCase(Locale.ROOT);
        return leaves.contains(leaf);
    }
}
