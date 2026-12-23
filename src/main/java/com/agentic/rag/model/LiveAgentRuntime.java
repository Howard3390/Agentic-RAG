package com.agentic.rag.model;

import com.agentic.rag.config.RagProperties;
import io.agentscope.core.ReActAgent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.UserMessage;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeoutException;
import reactor.core.publisher.Mono;

/**
 * Holds the real AgentScope OpenAI-compatible model plus the two independent ReActAgent roles
 * (Judge Agent and Answer Agent). Each invocation uses a unique runtime session id and clears
 * the cached session state afterwards, so no previous turn or stage memory leaks into the next
 * call. Both agents have an empty toolkit: retrieval is orchestrated by the Java state machine.
 */
public final class LiveAgentRuntime {

    private final List<String> missingConfig;
    private final long nodeWaitMs;
    private final ReActAgent judgeAgent;
    private final ReActAgent answerAgent;

    public LiveAgentRuntime(RagProperties properties) {
        RagProperties.Llm llm = properties.getLlm();
        this.missingConfig = missingItems(llm);
        this.nodeWaitMs = llm.effectiveNodeWaitMs();
        if (missingConfig.isEmpty()) {
            var model = AgentScopeModelConfig.buildModel(llm);
            this.judgeAgent = AgentScopeModelConfig.buildJudgeAgent(model, llm);
            this.answerAgent = AgentScopeModelConfig.buildAnswerAgent(model, llm);
        } else {
            this.judgeAgent = null;
            this.answerAgent = null;
        }
    }

    public boolean available() {
        return missingConfig.isEmpty();
    }

    public List<String> missingConfigItems() {
        return missingConfig;
    }

    public String judge(String userPrompt) {
        return invoke(judgeAgent, true, userPrompt, "JUDGE_MODEL");
    }

    public String answer(String userPrompt) {
        return invoke(answerAgent, false, userPrompt, "ANSWER_MODEL");
    }

    private String invoke(ReActAgent agent, boolean structured, String userPrompt, String label) {
        if (agent == null) {
            throw new ModelInvocationException(
                    "MODEL_CONFIG_MISSING", "缺少模型配置：" + String.join("、", missingConfig));
        }
        RuntimeContext context = RuntimeContext.builder()
                .userId("local")
                .sessionId("rag-" + UUID.randomUUID())
                .build();
        try {
            Mono<Msg> mono = structured
                    ? agent.call(List.of(new UserMessage(userPrompt)), JudgeStructuredResponse.class, context)
                    : agent.call(List.of(new UserMessage(userPrompt)), context);
            Msg msg = mono.block(Duration.ofMillis(nodeWaitMs));
            if (msg == null) {
                throw new ModelInvocationException("MODEL_EMPTY_RESPONSE", "模型未返回内容");
            }
            String text = msg.getTextContent();
            return text == null ? "" : text;
        } catch (ModelInvocationException e) {
            throw e;
        } catch (RuntimeException e) {
            if (isTimeout(e)) {
                throw new ModelInvocationException("MODEL_TIMEOUT", "模型调用超时");
            }
            throw new ModelInvocationException("MODEL_CALL_FAILED", "模型调用失败");
        } finally {
            try {
                agent.clearStateCache(context);
            } catch (RuntimeException ignored) {
                // best effort cleanup
            }
        }
    }

    static List<String> missingItems(RagProperties.Llm llm) {
        List<String> missing = new ArrayList<>();
        if (isBlank(llm.getBaseUrl())) {
            missing.add("LLM_BASE_URL（或 AGENTIC_RAG_LLM_BASE_URL）");
        } else if (!llm.getBaseUrl().trim().matches("(?i)^https?://.+")) {
            missing.add("LLM_BASE_URL（需为 http:// 或 https:// 地址）");
        }
        if (isBlank(llm.getModel())) {
            missing.add("LLM_MODEL（或 AGENTIC_RAG_LLM_MODEL）");
        }
        if (isBlank(llm.getApiKey())) {
            missing.add("LLM_API_KEY（或 AGENTIC_RAG_LLM_API_KEY）");
        }
        return List.copyOf(missing);
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    static boolean isTimeout(Throwable error) {
        for (Throwable current = error; current != null && current != current.getCause(); current = current.getCause()) {
            if (current instanceof TimeoutException) {
                return true;
            }
            String message = current.getMessage();
            if (message != null) {
                String lower = message.toLowerCase();
                if (lower.contains("timeout") || lower.contains("timed out") || message.contains("超时")) {
                    return true;
                }
            }
        }
        return false;
    }
}