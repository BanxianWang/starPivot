package com.starpivot.module.ai.service.mcp;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.starpivot.module.ai.enums.McpTransportEnum;
import lombok.Data;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * MCP 客户端连接配置
 *
 * 原文是一段 JSON，兼容 MCP 官方 {@code {"mcpServers": {"<name>": {...}}}} 结构；
 * 也接受"只写一个 server 对象"的简化写法。
 *
 * 支持的形态：
 * <pre>
 * stdio：{"mcpServers":{"mes-mcp":{"type":"stdio","command":"java","args":["-jar","x.jar"],"env":{"A":"B"}}}}
 * sse：  {"mcpServers":{"mes-mcp":{"type":"sse","url":"http://127.0.0.1:48090","sseEndpoint":"/sse"}}}
 * http： {"mcpServers":{"mes-mcp":{"type":"streamable-http","url":"http://127.0.0.1:48090/mcp"}}}
 * </pre>
 *
 * 校验口径（需求书 V1.6 表 27 / FR-33）：stdio 的命令只允许白名单解释器或项目内绝对路径，
 * 且参数里不允许出现 shell 元字符 —— 因为本类不经过 shell 执行，一旦有人写成
 * {@code "java -jar a.jar && rm -rf /"} 我们宁可拒绝，也不去猜他的意图。
 */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class McpServerConfig {

    /**
     * 解释器白名单：只放运行 MCP server 常见的几种
     */
    public static final List<String> COMMAND_WHITELIST = Collections.unmodifiableList(
            Arrays.asList("java", "node", "npx", "python", "python3", "uvx", "uv", "deno", "bun", "dotnet", "go"));

    /**
     * shell 元字符：参数里出现即拒绝
     */
    private static final Pattern SHELL_META = Pattern.compile("[&|;<>`$\\n\\r]");

    /**
     * server 名：允许字母数字下划线中划线
     */
    private static final Pattern NAME_PATTERN = Pattern.compile("[A-Za-z0-9_-]{1,64}");

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * server 名（来自 mcpServers 的 key）
     */
    private String name;

    /**
     * stdio / sse / streamable-http；缺省时按字段推断
     */
    private String type;

    /**
     * stdio：可执行命令
     */
    private String command;

    /**
     * stdio：参数
     */
    private List<String> args;

    /**
     * stdio：环境变量
     */
    private Map<String, String> env;

    /**
     * sse / streamable-http：基础地址
     */
    private String url;

    /**
     * sse：SSE 端点，默认 /sse
     */
    private String sseEndpoint;

    /**
     * HTTP 头（原样透传，V1 不在页面上引导输入）
     */
    private Map<String, String> headers;

    /**
     * 单次请求超时（秒），默认 10；建连握手也用它，所以地址不可达时 10 秒内就会失败
     */
    private Integer timeoutSeconds;

    /**
     * {@code timeout} 是常见写法（很多 mcpServers 示例里用它），作为 {@link #timeoutSeconds} 的别名接受
     */
    private Integer timeout;

    // ==================== 解析 ====================

    /**
     * 解析一段配置，返回其中所有 server（通常只有一个）
     *
     * @throws IllegalArgumentException 结构不合法
     */
    public static List<McpServerConfig> parse(String json) {
        if (json == null || json.trim().isEmpty()) {
            throw new IllegalArgumentException("配置为空，请粘贴一段 JSON");
        }
        JsonNode root;
        try {
            root = MAPPER.readTree(json);
        } catch (Exception e) {
            throw new IllegalArgumentException("JSON 格式错误：" + e.getMessage());
        }
        if (root == null || !root.isObject()) {
            throw new IllegalArgumentException("配置根节点必须是 JSON 对象");
        }
        JsonNode servers = root.get("mcpServers");
        List<McpServerConfig> result = new ArrayList<>();
        if (servers != null) {
            if (!servers.isObject() || servers.isEmpty()) {
                throw new IllegalArgumentException("mcpServers 必须是非空对象");
            }
            servers.fieldNames().forEachRemaining(name -> {
                try {
                    McpServerConfig config = MAPPER.treeToValue(servers.get(name), McpServerConfig.class);
                    config.setName(name);
                    result.add(config);
                } catch (Exception e) {
                    throw new IllegalArgumentException("server[" + name + "] 解析失败：" + e.getMessage());
                }
            });
            return result;
        }
        // 简化写法：直接写一个 server 对象
        try {
            McpServerConfig config = MAPPER.treeToValue(root, McpServerConfig.class);
            if (config.getName() == null || config.getName().trim().isEmpty()) {
                throw new IllegalArgumentException("缺少 server 名：请用 {\"mcpServers\":{\"<名字>\":{...}}} 形式，或在对象里给出 name");
            }
            result.add(config);
            return result;
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("配置解析失败：" + e.getMessage());
        }
    }

    // ==================== 校验 ====================

    /**
     * 校验并补默认值，返回全部问题（空集合表示通过）
     */
    public List<String> validate() {
        List<String> errors = new ArrayList<>();
        if (name == null || !NAME_PATTERN.matcher(name).matches()) {
            errors.add("server 名只能包含字母、数字、下划线、中划线，长度 1-64");
        }
        McpTransportEnum transportEnum = resolveTransport();
        if (transportEnum == null) {
            errors.add("传输方式无法识别：请写 type（stdio / sse / streamable-http），或给出 command / url");
            return errors;
        }
        switch (transportEnum) {
            case STDIO:
                if (command == null || command.trim().isEmpty()) {
                    errors.add("stdio 模式必须填写 command");
                    break;
                }
                String firstWord = command.trim();
                boolean absolute = firstWord.matches("^[A-Za-z]:[\\\\/].*") || firstWord.startsWith("/");
                boolean whitelisted = COMMAND_WHITELIST.contains(baseName(firstWord).toLowerCase(Locale.ROOT));
                if (!absolute && !whitelisted) {
                    errors.add("stdio 命令只允许 " + String.join(" / ", COMMAND_WHITELIST)
                            + " 这类解释器，或项目内的绝对路径；不要写 cmd / powershell / bash / sh");
                }
                if (SHELL_META.matcher(command).find()) {
                    errors.add("stdio 命令不允许包含 shell 元字符");
                }
                if (args != null) {
                    for (String arg : args) {
                        if (arg != null && SHELL_META.matcher(arg).find()) {
                            errors.add("参数里不允许包含 shell 元字符：" + arg);
                            break;
                        }
                    }
                }
                break;
            case SSE:
                if (url == null || !url.matches("^https?://.+")) {
                    errors.add("sse 模式必须填写 http(s) 形式的 url");
                }
                if (sseEndpoint == null || sseEndpoint.trim().isEmpty()) {
                    sseEndpoint = "/sse";
                } else if (!sseEndpoint.startsWith("/")) {
                    errors.add("sseEndpoint 必须以 / 开头");
                }
                break;
            case STREAMABLE_HTTP:
                if (url == null || !url.matches("^https?://.+")) {
                    errors.add("streamable-http 模式必须填写 http(s) 形式的 url");
                }
                // 注意：这里不能补默认 sseEndpoint，否则 resolveTransport() 的重猜逻辑
                // 会把它当成 SSE（服务端 MCP 单端点默认是 /mcp，只有显式写了才覆盖）
                if (sseEndpoint != null && !sseEndpoint.trim().isEmpty() && !sseEndpoint.startsWith("/")) {
                    errors.add("endpoint 必须以 / 开头");
                }
                break;
            default:
                break;
        }
        if ((timeoutSeconds == null || timeoutSeconds <= 0) && timeout != null && timeout > 0) {
            timeoutSeconds = timeout;
        }
        if (timeoutSeconds == null || timeoutSeconds <= 0) {
            timeoutSeconds = 10;
        }
        return errors;
    }

    /**
     * 推断传输方式：先看 type，再按字段猜
     */
    public McpTransportEnum resolveTransport() {
        if (type != null && !type.trim().isEmpty()) {
            McpTransportEnum byType = McpTransportEnum.of(type);
            if (byType != null) {
                return byType;
            }
        }
        if (command != null && !command.trim().isEmpty()) {
            return McpTransportEnum.STDIO;
        }
        if (url != null && !url.trim().isEmpty()) {
            if ((sseEndpoint != null && !sseEndpoint.trim().isEmpty()) || url.endsWith("/sse")) {
                return McpTransportEnum.SSE;
            }
            return McpTransportEnum.STREAMABLE_HTTP;
        }
        return null;
    }

    /**
     * 派生 transport 列
     */
    public String deriveTransport() {
        McpTransportEnum transportEnum = resolveTransport();
        return transportEnum == null ? null : transportEnum.getType();
    }

    /**
     * 派生 target 列：stdio 取命令首词，HTTP 系列取 url
     */
    public String deriveTarget() {
        McpTransportEnum transportEnum = resolveTransport();
        if (transportEnum == McpTransportEnum.STDIO) {
            return command == null ? null : command.trim();
        }
        if (url == null) {
            return null;
        }
        String base = url.trim();
        String suffix = sseEndpoint == null ? "" : sseEndpoint.trim();
        // 用户可能已经在 url 里写了 /sse，这里避免派生列出现 /sse/sse
        String value = suffix.isEmpty() || base.endsWith(suffix) ? base : base + suffix;
        return value.length() > 255 ? value.substring(0, 255) : value;
    }

    /**
     * 规范化后的参数（去掉 null 项）
     */
    public List<String> safeArgs() {
        return args == null ? Collections.emptyList() : args;
    }

    /**
     * 规范化后的环境变量
     */
    public Map<String, String> safeEnv() {
        return env == null ? Collections.emptyMap() : new LinkedHashMap<>(env);
    }

    public Map<String, String> safeHeaders() {
        return headers == null ? Collections.emptyMap() : headers;
    }

    private static String baseName(String command) {
        String normalized = command.replace('\\', '/');
        int slash = normalized.lastIndexOf('/');
        return slash >= 0 ? normalized.substring(slash + 1) : normalized;
    }

}
