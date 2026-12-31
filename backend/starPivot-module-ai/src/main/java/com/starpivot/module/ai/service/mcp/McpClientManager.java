package com.starpivot.module.ai.service.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.starpivot.module.ai.enums.McpTransportEnum;
import com.starpivot.module.ai.service.audit.AiChatAuditContext;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientSseClientTransport;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.client.transport.ServerParameters;
import io.modelcontextprotocol.client.transport.StdioClientTransport;
import io.modelcontextprotocol.client.transport.customizer.McpSyncHttpClientRequestCustomizer;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.json.jackson.JacksonMcpJsonMapper;
import io.modelcontextprotocol.spec.McpSchema;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.mcp.SyncMcpToolCallbackProvider;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.net.URLEncoder;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

/**
 * MCP 客户端运行期管理器
 *
 * 职责（需求书 V1.6 表 27 / FR-32、FR-35、FR-36）：
 * 1. 按配置建连与握手，工具清单只读一次并快照给前端；
 * 2. 连接按 ai_mcp_client.id 持有，启用即连接、停用即排空断开；
 * 3. 所有工具调用都要经过 {@link #call}，以便停用时知道"还有多少在途"，做到不打断回答。
 *
 * 这里刻意不复用 spring-ai-starter-mcp-client 的自动装配：那套只在启动时按 yaml 建连，
 * 改动一行配置就要重启，正是 V1.6 要消灭的动作。
 */
@Slf4j
@Component
public class McpClientManager {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static final String CLIENT_VERSION = "1.0.0";

    /**
     * T26 / FR-27：每次 MCP HTTP 请求上附加当前对话请求的身份头（提问者、AI 角色、字段权限范围）。
     * <p>只在对话请求线程（AiChatAuditContext 已打开）内调用时有值；初始化握手、连接测试、
     * 角色绑定的工具列表等没有身份上下文，不加头——工具包对它默认拒绝敏感字段。
     */
    private static final McpSyncHttpClientRequestCustomizer IDENTITY_HEADERS =
            (builder, method, uri, body, context) -> applyIdentityHeaders(builder);

    /**
     * MCP JSON 实现：必须在应用主线程解析一次并缓存。
     *
     * 坑：{@code McpJsonMapper.getDefault()} 走 ServiceLoader + 调用线程的上下文类加载器，
     * 在 ForkJoinPool 等非应用线程上 TCCL 不是 Spring Boot 的 LaunchedURLClassLoader，
     * 会报 "No default McpJsonMapper implementation found"。这里固定用本类的类加载器解析，
     * 后续所有 transport 都显式注入同一个实例，不再依赖调用线程。
     */
    private static final McpJsonMapper JSON_MAPPER = resolveJsonMapper();

    /**
     * 构造 MCP 报文用的 JSON 映射器。
     *
     * <p>不能直接用 {@link McpJsonMapper#getDefault()}：SDK 内部在非主线程按 TCCL 找实现，
     * 在打包为 fat jar 后会抛 "No default McpJsonMapper implementation found"。
     *
     * <p>另外 SDK 默认的 ObjectMapper 没有注册 java.time 模块 —— Spring AI 会把工具上下文
     * 放进请求的 _meta 里，其中含 LocalDateTime，序列化工具入参时会抛
     * "Java 8 date/time type java.time.LocalDateTime not supported by default"，
     * 表现为调用工具报 "Failed to serialize message"。
     */
    private static McpJsonMapper resolveJsonMapper() {
        ObjectMapper objectMapper = new ObjectMapper();
        objectMapper.registerModule(new JavaTimeModule());
        objectMapper.disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        objectMapper.configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
        return new JacksonMcpJsonMapper(objectMapper);
    }

    /**
     * 以应用类加载器为上下文执行，避免异步线程 / 容器线程上再次触发 ServiceLoader 失败
     */
    private static <T> T withAppClassLoader(java.util.function.Supplier<T> supplier) {
        Thread thread = Thread.currentThread();
        ClassLoader original = thread.getContextClassLoader();
        ClassLoader app = McpClientManager.class.getClassLoader();
        if (original == app) {
            return supplier.get();
        }
        try {
            thread.setContextClassLoader(app);
            return supplier.get();
        } finally {
            thread.setContextClassLoader(original);
        }
    }

    /**
     * ai_mcp_client.id → 已初始化的连接
     */
    private final Map<Long, McpSyncClient> clients = new ConcurrentHashMap<>();

    /**
     * ai_mcp_client.id → 在途调用数（停用排空用）
     */
    private final Map<Long, AtomicInteger> inFlight = new ConcurrentHashMap<>();

    // ==================== 测试 ====================

    /**
     * 测一次连通性：建连 → 握手 → 列工具 → 断开
     *
     * 测试永远是临时连接，不写入 {@link #clients}，所以"测试通过"不会改变任何角色可用性。
     */
    public ConnectionResult test(McpServerConfig config) {
        long start = System.currentTimeMillis();
        McpSyncClient client = null;
        try {
            client = open(config);
            client.initialize();
            List<ToolItem> tools = listTools(client);
            return new ConnectionResult(true, System.currentTimeMillis() - start, tools.size(), null, null, tools);
        } catch (Throwable e) {
            log.warn("[test][server({}) 测试失败]", config.getName(), e);
            return new ConnectionResult(false, System.currentTimeMillis() - start, 0,
                    classify(e), describe(e), Collections.emptyList());
        } finally {
            closeQuietly(client);
        }
    }

    // ==================== 连接生命周期 ====================

    /**
     * 建连并初始化，成功后登记
     *
     * @param id     客户端编号
     * @param config 配置
     * @throws Exception 建连或握手失败
     */
    public synchronized ConnectionResult connect(Long id, McpServerConfig config) throws Exception {
        // 1. 旧连接先排空再关，避免端口/子进程泄漏
        disconnect(id, 0);
        // 2. 建新连接
        long start = System.currentTimeMillis();
        McpSyncClient client = open(config);
        try {
            client.initialize();
            List<ToolItem> tools = listTools(client);
            clients.put(id, client);
            inFlight.putIfAbsent(id, new AtomicInteger());
            log.info("[connect][id({}) server({}) transport({}) 工具({}) 成功]", id, config.getName(),
                    config.deriveTransport(), tools.size());
            return new ConnectionResult(true, System.currentTimeMillis() - start, tools.size(), null, null, tools);
        } catch (Throwable e) {
            closeQuietly(client);
            throw e instanceof Exception ? (Exception) e : new IllegalStateException(e);
        }
    }

    /**
     * 排空并断开
     *
     * @param id            客户端编号
     * @param drainTimeoutMs 等在途调用结束的最长时间；0 表示立即断开
     * @return 是否在超时前排空
     */
    public boolean disconnect(Long id, long drainTimeoutMs) {
        McpSyncClient client = clients.remove(id);
        AtomicInteger counter = inFlight.get(id);
        boolean drained = true;
        if (counter != null && drainTimeoutMs > 0) {
            long deadline = System.currentTimeMillis() + drainTimeoutMs;
            while (counter.get() > 0 && System.currentTimeMillis() < deadline) {
                try {
                    TimeUnit.MILLISECONDS.sleep(100);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            drained = counter.get() == 0;
            if (!drained) {
                log.warn("[disconnect][id({}) 排空超时，仍有 {} 个在途调用，强制断开]", id, counter.get());
            }
        }
        closeQuietly(client);
        inFlight.remove(id);
        return drained;
    }

    /**
     * 在连接上执行一次调用，并记在途数
     */
    public <T> T call(Long id, Function<McpSyncClient, T> action) {
        McpSyncClient client = clients.get(id);
        if (client == null) {
            throw new IllegalStateException("MCP 客户端未连接或已停用");
        }
        AtomicInteger counter = inFlight.computeIfAbsent(id, key -> new AtomicInteger());
        counter.incrementAndGet();
        try {
            return action.apply(client);
        } finally {
            counter.decrementAndGet();
        }
    }

    public boolean isConnected(Long id) {
        return clients.containsKey(id);
    }

    public int toolCallbacksSize(Long id) {
        return clients.containsKey(id) ? 1 : 0;
    }

    /**
     * 取某个连接上的工具回调，供角色装配使用
     */
    public List<ToolCallback> toolCallbacks(Long id) {
        return withAppClassLoader(() -> doToolCallbacks(id));
    }

    private List<ToolCallback> doToolCallbacks(Long id) {
        McpSyncClient client = clients.get(id);
        if (client == null) {
            return Collections.emptyList();
        }
        try {
            ToolCallback[] callbacks = new SyncMcpToolCallbackProvider(client).getToolCallbacks();
            AtomicInteger counter = inFlight.computeIfAbsent(id, key -> new AtomicInteger());
            List<ToolCallback> result = new ArrayList<>(callbacks.length);
            for (ToolCallback callback : callbacks) {
                result.add(new TrackedToolCallback(callback, counter));
            }
            return result;
        } catch (Throwable e) {
            log.warn("[toolCallbacks][id({}) 读取工具失败]", id, e);
            return Collections.emptyList();
        }
    }

    /**
     * 应用关闭时统一释放，避免子进程残留
     */
    public void closeAll() {
        clients.keySet().forEach(id -> disconnect(id, 0));
    }

    // ==================== 内部 ====================

    private McpSyncClient open(McpServerConfig config) {
        return withAppClassLoader(() -> doOpen(config));
    }

    private McpSyncClient doOpen(McpServerConfig config) {
        McpTransportEnum transport = config.resolveTransport();
        if (transport == null) {
            throw new IllegalArgumentException("传输方式无法识别");
        }
        Duration requestTimeout = Duration.ofSeconds(config.getTimeoutSeconds() == null ? 20 : config.getTimeoutSeconds());
        McpClient.SyncSpec spec;
        switch (transport) {
            case STDIO:
                ServerParameters parameters = ServerParameters.builder(config.getCommand())
                        .args(config.safeArgs())
                        .env(config.safeEnv())
                        .build();
                spec = McpClient.sync(new StdioClientTransport(parameters, JSON_MAPPER));
                break;
            case SSE:
                spec = McpClient.sync(HttpClientSseClientTransport.builder(config.getUrl())
                        .sseEndpoint(config.getSseEndpoint() == null ? "/sse" : config.getSseEndpoint())
                        .jsonMapper(JSON_MAPPER)
                        .httpRequestCustomizer(IDENTITY_HEADERS)
                        .build());
                break;
            case STREAMABLE_HTTP:
                HttpClientStreamableHttpTransport.Builder httpBuilder =
                        HttpClientStreamableHttpTransport.builder(config.getUrl());
                if (config.getSseEndpoint() != null && !config.getSseEndpoint().isEmpty()) {
                    httpBuilder.endpoint(config.getSseEndpoint());
                }
                spec = McpClient.sync(httpBuilder.jsonMapper(JSON_MAPPER)
                        .httpRequestCustomizer(IDENTITY_HEADERS).build());
                break;
            default:
                throw new IllegalArgumentException("传输方式无法识别");
        }
        return spec.clientInfo(new McpSchema.Implementation(config.getName(), CLIENT_VERSION))
                .requestTimeout(requestTimeout)
                .initializationTimeout(requestTimeout)
                .build();
    }

    /**
     * 列工具，并把 inputSchema 序列化成字符串留给前端与审计
     */
    public List<ToolItem> listTools(McpSyncClient client) {
        McpSchema.ListToolsResult result = client.listTools();
        if (result == null || result.tools() == null) {
            return Collections.emptyList();
        }
        List<ToolItem> items = new ArrayList<>(result.tools().size());
        for (McpSchema.Tool tool : result.tools()) {
            String schema = null;
            try {
                schema = tool.inputSchema() == null ? null : JSON.writeValueAsString(tool.inputSchema());
            } catch (Exception ignored) {
                // schema 只用于展示，序列化失败不影响工具本身
            }
            items.add(new ToolItem(tool.name(), tool.title(), tool.description(), schema));
        }
        return items;
    }

    /** T26 / FR-27：把请求线程上的身份写入 MCP HTTP 请求头（角色名 URL 编码，头值只允许 ASCII）。 */
    private static void applyIdentityHeaders(HttpRequest.Builder builder) {
        AiChatAuditContext ctx = AiChatAuditContext.current();
        if (ctx == null) {
            return;
        }
        if (ctx.getUserId() != null) {
            builder.header(AiChatAuditContext.HEADER_USER_ID, String.valueOf(ctx.getUserId()));
        }
        if (ctx.getRoleId() != null) {
            builder.header(AiChatAuditContext.HEADER_ROLE_ID, String.valueOf(ctx.getRoleId()));
        }
        if (ctx.getRoleName() != null && !ctx.getRoleName().isEmpty()) {
            builder.header(AiChatAuditContext.HEADER_ROLE_NAME,
                    URLEncoder.encode(ctx.getRoleName(), StandardCharsets.UTF_8));
        }
        if (ctx.getConversationId() != null) {
            builder.header(AiChatAuditContext.HEADER_CONVERSATION_ID, String.valueOf(ctx.getConversationId()));
        }
        if (ctx.getFieldScopes() != null && !ctx.getFieldScopes().isEmpty()) {
            builder.header(AiChatAuditContext.HEADER_FIELD_SCOPES, String.join(",", ctx.getFieldScopes()));
        }
    }

    private void closeQuietly(McpSyncClient client) {
        if (client == null) {
            return;
        }
        try {
            client.closeGracefully();
        } catch (Throwable ignored) {
            try {
                client.close();
            } catch (Throwable ignoredAgain) {
                // 关不掉也不该影响业务流程
            }
        }
    }

    /**
     * 把异常归成几类，前端提示与 last_error 用
     */
    public static String classify(Throwable e) {
        Throwable cause = e;
        while (cause.getCause() != null && cause.getCause() != cause) {
            cause = cause.getCause();
        }
        String message = cause.getMessage() == null ? "" : cause.getMessage();
        String lower = message.toLowerCase();
        if (cause instanceof java.net.ConnectException || lower.contains("connection refused")) {
            return "连接被拒绝";
        }
        // reactor 的超时是 java.util.concurrent.TimeoutException，消息形如
        // "Did not observe any item or terminal signal within 20000ms in 'map'"，没有 "timeout" 字样
        if (cause instanceof java.net.http.HttpTimeoutException
                || cause instanceof java.util.concurrent.TimeoutException
                || lower.contains("timeout")
                || lower.contains("timed out")
                || (lower.contains("within") && lower.contains("ms"))) {
            return "连接超时";
        }
        if (cause instanceof java.net.UnknownHostException) {
            return "域名无法解析";
        }
        if (cause instanceof java.io.IOException && lower.contains("401")) {
            return "认证失败";
        }
        if (lower.contains("protocol") || lower.contains("unexpected")) {
            return "协议不兼容";
        }
        return "建连失败";
    }

    /**
     * 把异常展开成「分类 + 根因 + 异常链 + 抛出位置」的可读文本。
     * <p>只给 {@code getMessage()} 往往只有一句「Client failed to initialize」，真正的原因
     * （超时、连接被拒、证书、协议版本）在 cause 链和堆栈里，页面上必须能看到。
     */
    public static String describe(Throwable e) {
        if (e == null) {
            return null;
        }
        List<Throwable> chain = new ArrayList<>();
        for (Throwable t = e; t != null && chain.size() < 6; t = t.getCause() == t ? null : t.getCause()) {
            chain.add(t);
        }
        Throwable root = chain.get(chain.size() - 1);
        String rootMessage = root.getMessage();
        StringBuilder sb = new StringBuilder();
        sb.append(classify(e)).append("：")
                .append(oneLine(rootMessage == null || rootMessage.isEmpty() ? root.getClass().getName() : rootMessage));
        if (chain.size() > 1) {
            sb.append("\n\n异常链（由外到内）：");
            for (Throwable t : chain) {
                sb.append("\n  ").append(t.getClass().getSimpleName()).append(": ").append(oneLine(t.getMessage()));
            }
        }
        StackTraceElement[] frames = root.getStackTrace();
        if (frames.length > 0) {
            sb.append("\n\n抛出位置（根因前 3 帧）：");
            for (int i = 0; i < Math.min(3, frames.length); i++) {
                sb.append("\n  at ").append(frames[i]);
            }
        }
        return truncate(sb.toString(), 2000);
    }

    private static String oneLine(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("\r", " ").replace("\n", " ").trim();
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }

    // ==================== 数据结构 ====================

    /**
     * 一次测试/建连的结果
     */
    public record ConnectionResult(boolean ok, long costMs, int toolCount, String errorType, String error,
                                   List<ToolItem> tools) {
    }

    /**
     * 工具条目（快照与前端展示共用）
     */
    public record ToolItem(String name, String title, String description, String inputSchema) {
    }

}
