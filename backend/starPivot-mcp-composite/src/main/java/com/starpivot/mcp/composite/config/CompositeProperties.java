package com.starpivot.mcp.composite.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 复合视图的下游依赖与运行参数。
 *
 * <p>依赖全部是 MCP 端点（前四个查询包 + 共享主数据映射源），没有任何 JDBC 配置：
 * composite-mcp 不直连数据源，数据一律由下游包代取（需求书表 27）。
 */
@ConfigurationProperties(prefix = "starpivot.composite")
public class CompositeProperties {

    /** 单次下游工具调用的超时。 */
    private Duration requestTimeout = Duration.ofSeconds(30);

    /** 每个子件并行取数的线程数；1 表示串行（排查问题时用）。 */
    private int parallelism = 4;

    /** 下游依赖：key 为短名（mes/erp/wms/qms/mdm），用于结果里的 source 标识。 */
    private Map<String, Source> sources = new LinkedHashMap<>();

    public Duration getRequestTimeout() {
        return requestTimeout;
    }

    public void setRequestTimeout(Duration requestTimeout) {
        this.requestTimeout = requestTimeout;
    }

    public int getParallelism() {
        return parallelism;
    }

    public void setParallelism(int parallelism) {
        this.parallelism = parallelism;
    }

    public Map<String, Source> getSources() {
        return sources;
    }

    public void setSources(Map<String, Source> sources) {
        this.sources = sources;
    }

    public static class Source {

        /** 展示名，写进结果里的 source（如 MES-MCP）。 */
        private String displayName;

        /** Streamable HTTP 端点，如 http://127.0.0.1:48090/mcp。 */
        private String url;

        /** 关闭后该依赖不参与取数，结果里标注 UNCONFIGURED，不报错也不编造。 */
        private boolean enabled = true;

        /** 是否必需：必需依赖不可用时整张视图给「无法判定」，可选依赖缺失只标注。 */
        private boolean required = true;

        public String getDisplayName() {
            return displayName;
        }

        public void setDisplayName(String displayName) {
            this.displayName = displayName;
        }

        public String getUrl() {
            return url;
        }

        public void setUrl(String url) {
            this.url = url;
        }

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public boolean isRequired() {
            return required;
        }

        public void setRequired(boolean required) {
            this.required = required;
        }
    }
}
