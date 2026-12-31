package com.starpivot.mcp.composite.web;

import com.starpivot.mcp.composite.client.SourceRegistry;
import com.starpivot.mcp.composite.tool.InboundCallCounter;
import com.starpivot.mcp.composite.dto.CompositeCommonView.Dependency;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 健康检查：本服务身份 + 工具清单 + 下游依赖可达性 + 工具调用计数。
 *
 * <p>调用计数是「模型侧工具调用次数」的客观凭据：验收「齐套单次提问 ≤ 2 次」时，
 * 问答前后各取一次即可算出差值（同时对照各下游包日志里的 {@code tool=} 行）。
 */
@RestController
@RequestMapping("/health")
public class CompositeHealthController {

    private static final List<String> TOOLS = List.of(
            "composite_get_sources",
            "composite_get_wo_kitting",
            "composite_get_batch_trace",
            "composite_get_wo_quality");

    private final SourceRegistry sourceRegistry;

    private final InboundCallCounter inboundCallCounter;

    public CompositeHealthController(SourceRegistry sourceRegistry, InboundCallCounter inboundCallCounter) {
        this.sourceRegistry = sourceRegistry;
        this.inboundCallCounter = inboundCallCounter;
    }

    @GetMapping
    public Map<String, Object> health() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", "UP");
        body.put("server", "starPivot-mcp-composite");
        body.put("version", "1.0.0");
        body.put("role", "领域服务层复合视图（FR-23），不直连数据源");
        body.put("toolCount", TOOLS.size());
        body.put("tools", TOOLS);

        List<Map<String, Object>> dependencies = new ArrayList<>();
        for (Dependency dependency : sourceRegistry.dependencies()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("source", dependency.source());
            item.put("displayName", dependency.displayName());
            item.put("url", dependency.url());
            item.put("enabled", dependency.enabled());
            item.put("required", dependency.required());
            item.put("reachable", dependency.reachable());
            item.put("toolCount", dependency.toolCount());
            item.put("error", dependency.error());
            dependencies.add(item);
        }
        body.put("dependencies", dependencies);
        body.put("allRequiredReachable", dependencies.stream()
                .filter(item -> Boolean.TRUE.equals(item.get("required")))
                .allMatch(item -> Boolean.TRUE.equals(item.get("reachable"))));

        Map<String, Object> calls = new LinkedHashMap<>();
        sourceRegistry.countersTotal().forEach((source, counters) ->
                calls.put(source, new LinkedHashMap<String, Object>(counters)));
        body.put("toolCallCounters", calls);
        body.put("checkedAt", OffsetDateTime.now(ZoneId.of("Asia/Shanghai"))
                .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME));
        return body;
    }

    /**
     * 只读计数快照，便于验收脚本直接取差值（不探测依赖，避免影响计数）。
     *
     * <p>两组计数含义不同，不能混用：
     * <ul>
     *   <li>{@code inbound}：本服务被调用了几次（模型侧工具调用次数，FR-23 判据）；</li>
     *   <li>{@code downstream}：本服务内部调了下游包几次（审计用，不体现模型行为）。</li>
     * </ul>
     */
    @GetMapping("/counters")
    public Map<String, Object> counters() {
        Map<String, Object> body = new LinkedHashMap<>();
        Map<String, Long> inbound = inboundCallCounter.snapshot();
        body.put("inbound", inbound);
        body.put("inboundTotal", inboundCallCounter.total());
        Map<String, Map<String, Long>> snapshot = sourceRegistry.countersTotal();
        body.put("downstream", snapshot);
        long total = snapshot.values().stream()
                .flatMap(map -> map.values().stream())
                .mapToLong(Long::longValue)
                .sum();
        body.put("downstreamTotal", total);
        return body;
    }
}
