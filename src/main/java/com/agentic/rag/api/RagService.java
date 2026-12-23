package com.agentic.rag.api;

import com.agentic.rag.config.DatasetCatalog;
import com.agentic.rag.config.ExecutionMode;
import com.agentic.rag.config.RagProperties;
import com.agentic.rag.config.ReadinessChecker;
import com.agentic.rag.domain.Evidence;
import com.agentic.rag.domain.RagState;
import com.agentic.rag.domain.Stage;
import com.agentic.rag.domain.StageEvent;
import com.agentic.rag.util.Excerpts;
import com.agentic.rag.workflow.RagCancelledException;
import com.agentic.rag.workflow.RagCommand;
import com.agentic.rag.workflow.RagWorkflow;
import jakarta.annotation.PreDestroy;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Validates requests, runs the Java workflow with an overall request timeout (504) and maps
 * state to the REST response (400 invalid, 502 dependency errors, 200 normal statuses).
 */
@Service
public class RagService {

    private static final Logger log = LoggerFactory.getLogger(RagService.class);

    private final RagWorkflow workflow;
    private final RagProperties properties;
    private final ExecutionMode mode;
    private final ReadinessChecker readinessChecker;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    public RagService(
            RagWorkflow workflow,
            RagProperties properties,
            ExecutionMode mode,
            ReadinessChecker readinessChecker) {
        this.workflow = workflow;
        this.properties = properties;
        this.mode = mode;
        this.readinessChecker = readinessChecker;
    }

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }

    public RagResult ask(RagRequest request) {
        String query = request.query() == null ? "" : request.query().trim();
        if (query.isEmpty()) {
            throw new InvalidRequestException("query 不能为空");
        }
        DatasetCatalog.DatasetEntry dataset = DatasetCatalog.find(request.dataset())
                .orElseThrow(() -> new InvalidRequestException("dataset 仅支持 hotpotqa、2wikimultihopqa、musique"));
        if (!Stage.isValidApiValue(request.maxStage())) {
            throw new InvalidRequestException("maxStage 仅支持 dense、linear、light");
        }
        Stage maxStage = Stage.fromApi(request.maxStage());
        boolean retrieveOnly = Boolean.TRUE.equals(request.retrieveOnly());
        String requestId = UUID.randomUUID().toString();
        RagCommand command = new RagCommand(query, dataset, maxStage, retrieveOnly);

        List<String> missing = readinessChecker.missingItems(command);
        if (!missing.isEmpty()) {
            String message = "live 模式缺少配置或资源：" + String.join("；", missing);
            return new RagResult(
                    502,
                    RagResponse.error(
                            requestId,
                            mode.value(),
                            query,
                            dataset.apiName(),
                            maxStage.value(),
                            retrieveOnly,
                            Stage.DENSE.value(),
                            missing,
                            List.of(),
                            0L,
                            "DEPENDENCY_NOT_CONFIGURED",
                            message,
                            Stage.DENSE.value()));
        }

        RagState state =
                new RagState(requestId, mode.value(), query, dataset.apiName(), maxStage, retrieveOnly);
        long timeoutMs = properties.getTimeout().getRequestMs() > 0
                ? properties.getTimeout().getRequestMs()
                : 1_200_000L;
        Future<?> future = executor.submit(() -> workflow.run(command, state));
        try {
            future.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            return timeoutResult(state, timeoutMs);
        } catch (InterruptedException e) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            return timeoutResult(state, timeoutMs);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RagCancelledException) {
                return timeoutResult(state, timeoutMs);
            }
            log.warn("RAG workflow failed unexpectedly for request {}: {}",
                    requestId, cause == null ? "unknown" : cause.getClass().getSimpleName());
            Stage failed = state.failedStage() != null ? state.failedStage() : state.currentStage();
            return new RagResult(
                    502,
                    RagResponse.error(
                            requestId,
                            mode.value(),
                            query,
                            dataset.apiName(),
                            maxStage.value(),
                            retrieveOnly,
                            state.currentStage() == null ? null : state.currentStage().value(),
                            state.missingInfo(),
                            state.snapshotHistory(),
                            state.elapsedMs(),
                            "WORKFLOW_FAILED",
                            "工作流执行失败，请稍后重试。",
                            failed == null ? null : failed.value()));
        }
        return buildResult(state);
    }

    private RagResult buildResult(RagState state) {
        long elapsed = state.elapsedMs();
        List<StageEvent> history = state.stageHistory();
        Stage current = state.currentStage();

        if (state.retrieveOnly()) {
            if (state.retrievalErrorCode() != null) {
                return errorResult(
                        state,
                        502,
                        state.retrievalErrorCode(),
                        safeDetail(state.retrievalErrorMessage(), "检索工具执行失败"),
                        Stage.DENSE);
            }
            List<RagResponse.SourceItem> sources = new ArrayList<>();
            int number = 1;
            for (Evidence item : state.currentEvidence()) {
                sources.add(sourceItem(number++, item));
            }
            return new RagResult(
                    200,
                    RagResponse.normal(
                            state.requestId(),
                            state.mode(),
                            "retrieved",
                            state.query(),
                            state.dataset(),
                            state.maxStage().value(),
                            true,
                            Stage.DENSE.value(),
                            null,
                            List.of(),
                            sources,
                            List.of(),
                            history,
                            elapsed));
        }

        if (state.answerErrorCode() != null) {
            String message = answerErrorMessage(state);
            return errorResult(state, 502, state.answerErrorCode(), message, current);
        }
        if (state.technicalFailure()) {
            Stage failed = state.failedStage() != null ? state.failedStage() : current;
            return errorResult(
                    state,
                    502,
                    "DEPENDENCY_FAILURE",
                    "检索或判定依赖持续失败，无法完成证据判定。",
                    failed);
        }
        if (state.sufficient()) {
            if (state.answer() == null) {
                return errorResult(state, 502, "ANSWER_FAILED", "回答生成失败，未生成已验证回答。", current);
            }
            return new RagResult(
                    200,
                    RagResponse.normal(
                            state.requestId(),
                            state.mode(),
                            "answered",
                            state.query(),
                            state.dataset(),
                            state.maxStage().value(),
                            false,
                            current == null ? null : current.value(),
                            state.answer(),
                            state.answerSourceIds(),
                            citedSources(state),
                            List.of(),
                            history,
                            elapsed));
        }
        return new RagResult(
                200,
                RagResponse.normal(
                        state.requestId(),
                        state.mode(),
                        "insufficient",
                        state.query(),
                        state.dataset(),
                        state.maxStage().value(),
                        false,
                        current == null ? null : current.value(),
                        state.answer(),
                        List.of(),
                        List.of(),
                        state.missingInfo(),
                        history,
                        elapsed));
    }

    private RagResult errorResult(
            RagState state, int httpStatus, String errorCode, String message, Stage failedStage) {
        return new RagResult(
                httpStatus,
                RagResponse.error(
                        state.requestId(),
                        state.mode(),
                        state.query(),
                        state.dataset(),
                        state.maxStage().value(),
                        state.retrieveOnly(),
                        state.currentStage() == null ? null : state.currentStage().value(),
                        state.missingInfo(),
                        state.stageHistory(),
                        state.elapsedMs(),
                        errorCode,
                        message,
                        failedStage == null ? null : failedStage.value()));
    }

    private RagResult timeoutResult(RagState state, long timeoutMs) {
        String seconds = String.format(Locale.ROOT, "%.1f", timeoutMs / 1000.0);
        if (seconds.endsWith(".0")) {
            seconds = seconds.substring(0, seconds.length() - 2);
        }
        String message = "请求超过整体等待时间（" + seconds + " 秒），已取消并回收子进程。";
        Stage current = state.currentStage();
        return new RagResult(
                504,
                RagResponse.error(
                        state.requestId(),
                        state.mode(),
                        state.query(),
                        state.dataset(),
                        state.maxStage().value(),
                        state.retrieveOnly(),
                        current == null ? null : current.value(),
                        state.missingInfo(),
                        state.snapshotHistory(),
                        state.elapsedMs(),
                        "REQUEST_TIMEOUT",
                        message,
                        current == null ? null : current.value()));
    }

    private List<RagResponse.SourceItem> citedSources(RagState state) {
        List<Evidence> answerEvidence = state.answerEvidence();
        TreeSet<Integer> numbers = new TreeSet<>(state.citedNumbers());
        List<RagResponse.SourceItem> sources = new ArrayList<>();
        for (Integer number : numbers) {
            if (number != null && number >= 1 && number <= answerEvidence.size()) {
                sources.add(sourceItem(number, answerEvidence.get(number - 1)));
            }
        }
        return sources;
    }

    private static RagResponse.SourceItem sourceItem(int number, Evidence evidence) {
        return new RagResponse.SourceItem(
                number,
                evidence.sourceId(),
                evidence.sourceRef(),
                evidence.retrievalStage() == null ? null : evidence.retrievalStage().value(),
                Excerpts.excerpt(evidence.content()));
    }

    private static String answerErrorMessage(RagState state) {
        String code = state.answerErrorCode();
        String detail = state.answerErrorMessage() == null ? "" : state.answerErrorMessage();
        if ("ANSWER_NO_CITATIONS".equals(code)
                || "ANSWER_CITATION_ZERO".equals(code)
                || "ANSWER_CITATION_OUT_OF_RANGE".equals(code)
                || "ANSWER_EMPTY".equals(code)) {
            return "回答未通过引用校验（" + detail + "），未作为已验证回答展示。";
        }
        return "回答生成失败（" + detail + "），未生成已验证回答。";
    }

    private static String safeDetail(String message, String fallback) {
        return message == null || message.isBlank() ? fallback : message;
    }
}