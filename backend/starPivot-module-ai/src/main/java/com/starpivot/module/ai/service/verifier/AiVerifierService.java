package com.starpivot.module.ai.service.verifier;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * starPivot 输出校验器（Verifier）的 Java 侧适配（T24 / FR-24）。
 *
 * <p>确定性比对、判定规则与降级表格渲染都在纯标准库 Python 包 demo/starPivot-verifier 中；
 * 本服务只负责以子进程 + stdin/stdout JSON 调用 {@code python -m verifier judge|degrade}，
 * 并把结果交回对话编排层。校验器不可用时按“未通过”处理（fail-closed），由编排层走重生成/降级，
 * 绝不把未经校验的内容当作通过。
 */
@Slf4j
@Service
public class AiVerifierService {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String FALLBACK_NOTICE =
            "> ⚠️ 模型输出未通过来源校验，且校验/降级服务不可用，本次不输出未经校验的结论。";

    @Value("${starpivot.verifier.enable:false}")
    private boolean enable;

    @Value("${starpivot.verifier.python:python}")
    private String python;

    @Value("${starpivot.verifier.home:../verifier}")
    private String home;

    @Value("${starpivot.verifier.timeout-ms:30000}")
    private long timeoutMs;

    /**
     * 仅供 T24 验收的测试故障注入开关，默认空（关闭）。取值：
     * first / fabricate-first：只给首次模型输出追加编造数值；always / fabricate-always：首次与重生成都追加。
     * 生产配置不得设置该值。
     */
    @Value("${starpivot.verifier.fault-inject:}")
    private String faultInject;

    public boolean isEnabled() {
        return enable;
    }

    public String maybeInjectFault(String content, String stage) {
        if (content == null || faultInject == null || faultInject.trim().isEmpty()) {
            return content;
        }
        String mode = faultInject.trim().toLowerCase(Locale.ROOT);
        boolean inject = "always".equals(mode) || "fabricate-always".equals(mode)
                || (("first".equals(mode) || "fabricate-first".equals(mode)) && "initial".equals(stage));
        if (!inject) {
            return content;
        }
        log.warn("[Verifier][fault-inject] 测试故障注入 stage={} mode={}：在答案末尾追加编造数值 99999 SET", stage, mode);
        return content + "\n\n（测试故障注入）补充：该工单还缺料 99999 SET。";
    }

    /** 调用 verifier judge；任何异常都按 blocked 返回（fail-closed）。 */
    public Map<String, Object> judge(String answer, List<Map<String, Object>> tools,
                                     List<Map<String, Object>> references) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("answer", answer == null ? "" : answer);
        payload.put("tools", tools == null ? Collections.emptyList() : tools);
        payload.put("references", references == null ? Collections.emptyList() : references);
        try {
            return invoke("judge", payload);
        } catch (Exception e) {
            log.error("[Verifier] judge 调用失败，按未通过处理", e);
            Map<String, Object> verdict = new LinkedHashMap<>();
            verdict.put("passed", false);
            verdict.put("status", "blocked");
            verdict.put("reasons", Collections.singletonList("verifier_error"));
            verdict.put("failures", Collections.emptyList());
            verdict.put("citations", Collections.emptyList());
            Map<String, Object> summary = new LinkedHashMap<>();
            summary.put("matched", 0);
            summary.put("failed", 0);
            summary.put("citations", 0);
            verdict.put("summary", summary);
            Map<String, Object> feedback = new LinkedHashMap<>();
            feedback.put("text", "来源校验服务暂时不可用，无法核验上一版回答。请仅依据本次已获得的工具返回与 <Reference> 原文重新生成一份完整回答："
                    + "只能使用工具返回或检索原文中确实出现过的数值、单据号、日期与编码，不得编造或猜测；"
                    + "工具返回中没有的字段明确写“该字段未返回”；保持结论、明细、来源三段结构。");
            verdict.put("feedback", feedback);
            verdict.put("error", e.toString());
            return verdict;
        }
    }

    /** 调用 verifier degrade 把工具返回渲染为结构化表格；失败时返回不含任何业务数据的保守提示。 */
    public String renderDegraded(List<Map<String, Object>> tools, List<Map<String, Object>> references,
                                 String notice) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("tools", tools == null ? Collections.emptyList() : tools);
        payload.put("references", references == null ? Collections.emptyList() : references);
        if (notice != null && !notice.isEmpty()) {
            payload.put("notice", notice);
        }
        try {
            Map<String, Object> result = invoke("degrade", payload);
            Object content = result.get("content");
            if (content instanceof String && !((String) content).isEmpty()) {
                return (String) content;
            }
            log.error("[Verifier] degrade 返回缺少 content：{}", result);
        } catch (Exception e) {
            log.error("[Verifier] degrade 调用失败，输出保守提示", e);
        }
        return FALLBACK_NOTICE;
    }

    public static boolean isPassed(Map<String, Object> verdict) {
        return verdict != null && Boolean.TRUE.equals(verdict.get("passed"));
    }

    /**
     * T53 / FR-51：把本轮最终答案所依据的工具返回交给 verifier 的 dataset 子命令，
     * 生成 ValidatedDataset v1.0（含 dataRef.datasetFingerprint 与逐格来源指针）。
     * 失败返回 null，仅记日志，不影响对话本身；由调用方决定是否跳过快照。
     */
    public Map<String, Object> buildDataset(String turnId, String validatedAt, String validationMode,
                                            List<Map<String, Object>> tools) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("turnId", turnId);
        payload.put("validatedAt", validatedAt);
        payload.put("validationMode", validationMode);
        payload.put("tools", tools == null ? Collections.emptyList() : tools);
        try {
            return invoke("dataset", payload);
        } catch (Exception e) {
            log.error("[T53][dataset] 构建 ValidatedDataset 失败 turnId={} mode={}", turnId, validationMode, e);
            return null;
        }
    }

    /**
     * T54：确定性数据形态画像（DataShapeProfile v1.0），只读 ValidatedDataset。
     * 失败返回 null（由规划器记日志并显式失败，不编造画像）。
     */
    public Map<String, Object> buildProfile(Map<String, Object> dataset) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("dataset", dataset);
        try {
            return invoke("profile", payload);
        } catch (Exception e) {
            log.error("[T54][profile] 构建 DataShapeProfile 失败", e);
            return null;
        }
    }

    /**
     * T54：确定性校验 AI 输出的 ReportPresentation v1.1（schemaVersion/纯引用/dataRef/形态/布局）。
     * 返回 {valid, errors, planFingerprint}；失败返回 valid=false 的结构并附错误，供重试/降级。
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> validatePlan(Map<String, Object> dataset, Map<String, Object> profile,
                                            Map<String, Object> plan) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("dataset", dataset);
        payload.put("profile", profile);
        payload.put("plan", plan);
        try {
            return invoke("validate-plan", payload);
        } catch (Exception e) {
            log.error("[T54][validate-plan] 校验呈现方案失败", e);
            Map<String, Object> fallback = new LinkedHashMap<>();
            fallback.put("valid", false);
            fallback.put("errors", Collections.singletonList("verifier_validate_error: " + e.getMessage()));
            fallback.put("planFingerprint", null);
            return fallback;
        }
    }

    /**
     * T57：确定性校验 AI 输出的 DashboardPresentation v1.0（纯引用/数据形态语义/12 列栅格）。
     * 返回 {valid, errors, planFingerprint}；失败返回 valid=false 的结构并附错误，供重试/降级。
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> validateDashboardPlan(Map<String, Object> dataset, Map<String, Object> profile,
                                                     Map<String, Object> plan) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("dataset", dataset);
        payload.put("profile", profile);
        payload.put("plan", plan);
        try {
            return invoke("validate-dashboard-plan", payload);
        } catch (Exception e) {
            log.error("[T57][validate-dashboard-plan] 校验看板呈现方案失败", e);
            Map<String, Object> fallback = new LinkedHashMap<>();
            fallback.put("valid", false);
            fallback.put("errors", Collections.singletonList("verifier_validate_error: " + e.getMessage()));
            fallback.put("planFingerprint", null);
            return fallback;
        }
    }

    /**
     * T57：由 verifier dashboard-plan-result 组装 AdaptiveResult v1.1（kind=chart；合法看板方案或确定性降级）。
     */
    public Map<String, Object> finalizeDashboardPlan(Map<String, Object> dataset, Map<String, Object> profile,
                                                     Map<String, Object> plan, List<String> errors,
                                                     Map<String, Object> generation) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("dataset", dataset);
        payload.put("profile", profile);
        payload.put("plan", plan);
        payload.put("errors", errors == null ? Collections.emptyList() : errors);
        payload.put("generation", generation == null ? Collections.emptyMap() : generation);
        try {
            return invoke("dashboard-plan-result", payload);
        } catch (Exception e) {
            log.error("[T57][dashboard-plan-result] 组装看板 AdaptiveResult 失败", e);
            return null;
        }
    }

    /**
     * T54：由 verifier plan-result 组装 AdaptiveResult v1.1（合法方案或确定性降级基础明细）。
     */
    public Map<String, Object> finalizePlan(Map<String, Object> dataset, Map<String, Object> profile,
                                            Map<String, Object> plan, List<String> errors,
                                            Map<String, Object> generation) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("dataset", dataset);
        payload.put("profile", profile);
        payload.put("plan", plan);
        payload.put("errors", errors == null ? Collections.emptyList() : errors);
        payload.put("generation", generation == null ? Collections.emptyMap() : generation);
        try {
            return invoke("plan-result", payload);
        } catch (Exception e) {
            log.error("[T54][plan-result] 组装 AdaptiveResult 失败", e);
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    public static String feedbackText(Map<String, Object> verdict) {
        if (verdict != null) {
            Object fb = verdict.get("feedback");
            if (fb instanceof Map) {
                Object text = ((Map<String, Object>) fb).get("text");
                if (text instanceof String && !((String) text).isEmpty()) {
                    return (String) text;
                }
            }
        }
        return "上一版回答未通过来源校验。请仅依据本次已获得的工具返回与 <Reference> 原文重新生成完整回答，"
                + "不得编造数值或单据号，缺失字段写“该字段未返回”。";
    }

    /** 供验收日志读取当前解析到的校验器目录。 */
    public File resolveHomeDir() {
        List<Path> candidates = new ArrayList<>();
        candidates.add(Paths.get(home));
        candidates.add(Paths.get("..", "starPivot-verifier"));
        candidates.add(Paths.get("demo", "starPivot-verifier"));
        candidates.add(Paths.get("..", "..", "demo", "starPivot-verifier"));
        for (Path p : candidates) {
            Path abs = p.toAbsolutePath().normalize();
            if (Files.isRegularFile(abs.resolve("verifier").resolve("__main__.py"))) {
                return abs.toFile();
            }
        }
        throw new IllegalStateException("找不到 starPivot-verifier 目录，候选=" + candidates);
    }

    private Map<String, Object> invoke(String subcommand, Map<String, Object> payload) throws Exception {
        File cwd = resolveHomeDir();
        ProcessBuilder pb = new ProcessBuilder(python, "-X", "utf8", "-m", "verifier", subcommand);
        pb.directory(cwd);
        pb.environment().put("PYTHONUTF8", "1");
        pb.environment().put("PYTHONIOENCODING", "utf-8");
        long started = System.currentTimeMillis();
        Process process = pb.start();
        byte[] input = MAPPER.writeValueAsBytes(payload);
        try (OutputStream os = process.getOutputStream()) {
            os.write(input);
            os.flush();
        }
        CompletableFuture<byte[]> outFuture = CompletableFuture.supplyAsync(() -> readAll(process.getInputStream()));
        CompletableFuture<byte[]> errFuture = CompletableFuture.supplyAsync(() -> readAll(process.getErrorStream()));
        boolean finished;
        try {
            finished = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
            throw e;
        }
        if (!finished) {
            process.destroyForcibly();
            throw new IllegalStateException("Verifier " + subcommand + " 超时(" + timeoutMs + "ms)");
        }
        byte[] out = outFuture.get(5, TimeUnit.SECONDS);
        byte[] err = errFuture.get(5, TimeUnit.SECONDS);
        String errStr = new String(err, StandardCharsets.UTF_8).trim();
        if (!errStr.isEmpty()) {
            log.debug("[Verifier] {} stderr({}ms): {}", subcommand, System.currentTimeMillis() - started, errStr);
        }
        if (process.exitValue() != 0) {
            throw new IllegalStateException("Verifier " + subcommand + " exit=" + process.exitValue() + " stderr=" + errStr);
        }
        String outStr = new String(out, StandardCharsets.UTF_8).trim();
        if (outStr.isEmpty()) {
            throw new IllegalStateException("Verifier " + subcommand + " 无 stdout 输出");
        }
        return MAPPER.readValue(outStr, new TypeReference<Map<String, Object>>() {});
    }

    private static byte[] readAll(InputStream in) {
        try (InputStream stream = in) {
            return stream.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

}
