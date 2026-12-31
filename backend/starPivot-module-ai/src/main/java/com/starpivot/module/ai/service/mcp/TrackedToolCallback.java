package com.starpivot.module.ai.service.mcp;

import com.starpivot.module.ai.service.verifier.ToolCallCollector;
import com.starpivot.module.ai.service.audit.AiChatAuditContext;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.metadata.ToolMetadata;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * 带在途计数的工具回调包装
 *
 * 目的是让"停用排空"（FR-36）真的能等到在途调用结束：
 * Spring AI 直接调用 {@link ToolCallback#call(String)}，不经过 {@link McpClientManager#call}，
 * 所以这里把计数挂在回调上。
 */
public class TrackedToolCallback implements ToolCallback {

    private static final Logger LOG = LoggerFactory.getLogger(TrackedToolCallback.class);
    private final ToolCallback delegate;

    private final AtomicInteger inFlight;

    public TrackedToolCallback(ToolCallback delegate, AtomicInteger inFlight) {
        this.delegate = delegate;
        this.inFlight = inFlight;
    }

    @Override
    public ToolDefinition getToolDefinition() {
        return delegate.getToolDefinition();
    }

    @Override
    public ToolMetadata getToolMetadata() {
        return delegate.getToolMetadata();
    }

    @Override
    public String call(String toolInput) {
        return call(toolInput, null);
    }

    @Override
    public String call(String toolInput, ToolContext toolContext) {
        inFlight.incrementAndGet();
        ToolCallCollector collector = ToolCallCollector.current();
        String toolName = delegate.getToolDefinition().name();
        long startedNanos = System.nanoTime();
        // Tomcat 线程的上下文类加载器是 TomcatEmbeddedWebappClassLoader，MCP SDK 内部
        // 有不少"按 TCCL 解析实现"的地方（Jackson 序列化即其一），在这里统一换回应用类加载器，
        // 否则会在调用工具时报 "Failed to serialize message"。
        Thread thread = Thread.currentThread();
        ClassLoader original = thread.getContextClassLoader();
        ClassLoader app = TrackedToolCallback.class.getClassLoader();
        try {
            if (original != app) {
                thread.setContextClassLoader(app);
            }
            String output = delegate.call(toolInput, toolContext);
            long elapsedMs = (System.nanoTime() - startedNanos) / 1_000_000L;
            if (collector != null) {
                collector.recordSuccess(toolName, toolInput, output, elapsedMs);
            }
            // T26 / FR-19：同一次工具调用也写入本次请求的审计（只记参数与返回摘要）
            AiChatAuditContext auditContext = AiChatAuditContext.current();
            if (auditContext != null) {
                auditContext.recordToolSuccess(toolName, toolInput, output, elapsedMs);
            }
            return output;
        } catch (RuntimeException e) {
            long elapsedMs = (System.nanoTime() - startedNanos) / 1_000_000L;
            if (collector != null) {
                collector.recordFailure(toolName, toolInput, e.toString(), elapsedMs);
            }
            AiChatAuditContext auditContext = AiChatAuditContext.current();
            if (auditContext != null) {
                auditContext.recordToolFailure(toolName, toolInput, e.toString(), elapsedMs);
            }
            LOG.warn("[call][工具 {} 调用失败] input={} exception={}",
                    delegate.getToolDefinition().name(), toolInput, e.toString());
            throw e;
        } finally {
            if (original != app) {
                thread.setContextClassLoader(original);
            }
            inFlight.decrementAndGet();
        }
    }
}
