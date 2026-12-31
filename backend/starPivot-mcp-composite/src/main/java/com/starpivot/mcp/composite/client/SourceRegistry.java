package com.starpivot.mcp.composite.client;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.starpivot.mcp.composite.config.CompositeProperties;
import com.starpivot.mcp.composite.dto.CompositeCommonView;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 下游查询包注册表：按配置建立 MCP 客户端，供复合视图取数。
 *
 * <p>刻意不做「启动即连四个包」：任何一包没起来都不能让本服务启动失败，
 * 依赖状态由 {@link #dependencies()} 实时探测，取数失败时由视图如实标注。
 */
@Component
public class SourceRegistry {

    private static final Logger log = LoggerFactory.getLogger(SourceRegistry.class);

    /** 探测超时：包没起来时不能把 /health 拖成分钟级。 */
    private static final java.time.Duration PROBE_TIMEOUT = java.time.Duration.ofSeconds(5);

    private final Map<String, SourceClient> clients = new LinkedHashMap<>();

    public SourceRegistry(CompositeProperties properties, ObjectMapper objectMapper) {
        properties.getSources().forEach((key, source) -> {
            String displayName = source.getDisplayName() == null ? key.toUpperCase() : source.getDisplayName();
            clients.put(key, new SourceClient(key, displayName, source.getUrl(), source.isEnabled(),
                    source.isRequired(), properties.getRequestTimeout(), objectMapper));
        });
        log.info("[init][composite 下游依赖 {} 个：{}]", clients.size(), clients.keySet());
    }

    /** 取一个依赖；不存在时抛异常（配置写错必须立刻暴露，不能静默当没有）。 */
    public SourceClient require(String key) {
        SourceClient client = clients.get(key);
        if (client == null) {
            throw new SourceUnavailableException(key, "-", "未配置该下游依赖");
        }
        return client;
    }

    public boolean has(String key) {
        SourceClient client = clients.get(key);
        return client != null && client.enabled();
    }

    /** 实时探测每个依赖：连得上、工具数、最近一次错误。 */
    public List<CompositeCommonView.Dependency> dependencies() {
        List<CompositeCommonView.Dependency> list = new ArrayList<>(clients.size());
        clients.forEach((key, client) -> {
            boolean reachable = false;
            String error = null;
            int tools = client.lastToolCount();
            if (client.enabled()) {
                int probed = client.probeQuick(PROBE_TIMEOUT);
                reachable = probed >= 0;
                if (reachable) {
                    tools = probed;
                } else {
                    error = client.lastError();
                }
            } else {
                error = "配置中已关闭";
            }
            list.add(new CompositeCommonView.Dependency(key, client.displayName(), client.url(),
                    client.enabled(), client.required(), reachable, tools, error));
        });
        return list;
    }

    /** 调用计数快照（用于算单次视图的内部调用预算）。 */
    public Map<String, Map<String, Long>> countersSnapshot() {
        Map<String, Map<String, Long>> snapshot = new LinkedHashMap<>();
        clients.forEach((key, client) -> snapshot.put(key, new LinkedHashMap<>(client.counters())));
        return snapshot;
    }

    /** 全局累计计数（/health 用）。 */
    public Map<String, Map<String, Long>> countersTotal() {
        return countersSnapshot();
    }

    public CompositeCommonView.CallBudget budgetBetween(Map<String, Map<String, Long>> before,
                                                       Map<String, Map<String, Long>> after) {
        Map<String, Integer> bySource = new LinkedHashMap<>();
        int total = 0;
        for (Map.Entry<String, Map<String, Long>> entry : after.entrySet()) {
            Map<String, Long> old = before.getOrDefault(entry.getKey(), Map.of());
            int sum = 0;
            for (Map.Entry<String, Long> tool : entry.getValue().entrySet()) {
                long delta = tool.getValue() - old.getOrDefault(tool.getKey(), 0L);
                sum += (int) Math.max(0, delta);
            }
            if (sum > 0) {
                bySource.put(entry.getKey(), sum);
            }
            total += sum;
        }
        return new CompositeCommonView.CallBudget(total, bySource);
    }

    @PreDestroy
    public void shutdown() {
        clients.values().forEach(SourceClient::close);
    }
}
