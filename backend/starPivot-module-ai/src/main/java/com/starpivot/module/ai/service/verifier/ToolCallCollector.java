package com.starpivot.module.ai.service.verifier;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 单次模型调用的工具返回采集器（T24 / FR-24）。
 *
 * <p>同步模型调用（含内部 MCP 工具执行）在调用线程内完成，因此用 {@link ThreadLocal} 绑定：
 * 调用方在 {@code chatModel.call(prompt)} 前置 {@link #open()}，调用结束（finally）置 {@link #close()}；
 * {@code TrackedToolCallback} 在工具执行时通过 {@link #current()} 记录每一次调用的 tool / input / 输出 / 失败。
 * 这样不往 Spring AI ToolContext 里塞自定义对象（MCP 会把 ToolContext 序列化成 _meta 发给服务端）。
 */
public class ToolCallCollector {

    private static final ThreadLocal<ToolCallCollector> CURRENT = new ThreadLocal<>();

    private final List<Map<String, Object>> calls = Collections.synchronizedList(new ArrayList<>());

    private ToolCallCollector() {
    }

    public static ToolCallCollector open() {
        ToolCallCollector collector = new ToolCallCollector();
        CURRENT.set(collector);
        return collector;
    }

    public static ToolCallCollector current() {
        return CURRENT.get();
    }

    public void close() {
        if (CURRENT.get() == this) {
            CURRENT.remove();
        }
    }

    public void recordSuccess(String tool, String input, String output, long elapsedMs) {
        Map<String, Object> rec = new LinkedHashMap<>();
        rec.put("tool", tool);
        rec.put("input", input);
        rec.put("result", output);
        rec.put("elapsedMs", elapsedMs);
        calls.add(rec);
    }

    public void recordFailure(String tool, String input, String error, long elapsedMs) {
        Map<String, Object> rec = new LinkedHashMap<>();
        rec.put("tool", tool);
        rec.put("input", input);
        rec.put("error", error == null ? "tool call failed" : error);
        rec.put("elapsedMs", elapsedMs);
        calls.add(rec);
    }

    public List<Map<String, Object>> snapshot() {
        synchronized (calls) {
            List<Map<String, Object>> copy = new ArrayList<>(calls.size());
            for (Map<String, Object> c : calls) {
                copy.add(new LinkedHashMap<>(c));
            }
            return copy;
        }
    }

    /** 转成 Verifier CLI 的 tools 数组形状（去掉 elapsedMs 等无关字段）。 */
    public List<Map<String, Object>> toVerifierTools() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> c : snapshot()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("tool", c.get("tool"));
            m.put("input", c.get("input"));
            if (c.containsKey("result")) {
                m.put("result", c.get("result"));
            }
            if (c.get("error") != null) {
                m.put("error", c.get("error"));
            }
            out.add(m);
        }
        return out;
    }

    public boolean hasResult() {
        synchronized (calls) {
            for (Map<String, Object> c : calls) {
                if (c.get("result") != null) {
                    return true;
                }
            }
        }
        return false;
    }

    public int size() {
        return calls.size();
    }

}
