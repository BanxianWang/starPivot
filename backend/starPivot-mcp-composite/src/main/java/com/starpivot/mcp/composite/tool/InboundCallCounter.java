package com.starpivot.mcp.composite.tool;

import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 本服务被调用次数的计数器（模型侧工具调用次数）。
 *
 * <p>与下游调用计数分开记：下游计数回答「这张视图内部调了几次下游包」，
 * 本计数回答「模型一共问了几次复合视图」——后者才是 FR-23「齐套核查单次提问工具调用不超过两次」的判据。
 */
@Component
public class InboundCallCounter {

    private final Map<String, AtomicLong> counters = new ConcurrentHashMap<>();

    public void increment(String tool) {
        counters.computeIfAbsent(tool, key -> new AtomicLong()).incrementAndGet();
    }

    public Map<String, Long> snapshot() {
        Map<String, Long> snapshot = new LinkedHashMap<>();
        counters.forEach((tool, count) -> snapshot.put(tool, count.get()));
        return snapshot;
    }

    public long total() {
        return counters.values().stream().mapToLong(AtomicLong::get).sum();
    }
}
