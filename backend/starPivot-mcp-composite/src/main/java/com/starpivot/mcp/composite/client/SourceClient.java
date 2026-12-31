package com.starpivot.mcp.composite.client;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.json.jackson.JacksonMcpJsonMapper;
import io.modelcontextprotocol.spec.McpSchema;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * 一个下游只读查询包的 MCP 客户端。
 *
 * <p>三类硬要求：
 * <ol>
 *   <li>连不上 / 调用失败必须把原因如实抛出去，由上层把「本字段无法判定」写进结果，绝不补默认值；</li>
 *   <li>每次调用都要记账（工具名 → 次数），否则没法回答「这次视图内部调了几次」；</li>
 *   <li>TCCL 必须显式换回应用类加载器 —— MCP SDK 在非主线程按 TCCL 找 JSON 实现，
 *       fat jar 下不换会报 "No default McpJsonMapper implementation found"（D7 踩坑）。</li>
 * </ol>
 */
public class SourceClient implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(SourceClient.class);

    private static final String CLIENT_VERSION = "1.0.0";

    /** 不能只按工具名建一次连接：McpSyncClient 建连有握手成本，按来源缓存。 */
    private static final McpJsonMapper JSON_MAPPER = resolveJsonMapper();

    private final String key;
    private final String displayName;
    private final String url;
    private final boolean enabled;
    private final boolean required;
    private final Duration requestTimeout;
    private final ObjectMapper objectMapper;

    private final Object lock = new Object();
    private final Map<String, AtomicLong> toolCounters = new ConcurrentHashMap<>();

    private volatile McpSyncClient client;
    private volatile String lastError;
    private volatile int toolCount = -1;

    public SourceClient(String key, String displayName, String url, boolean enabled, boolean required,
                        Duration requestTimeout, ObjectMapper objectMapper) {
        this.key = key;
        this.displayName = displayName;
        this.url = url;
        this.enabled = enabled;
        this.required = required;
        this.requestTimeout = requestTimeout;
        this.objectMapper = objectMapper;
    }

    public String key() {
        return key;
    }

    public String displayName() {
        return displayName;
    }

    public String url() {
        return url;
    }

    public boolean enabled() {
        return enabled;
    }

    public boolean required() {
        return required;
    }

    public String lastError() {
        return lastError;
    }

    public int lastToolCount() {
        return toolCount;
    }

    public Map<String, Long> counters() {
        Map<String, Long> snapshot = new LinkedHashMap<>();
        toolCounters.forEach((tool, count) -> snapshot.put(tool, count.get()));
        return snapshot;
    }

    public long totalCalls() {
        return toolCounters.values().stream().mapToLong(AtomicLong::get).sum();
    }

    /**
     * 调用下游工具并把返回体解析成 JSON。
     *
     * @throws SourceUnavailableException 依赖未启用 / 连不上 / 工具报错 / 返回体不是 JSON
     */
    public com.fasterxml.jackson.databind.JsonNode call(String tool, Map<String, Object> arguments) {
        if (!enabled) {
            throw new SourceUnavailableException(key, tool, "依赖已在配置中关闭（UNCONFIGURED）");
        }
        long start = System.currentTimeMillis();
        try {
            McpSyncClient current = ensureClient();
            toolCounters.computeIfAbsent(tool, k -> new AtomicLong()).incrementAndGet();
            McpSchema.CallToolResult result = withAppClassLoader(
                    () -> current.callTool(new McpSchema.CallToolRequest(tool, arguments)));
            if (result == null) {
                throw new IllegalStateException("下游返回空结果");
            }
            if (Boolean.TRUE.equals(result.isError())) {
                throw new IllegalStateException("下游工具报错：" + firstText(result.content()));
            }
            // 优先结构化结果；没有时退回文本内容里的 JSON（Spring AI 服务端两者都会给）
            Object structured = result.structuredContent();
            if (structured != null) {
                return objectMapper.valueToTree(structured);
            }
            String text = firstText(result.content());
            if (text == null || text.isBlank()) {
                throw new IllegalStateException("下游返回既无 structuredContent 也无文本内容");
            }
            return objectMapper.readTree(text);
        } catch (SourceUnavailableException e) {
            lastError = e.getMessage();
            throw e;
        } catch (Exception e) {
            lastError = e.getClass().getSimpleName() + ": " + e.getMessage();
            log.warn("[call][source={} tool={} 调用失败 elapsed={}ms error={}]",
                    key, tool, System.currentTimeMillis() - start, lastError);
            throw new SourceUnavailableException(key, tool, lastError);
        }
    }

    /** 建连 + 握手 + 列一次工具清单（工具数用于 /health 与上基座核对）。 */
    public int probe() {
        McpSyncClient current = ensureClient();
        List<McpSchema.Tool> tools = withAppClassLoader(current::listTools).tools();
        toolCount = tools == null ? 0 : tools.size();
        return toolCount;
    }

    /**
     * 健康探测：用短超时建一条临时连接，握手 + 列工具后立即断开。
     *
     * <p>不能用 {@link #ensureClient()}：某个包没起来时那会一直等到 requestTimeout（默认 30s），
     * 把 /health 拖成 30s×N。探测失败只记录 lastError，不改动常驻连接。
     *
     * @param timeout 单次探测的超时上限
     */
    public int probeQuick(Duration timeout) {
        if (!enabled) {
            lastError = "配置中已关闭";
            return -1;
        }
        long start = System.currentTimeMillis();
        try {
            McpSyncClient temporary = withAppClassLoader(() -> open(timeout));
            try {
                temporary.initialize();
                List<McpSchema.Tool> tools = withAppClassLoader(temporary::listTools).tools();
                toolCount = tools == null ? 0 : tools.size();
                lastError = null;
                return toolCount;
            } finally {
                try {
                    withAppClassLoader(() -> {
                        temporary.closeGracefully();
                        return null;
                    });
                } catch (Exception ignored) {
                    // 探测连接关闭失败不影响结论
                }
            }
        } catch (Exception e) {
            lastError = e.getClass().getSimpleName() + ": " + e.getMessage();
            log.warn("[probe][source={} 不可达 elapsed={}ms error={}]", key,
                    System.currentTimeMillis() - start, lastError);
            return -1;
        }
    }

    private McpSyncClient ensureClient() {
        McpSyncClient current = client;
        if (current != null) {
            return current;
        }
        synchronized (lock) {
            if (client != null) {
                return client;
            }
            try {
                McpSyncClient built = withAppClassLoader(this::open);
                built.initialize();
                client = built;
                lastError = null;
                log.info("[connect][source={} displayName={} url={} 成功]", key, displayName, url);
                return built;
            } catch (Exception e) {
                lastError = e.getClass().getSimpleName() + ": " + e.getMessage();
                throw new SourceUnavailableException(key, "initialize", lastError);
            }
        }
    }

    private McpSyncClient open() {
        return open(requestTimeout);
    }

    private McpSyncClient open(Duration timeout) {
        HttpClientStreamableHttpTransport transport = HttpClientStreamableHttpTransport.builder(url)
                .jsonMapper(JSON_MAPPER)
                .build();
        return McpClient.sync(transport)
                .clientInfo(new McpSchema.Implementation("starPivot-composite-mcp", CLIENT_VERSION))
                .requestTimeout(timeout)
                .initializationTimeout(timeout)
                .build();
    }

    private static String firstText(List<McpSchema.Content> content) {
        if (content == null) {
            return null;
        }
        for (McpSchema.Content item : content) {
            if (item instanceof McpSchema.TextContent text) {
                return text.text();
            }
        }
        return null;
    }

    /**
     * MCP 报文用的 JSON 映射器。
     *
     * <p>与基座 McpClientManager 同因同解：默认实现走 ServiceLoader + TCCL，fat jar 下会失败；
     * 另外 SDK 默认 ObjectMapper 没注册 java.time，工具上下文里有 LocalDateTime 时会序列化失败。
     */
    private static McpJsonMapper resolveJsonMapper() {
        ObjectMapper mapper = new ObjectMapper();
        mapper.registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule());
        mapper.disable(com.fasterxml.jackson.databind.SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        mapper.configure(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
        return new JacksonMcpJsonMapper(mapper);
    }

    static <T> T withAppClassLoader(Supplier<T> supplier) {
        Thread thread = Thread.currentThread();
        ClassLoader original = thread.getContextClassLoader();
        ClassLoader app = SourceClient.class.getClassLoader();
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

    @Override
    public void close() {
        McpSyncClient current = client;
        client = null;
        if (current != null) {
            try {
                withAppClassLoader(() -> {
                    current.closeGracefully();
                    return null;
                });
            } catch (Exception e) {
                log.warn("[close][source={} 关闭失败 {}]", key, e.toString());
            }
        }
    }
}
