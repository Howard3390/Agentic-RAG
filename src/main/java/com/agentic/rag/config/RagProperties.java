package com.agentic.rag.config;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/** Configuration bound from {@code rag.*} (which in turn resolves environment variables and .env). */
@Component
@ConfigurationProperties(prefix = "rag")
public class RagProperties {

    private Timeout timeout = new Timeout();
    private Llm llm = new Llm();
    private Mcp mcp = new Mcp();

    public Timeout getTimeout() {
        return timeout;
    }

    public void setTimeout(Timeout timeout) {
        this.timeout = timeout;
    }

    public Llm getLlm() {
        return llm;
    }

    public void setLlm(Llm llm) {
        this.llm = llm;
    }

    public Mcp getMcp() {
        return mcp;
    }

    public void setMcp(Mcp mcp) {
        this.mcp = mcp;
    }

    public static class Timeout {
        /** Overall request budget covering retrieval, judge and answer nodes. */
        private long requestMs = 1_200_000L;

        public long getRequestMs() {
            return requestMs;
        }

        public void setRequestMs(long requestMs) {
            this.requestMs = requestMs;
        }
    }

    public static class Llm {
        private String baseUrl = "";
        private String model = "";
        private String apiKey = "";
        private String endpointPath = "";
        private double temperature = 0.0;
        private int judgeMaxTokens = 350;
        private int answerMaxTokens = 600;
        private long timeoutMs = 60_000L;
        /** Total attempts per model call: 1 initial + at most 1 retry on transient failures. */
        private int maxAttempts = 2;
        private long retryBackoffMs = 500L;
        /** Outer safety wait for one agent node; 0 means 2 * timeoutMs + retryBackoffMs + 5000. */
        private long nodeWaitMs = 0L;
        private int maxIters = 1;
        private boolean nativeStructuredOutput = true;
        private Boolean enableThinking = Boolean.FALSE;
        private Map<String, Object> extraBody = new LinkedHashMap<>();
        private String envFile = "";

        public String getBaseUrl() {
            return baseUrl;
        }

        public void setBaseUrl(String baseUrl) {
            this.baseUrl = baseUrl;
        }

        public String getModel() {
            return model;
        }

        public void setModel(String model) {
            this.model = model;
        }

        public String getApiKey() {
            return apiKey;
        }

        public void setApiKey(String apiKey) {
            this.apiKey = apiKey;
        }

        public String getEndpointPath() {
            return endpointPath;
        }

        public void setEndpointPath(String endpointPath) {
            this.endpointPath = endpointPath;
        }

        public double getTemperature() {
            return temperature;
        }

        public void setTemperature(double temperature) {
            this.temperature = temperature;
        }

        public int getJudgeMaxTokens() {
            return judgeMaxTokens;
        }

        public void setJudgeMaxTokens(int judgeMaxTokens) {
            this.judgeMaxTokens = judgeMaxTokens;
        }

        public int getAnswerMaxTokens() {
            return answerMaxTokens;
        }

        public void setAnswerMaxTokens(int answerMaxTokens) {
            this.answerMaxTokens = answerMaxTokens;
        }

        public long getTimeoutMs() {
            return timeoutMs;
        }

        public void setTimeoutMs(long timeoutMs) {
            this.timeoutMs = timeoutMs;
        }

        public int getMaxAttempts() {
            return maxAttempts;
        }

        public void setMaxAttempts(int maxAttempts) {
            this.maxAttempts = maxAttempts;
        }

        public long getRetryBackoffMs() {
            return retryBackoffMs;
        }

        public void setRetryBackoffMs(long retryBackoffMs) {
            this.retryBackoffMs = retryBackoffMs;
        }

        public long getNodeWaitMs() {
            return nodeWaitMs;
        }

        public void setNodeWaitMs(long nodeWaitMs) {
            this.nodeWaitMs = nodeWaitMs;
        }

        public int getMaxIters() {
            return maxIters;
        }

        public void setMaxIters(int maxIters) {
            this.maxIters = maxIters;
        }

        public boolean isNativeStructuredOutput() {
            return nativeStructuredOutput;
        }

        public void setNativeStructuredOutput(boolean nativeStructuredOutput) {
            this.nativeStructuredOutput = nativeStructuredOutput;
        }

        public Boolean getEnableThinking() {
            return enableThinking;
        }

        public void setEnableThinking(Boolean enableThinking) {
            this.enableThinking = enableThinking;
        }

        public Map<String, Object> getExtraBody() {
            return extraBody;
        }

        public void setExtraBody(Map<String, Object> extraBody) {
            this.extraBody = extraBody == null ? new LinkedHashMap<>() : extraBody;
        }

        public String getEnvFile() {
            return envFile;
        }

        public void setEnvFile(String envFile) {
            this.envFile = envFile;
        }

        public long effectiveNodeWaitMs() {
            if (nodeWaitMs > 0) {
                return nodeWaitMs;
            }
            return Math.max(1, maxAttempts) * timeoutMs + retryBackoffMs + 5_000L;
        }
    }

    public static class Mcp {
        /** Python 3.11+ environment used to run the MCP bridge scripts (mcp==2.3.0). */
        private String python = "";
        private String lightragPython = "";
        private String linearragPython = "";
        private String lightragSourceDir = "";
        private String lightragIndexRoot = "";
        private String lightragEnvFile = "";
        private String linearragRoot = "";
        private String linearragCacheDir = "";
        private String scriptsDir = "";
        private int maxConcurrent = 4;
        private String protocolVersions = "2024-11-05,2025-03-26,2025-06-18,2025-11-25";
        private StageConfig dense = new StageConfig();
        private StageConfig linear = new StageConfig();
        private StageConfig light = new StageConfig();

        public Mcp() {
            dense.setChunkTopK(10);
            dense.setMaxTotalTokens(20000);
            dense.setTimeoutMs(180_000L);
            linear.setTopK(10);
            linear.setTimeoutMs(200_000L);
            light.setTopK(40);
            light.setChunkTopK(10);
            light.setMaxTotalTokens(30000);
            light.setTimeoutMs(240_000L);
        }

        public String getPython() {
            return python;
        }

        public void setPython(String python) {
            this.python = python;
        }

        public String getLightragPython() {
            return lightragPython;
        }

        public void setLightragPython(String lightragPython) {
            this.lightragPython = lightragPython;
        }

        public String getLinearragPython() {
            return linearragPython;
        }

        public void setLinearragPython(String linearragPython) {
            this.linearragPython = linearragPython;
        }

        public String getLightragSourceDir() {
            return lightragSourceDir;
        }

        public void setLightragSourceDir(String lightragSourceDir) {
            this.lightragSourceDir = lightragSourceDir;
        }

        public String getLightragIndexRoot() {
            return lightragIndexRoot;
        }

        public void setLightragIndexRoot(String lightragIndexRoot) {
            this.lightragIndexRoot = lightragIndexRoot;
        }

        public String getLightragEnvFile() {
            return lightragEnvFile;
        }

        public void setLightragEnvFile(String lightragEnvFile) {
            this.lightragEnvFile = lightragEnvFile;
        }

        public String getLinearragRoot() {
            return linearragRoot;
        }

        public void setLinearragRoot(String linearragRoot) {
            this.linearragRoot = linearragRoot;
        }

        public String getLinearragCacheDir() {
            return linearragCacheDir;
        }

        public void setLinearragCacheDir(String linearragCacheDir) {
            this.linearragCacheDir = linearragCacheDir;
        }

        public String getScriptsDir() {
            return scriptsDir;
        }

        public void setScriptsDir(String scriptsDir) {
            this.scriptsDir = scriptsDir;
        }

        public int getMaxConcurrent() {
            return maxConcurrent;
        }

        public void setMaxConcurrent(int maxConcurrent) {
            this.maxConcurrent = maxConcurrent;
        }

        public String getProtocolVersions() {
            return protocolVersions;
        }

        public void setProtocolVersions(String protocolVersions) {
            this.protocolVersions = protocolVersions;
        }

        public StageConfig getDense() {
            return dense;
        }

        public void setDense(StageConfig dense) {
            this.dense = dense;
        }

        public StageConfig getLinear() {
            return linear;
        }

        public void setLinear(StageConfig linear) {
            this.linear = linear;
        }

        public StageConfig getLight() {
            return light;
        }

        public void setLight(StageConfig light) {
            this.light = light;
        }
    }

    public static class StageConfig {
        /** Optional script path override (defaults to scripts-dir/<fixed script name>). */
        private String script = "";
        private long timeoutMs;
        private Integer chunkTopK;
        private Integer maxTotalTokens;
        private Integer topK;

        public String getScript() {
            return script;
        }

        public void setScript(String script) {
            this.script = script;
        }

        public long getTimeoutMs() {
            return timeoutMs;
        }

        public void setTimeoutMs(long timeoutMs) {
            this.timeoutMs = timeoutMs;
        }

        public Integer getChunkTopK() {
            return chunkTopK;
        }

        public void setChunkTopK(Integer chunkTopK) {
            this.chunkTopK = chunkTopK;
        }

        public Integer getMaxTotalTokens() {
            return maxTotalTokens;
        }

        public void setMaxTotalTokens(Integer maxTotalTokens) {
            this.maxTotalTokens = maxTotalTokens;
        }

        public Integer getTopK() {
            return topK;
        }

        public void setTopK(Integer topK) {
            this.topK = topK;
        }
    }
}