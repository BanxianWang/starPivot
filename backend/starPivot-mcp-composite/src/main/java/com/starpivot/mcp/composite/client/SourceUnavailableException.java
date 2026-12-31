package com.starpivot.mcp.composite.client;

/**
 * 下游查询包不可用（未启用 / 连不上 / 工具报错 / 返回体不可解析）。
 *
 * <p>上层必须把它翻译成「本字段无法判定 + 明确原因」，不能吞掉、也不能用默认值顶替。
 */
public class SourceUnavailableException extends RuntimeException {

    private final String source;
    private final String tool;

    public SourceUnavailableException(String source, String tool, String message) {
        super("[" + source + "/" + tool + "] " + message);
        this.source = source;
        this.tool = tool;
    }

    public String source() {
        return source;
    }

    public String tool() {
        return tool;
    }
}
