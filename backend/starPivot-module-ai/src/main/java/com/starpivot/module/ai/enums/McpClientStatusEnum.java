package com.starpivot.module.ai.enums;

import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * MCP 客户端状态
 *
 * UNTESTED：新建或改过配置，从未测通
 * OK：最近一次测试连通，且运行时持有连接
 * FAILED：最近一次测试失败
 * DEGRADED：启用后连接异常退出（仍标记为启用，但不再提供工具）
 * DRAINING：停用排空中，在途调用结束后断开
 */
@Getter
@AllArgsConstructor
public enum McpClientStatusEnum {

    UNTESTED("UNTESTED", "未测试"),
    OK("OK", "已连通"),
    FAILED("FAILED", "测试失败"),
    DEGRADED("DEGRADED", "连接异常"),
    DRAINING("DRAINING", "停用中");

    private final String status;
    private final String label;

    public static String labelOf(String status) {
        for (McpClientStatusEnum value : values()) {
            if (value.status.equals(status)) {
                return value.label;
            }
        }
        return status;
    }

}
