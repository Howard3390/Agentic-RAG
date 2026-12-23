package com.agentic.rag.model;

import com.agentic.rag.config.ExecutionMode;
import com.agentic.rag.config.RagProperties;
import io.agentscope.core.ReActAgent;
import io.agentscope.core.model.ExecutionConfig;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import io.agentscope.core.model.ModelException;
import io.agentscope.core.model.ModelHttpException;
import io.agentscope.core.model.transport.HttpTransport;
import io.agentscope.core.model.transport.HttpTransportConfig;
import io.agentscope.core.model.transport.HttpTransportException;
import io.agentscope.core.model.transport.OkHttpTransport;
import io.agentscope.core.tool.Toolkit;
import io.agentscope.extensions.model.openai.OpenAIChatModel;
import java.io.IOException;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeoutException;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/**
 * Live profile configuration for AgentScope Java 2.0.1:
 * <ul>
 *   <li>Configures the OpenAI-compatible {@link OpenAIChatModel} from LLM_BASE_URL / LLM_MODEL /
 *       LLM_API_KEY (custom endpoint, role messages, output budget, structured output, timeout
 *       and a single retry on transient failures).</li>
 *   <li>Builds two independent {@link ReActAgent} roles: Judge Agent (structured output) and
 *       Answer Agent, each with its own system prompt and generation budget, no tools.</li>
 * </ul>
 */
@Configuration
@Profile("live")
public class AgentScopeModelConfig {

    public static final String JUDGE_SYSTEM_PROMPT = "prompts/judge-system.txt";
    public static final String ANSWER_SYSTEM_PROMPT = "prompts/answer-system.txt";

    @Bean
    public ExecutionMode executionMode() {
        return ExecutionMode.LIVE;
    }

    @Bean
    public LiveAgentRuntime liveAgentRuntime(RagProperties properties) {
        return new LiveAgentRuntime(properties);
    }

    @Bean
    public JudgeGateway judgeGateway(LiveAgentRuntime runtime) {
        return runtime::judge;
    }

    @Bean
    public AnswerGateway answerGateway(LiveAgentRuntime runtime) {
        return runtime::answer;
    }

    /** Builds the AgentScope OpenAI-compatible chat model from the resolved LLM_* settings. */
    public static OpenAIChatModel buildModel(RagProperties.Llm llm) {
        long timeoutMs = Math.max(1, llm.getTimeoutMs());
        Duration timeout = Duration.ofMillis(timeoutMs);
        HttpTransportConfig transportConfig = HttpTransportConfig.builder()
                .connectTimeout(Duration.ofMillis(Math.min(timeoutMs, 10_000L)))
                .readTimeout(timeout)
                .writeTimeout(Duration.ofMillis(Math.min(timeoutMs, 30_000L)))
                .responseTimeout(timeout)
                .streamIdleTimeout(timeout)
                .build();
        HttpTransport transport = OkHttpTransport.builder().config(transportConfig).build();
        OpenAIChatModel.Builder builder = OpenAIChatModel.builder()
                .apiKey(llm.getApiKey().trim())
                .modelName(llm.getModel().trim())
                .baseUrl(llm.getBaseUrl().trim())
                .stream(false)
                .nativeStructuredOutput(llm.isNativeStructuredOutput())
                .httpTransport(transport);
        if (llm.getEndpointPath() != null && !llm.getEndpointPath().isBlank()) {
            builder.endpointPath(llm.getEndpointPath().trim());
        }
        return builder.build();
    }

    public static ReActAgent buildJudgeAgent(Model model, RagProperties.Llm llm) {
        return ReActAgent.builder()
                .name("judge_agent")
                .sysPrompt(PromptLoader.load(JUDGE_SYSTEM_PROMPT))
                .model(model)
                .toolkit(new Toolkit())
                .maxIters(Math.max(1, llm.getMaxIters()))
                .generateOptions(generateOptions(llm, Math.max(1, llm.getJudgeMaxTokens())))
                .modelExecutionConfig(executionConfig(llm))
                .build();
    }

    public static ReActAgent buildAnswerAgent(Model model, RagProperties.Llm llm) {
        return ReActAgent.builder()
                .name("answer_agent")
                .sysPrompt(PromptLoader.load(ANSWER_SYSTEM_PROMPT))
                .model(model)
                .toolkit(new Toolkit())
                .maxIters(Math.max(1, llm.getMaxIters()))
                .generateOptions(generateOptions(llm, Math.max(1, llm.getAnswerMaxTokens())))
                .modelExecutionConfig(executionConfig(llm))
                .build();
    }

    static GenerateOptions generateOptions(RagProperties.Llm llm, int maxTokens) {
        GenerateOptions.Builder builder = GenerateOptions.builder()
                .modelName(llm.getModel().trim())
                .apiKey(llm.getApiKey().trim())
                .baseUrl(llm.getBaseUrl().trim())
                .stream(false)
                .temperature(llm.getTemperature())
                .maxTokens(maxTokens);
        if (llm.getEndpointPath() != null && !llm.getEndpointPath().isBlank()) {
            builder.endpointPath(llm.getEndpointPath().trim());
        }
        Map<String, Object> extraBody = new LinkedHashMap<>();
        if (llm.getEnableThinking() != null) {
            extraBody.put("enable_thinking", llm.getEnableThinking());
        }
        if (llm.getExtraBody() != null) {
            extraBody.putAll(llm.getExtraBody());
        }
        if (!extraBody.isEmpty()) {
            builder.additionalBodyParams(extraBody);
        }
        return builder.build();
    }

    static ExecutionConfig executionConfig(RagProperties.Llm llm) {
        long backoffMs = Math.max(0L, llm.getRetryBackoffMs());
        return ExecutionConfig.builder()
                .timeout(Duration.ofMillis(Math.max(1L, llm.getTimeoutMs())))
                .maxAttempts(Math.max(1, llm.getMaxAttempts()))
                .initialBackoff(Duration.ofMillis(backoffMs))
                .maxBackoff(Duration.ofMillis(backoffMs))
                .backoffMultiplier(1.0)
                .retryOn(AgentScopeModelConfig::isTransientFailure)
                .build();
    }

    /**
     * Transient failures: timeouts, IO/connection errors, HTTP 429 and 5xx. Non-transient
     * failures (400/401/403/404, invalid request) are not retried.
     */
    static boolean isTransientFailure(Throwable error) {
        for (Throwable current = error; current != null && current != current.getCause(); current = current.getCause()) {
            if (current instanceof TimeoutException || current instanceof IOException) {
                return true;
            }
            if (current instanceof HttpTransportException transportException) {
                Integer status = transportException.getStatusCode();
                if (status == null || status == 429 || (status >= 500 && status < 600)) {
                    return true;
                }
            }
            if (current instanceof ModelHttpException httpException) {
                Integer status = httpException.getStatusCode();
                if (status != null && (status == 429 || (status >= 500 && status < 600))) {
                    return true;
                }
            }
            if (current instanceof ModelException) {
                String message = current.getMessage();
                if (message != null && message.toLowerCase().contains("timeout")) {
                    return true;
                }
            }
        }
        return false;
    }
}