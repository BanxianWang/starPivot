package com.starpivot.module.ai.enums;

import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * MCP 传输方式
 */
@Getter
@AllArgsConstructor
public enum McpTransportEnum {

    STDIO("stdio", "本地子进程"),
    SSE("sse", "SSE（HTTP 长连接）"),
    STREAMABLE_HTTP("streamable-http", "Streamable HTTP");

    private final String type;
    private final String label;

    public static McpTransportEnum of(String type) {
        for (McpTransportEnum value : values()) {
            if (value.type.equalsIgnoreCase(type)) {
                return value;
            }
        }
        return null;
    }

}
