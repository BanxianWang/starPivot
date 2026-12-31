package com.starpivot.mcp.composite.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.starpivot.mcp.composite.dto.CompositeCommonView.Warning;

import java.math.BigDecimal;
import java.util.List;

/**
 * 复合视图共用的 JSON 取值与口径辅助。
 *
 * <p>所有取值都必须「缺失即 null」：不补 0、不补空串、不按相邻记录推算（FR-14）。
 */
final class JsonSupport {

    private JsonSupport() {
    }

    static String text(JsonNode node, String field, String fallback) {
        if (node == null) {
            return fallback;
        }
        JsonNode value = node.path(field);
        if (value.isMissingNode() || value.isNull()) {
            return fallback;
        }
        String text = value.asText();
        return text == null || text.isBlank() ? fallback : text;
    }

    static BigDecimal decimal(JsonNode node, String field) {
        if (node == null) {
            return null;
        }
        return decimalOf(node.path(field));
    }

    static BigDecimal decimalOf(JsonNode value) {
        if (value == null || value.isMissingNode() || value.isNull() || value.isContainerNode()) {
            return null;
        }
        try {
            return new BigDecimal(value.asText().trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** 数量对象 {@code {value, unit, ...}} 的 value。 */
    static BigDecimal qtyValue(JsonNode quantity) {
        return decimal(quantity, "value");
    }

    /** 数量对象的单位（归一后单位）。 */
    static String qtyUnit(JsonNode quantity) {
        return text(quantity, "unit", null);
    }

    /** 时间对象 {@code {value, missing, ...}} 的 value；missing=true 时返回 null。 */
    static String timeValue(JsonNode timeField) {
        if (timeField == null || timeField.isMissingNode() || timeField.isNull()) {
            return null;
        }
        if (timeField.path("missing").asBoolean(false)) {
            return null;
        }
        return text(timeField, "value", null);
    }

    static Integer intValue(JsonNode node, String field) {
        if (node == null) {
            return null;
        }
        JsonNode value = node.path(field);
        if (value.isMissingNode() || value.isNull() || value.isContainerNode()) {
            return null;
        }
        return value.asInt();
    }

    static boolean boolValue(JsonNode node, String field) {
        return node != null && node.path(field).asBoolean(false);
    }

    static String plain(BigDecimal value) {
        return value == null ? "null" : value.stripTrailingZeros().toPlainString();
    }

    static String nz(String value) {
        return value == null ? "未记录" : value;
    }

    static boolean isSameUnit(String left, String right) {
        if (left == null || right == null) {
            return false;
        }
        return left.trim().equalsIgnoreCase(right.trim());
    }

    /** 去掉无意义的尾零，避免 JSON 出现 6E+2 这类科学计数法。 */
    static BigDecimal norm(BigDecimal value) {
        if (value == null) {
            return null;
        }
        return new BigDecimal(value.stripTrailingZeros().toPlainString());
    }

    static void collectWarnings(JsonNode node, String prefix, List<Warning> target) {
        if (node == null) {
            return;
        }
        for (JsonNode warning : node.path("warnings")) {
            target.add(new Warning(text(warning, "code", "UNKNOWN"),
                    prefix + "." + text(warning, "field", "-"), text(warning, "detail", "")));
        }
    }

    static void collectRegisteredIssues(JsonNode node, String prefix, List<Warning> target) {
        if (node == null) {
            return;
        }
        for (JsonNode issue : node.path("registeredIssues")) {
            target.add(new Warning("REGISTERED_ISSUE_" + text(issue, "dirtyType", "UNKNOWN"),
                    prefix + "." + text(issue, "fieldName", "-"),
                    "已登记脏数据 " + text(issue, "dirtyId", "-") + "（原值 " + text(issue, "rawValue", "-")
                            + "）：处理口径 " + text(issue, "expectedBehavior", "-")));
        }
    }
}
