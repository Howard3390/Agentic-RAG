package com.agentic.rag.workflow;

import com.agentic.rag.domain.Evidence;
import com.agentic.rag.domain.JudgeDecision;
import com.agentic.rag.domain.RagState;
import com.agentic.rag.domain.Stage;
import com.agentic.rag.domain.StageEvent;
import com.agentic.rag.model.AnswerException;
import com.agentic.rag.model.EvidenceJudge;
import com.agentic.rag.model.GroundedAnswerService;
import com.agentic.rag.model.JudgeException;
import com.agentic.rag.retrieval.RetrievalException;
import com.agentic.rag.retrieval.Retriever;
import com.agentic.rag.retrieval.RetrieverRegistry;
import com.agentic.rag.util.ErrorSanitizer;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * Explicit Java state machine with deterministic stage order dense -> linear -> light.
 * It orchestrates the AgentScope Judge / Answer nodes and the three MCP retrievers, keeps the
 * evidence pool and stage history, and implements early stop, refusal and failure handling.
 */
@Component
public class RagWorkflow {

    public static final String DEFAULT_MISSING = "需要可核对的充分证据";

    private final RetrieverRegistry retrievers;
    private final EvidenceJudge evidenceJudge;
    private final GroundedAnswerService answerService;

    public RagWorkflow(
            RetrieverRegistry retrievers,
            EvidenceJudge evidenceJudge,
            GroundedAnswerService answerService) {
        this.retrievers = retrievers;
        this.evidenceJudge = evidenceJudge;
        this.answerService = answerService;
    }

    /**
     * Runs the cascade on a fresh {@link RagState}. The state is mutated in place so a caller
     * can snapshot partial stage history if the overall request times out.
     */
    public void run(RagCommand command, RagState state) {
        state.markStarted();
        if (state.retrieveOnly()) {
            runRetrieveOnly(command, state);
            return;
        }
        while (true) {
            checkCancelled();
            Stage stage = state.currentStage();

            // ---------- retrieve node ----------
            RetrievalOutcome retrieval = retrieve(stage, command, state);
            state.setCurrentEvidence(retrieval.evidence());
            state.setRetrievalError(retrieval.errorCode(), retrieval.errorMessage());
            state.recordEvent(
                    StageEvent.retrieve(
                            stage,
                            stage.toolName(),
                            retrieval.elapsedMs(),
                            retrieval.evidence().size(),
                            retrieval.errorCode(),
                            retrieval.errorMessage()));
            if (retrieval.errorCode() != null) {
                state.recordStageError(stage, retrieval.errorCode());
            }
            checkCancelled();

            // ---------- judge node ----------
            long judgeStart = System.nanoTime();
            List<Evidence> ordered = state.orderedEvidenceForJudge();
            state.setJudgeEvidence(ordered);
            JudgeDecision decision = null;
            String reason;
            List<String> missing;
            List<Integer> ids;
            boolean skipped = false;
            String judgeErrorCode = null;
            String judgeErrorMessage = null;
            if (retrieval.errorCode() != null) {
                skipped = true;
                reason = stage.value() + " 检索失败，无法判断证据是否足够";
                missing = List.of(DEFAULT_MISSING);
                ids = List.of();
                judgeErrorCode = retrieval.errorCode();
                judgeErrorMessage = retrieval.errorMessage();
            } else if (ordered.isEmpty()) {
                skipped = true;
                reason = stage.value() + " 阶段没有检索到片段";
                missing = List.of(DEFAULT_MISSING);
                ids = List.of();
            } else {
                try {
                    decision = evidenceJudge.judge(state.query(), ordered);
                    state.setAnyValidJudgement(true);
                    reason = decision.reason();
                    if (decision.sufficient()) {
                        missing = List.of();
                        ids = decision.supportingIds();
                    } else {
                        missing = decision.missingInfo();
                        ids = List.of();
                    }
                } catch (JudgeException e) {
                    reason = "LLM 判断失败";
                    missing = List.of(DEFAULT_MISSING);
                    ids = List.of();
                    judgeErrorCode = e.code();
                    judgeErrorMessage = sanitizeOrDefault(e.getMessage(), defaultJudgeMessage(e.code()));
                } catch (RuntimeException e) {
                    reason = "LLM 判断失败";
                    missing = List.of(DEFAULT_MISSING);
                    ids = List.of();
                    judgeErrorCode = "JUDGE_FAILED";
                    judgeErrorMessage = "模型判定失败";
                }
            }
            boolean sufficient = decision != null && decision.sufficient();
            state.setSufficient(sufficient);
            state.setJudgeReason(reason);
            state.setMissingInfo(missing);
            state.setSupportingIds(ids);
            state.setJudgeError(judgeErrorCode, judgeErrorMessage);
            state.recordEvent(
                    StageEvent.judge(
                            stage,
                            elapsedMs(judgeStart),
                            sufficient,
                            reason,
                            missing,
                            skipped,
                            judgeErrorCode,
                            judgeErrorMessage));
            if (judgeErrorCode != null) {
                state.recordStageError(stage, judgeErrorCode);
            }
            checkCancelled();

            // ---------- route after judge ----------
            if (sufficient) {
                generateAnswer(command, state, stage);
                return;
            }
            if (stage == state.maxStage() || stage.next() == null || retrievers.get(stage.next()) == null) {
                concludeInsufficient(state);
                return;
            }

            // ---------- compress node (only current-stage new evidence) ----------
            long compressStart = System.nanoTime();
            List<Evidence> selected =
                    EvidenceCompressor.compress(
                            state.query(), state.currentEvidence(), EvidenceCompressor.DEFAULT_MAX_ITEMS);
            int kept = 0;
            for (Evidence item : selected) {
                if (state.evidencePool().addIfAbsent(item)) {
                    kept++;
                }
            }
            state.recordEvent(StageEvent.compress(stage, elapsedMs(compressStart), kept));

            // ---------- advance stage ----------
            state.advanceTo(stage.next());
        }
    }

    private void runRetrieveOnly(RagCommand command, RagState state) {
        Stage stage = Stage.DENSE;
        RetrievalOutcome retrieval = retrieve(stage, command, state);
        state.setCurrentEvidence(retrieval.evidence());
        state.setRetrievalError(retrieval.errorCode(), retrieval.errorMessage());
        state.recordEvent(
                StageEvent.retrieve(
                        stage,
                        stage.toolName(),
                        retrieval.elapsedMs(),
                        retrieval.evidence().size(),
                        retrieval.errorCode(),
                        retrieval.errorMessage()));
        if (retrieval.errorCode() != null) {
            state.recordStageError(stage, retrieval.errorCode());
        }
    }

    private RetrievalOutcome retrieve(Stage stage, RagCommand command, RagState state) {
        long start = System.nanoTime();
        List<Evidence> evidence = List.of();
        String errorCode = null;
        String errorMessage = null;
        try {
            Retriever retriever = retrievers.get(stage);
            if (retriever == null) {
                throw new RetrievalException("RETRIEVER_NOT_CONFIGURED", "当前阶段检索器未配置");
            }
            List<Evidence> found = retriever.search(state.query(), command.dataset());
            if (found != null) {
                evidence = List.copyOf(found);
            }
        } catch (RetrievalException e) {
            errorCode = e.code();
            errorMessage = sanitizeOrDefault(e.getMessage(), defaultRetrievalMessage(e.code()));
        } catch (RuntimeException e) {
            errorCode = "RETRIEVE_FAILED";
            errorMessage = "检索工具执行失败";
        }
        return new RetrievalOutcome(evidence, errorCode, errorMessage, elapsedMs(start));
    }

    private void generateAnswer(RagCommand command, RagState state, Stage stage) {
        long start = System.nanoTime();
        List<Evidence> ordered = state.judgeEvidence();
        List<Evidence> selected = new ArrayList<>();
        for (Integer id : state.supportingIds()) {
            if (id != null && id >= 1 && id <= ordered.size()) {
                selected.add(ordered.get(id - 1));
            }
        }
        // Judge validated ids within the shown context; fall back defensively to shown evidence.
        List<Evidence> answerEvidence = selected.isEmpty() ? ordered : selected;
        state.setAnswerEvidence(answerEvidence);
        try {
            GroundedAnswerService.AnswerResult result =
                    answerService.answer(state.query(), answerEvidence);
            state.setAnswer(result.answer());
            state.setAnswerSourceIds(result.sourceIds());
            state.setCitedNumbers(result.citedNumbers());
            state.setAnswerError(null, null);
            state.recordEvent(StageEvent.answer(stage, elapsedMs(start), null, null));
        } catch (AnswerException e) {
            String message = sanitizeOrDefault(e.getMessage(), defaultAnswerMessage(e.code()));
            failAnswer(state, stage, e.code(), message, start);
        } catch (RuntimeException e) {
            failAnswer(state, stage, "ANSWER_FAILED", "回答生成失败", start);
        }
    }

    private void failAnswer(
            RagState state, Stage stage, String code, String message, long eventStartNanos) {
        state.setAnswer(null);
        state.setAnswerSourceIds(List.of());
        state.setCitedNumbers(List.of());
        state.setAnswerError(code, message);
        state.recordStageError(stage, code);
        state.recordEvent(StageEvent.answer(stage, elapsedMs(eventStartNanos), code, message));
    }

    private void concludeInsufficient(RagState state) {
        boolean technicalFailure = !state.anyValidJudgement() && state.anyDependencyError();
        state.setAnswerSourceIds(List.of());
        state.setAnswerEvidence(List.of());
        if (technicalFailure) {
            state.setTechnicalFailure(true);
            state.setAnswer(null);
            return;
        }
        String missing = String.join("；", state.missingInfo());
        String answer = "当前已接入的检索阶段证据不足，无法可靠回答。";
        if (!missing.isEmpty()) {
            answer += " 缺少：" + missing + "。";
        }
        state.setAnswer(answer);
    }

    private static void checkCancelled() {
        if (Thread.currentThread().isInterrupted()) {
            throw new RagCancelledException();
        }
    }

    private static long elapsedMs(long startNanos) {
        return Math.max(0, (System.nanoTime() - startNanos) / 1_000_000L);
    }

    private static String sanitizeOrDefault(String raw, String fallback) {
        String sanitized = ErrorSanitizer.sanitize(raw);
        return sanitized.isEmpty() ? fallback : sanitized;
    }

    private static String defaultRetrievalMessage(String code) {
        if (code == null) {
            return "检索工具执行失败";
        }
        return switch (code) {
            case "MCP_TIMEOUT", "RETRIEVAL_TIMEOUT" -> "检索工具响应超时";
            case "MCP_START_FAILED" -> "无法启动检索工具进程";
            case "MCP_TOOL_ERROR" -> "检索工具返回错误";
            case "MCP_PROTOCOL_ERROR" -> "检索工具协议握手失败";
            case "RETRIEVAL_CONFIG_MISSING" -> "检索配置不完整";
            case "RETRIEVER_NOT_CONFIGURED" -> "当前阶段检索器未配置";
            default -> "检索工具执行失败";
        };
    }

    private static String defaultJudgeMessage(String code) {
        if (code == null) {
            return "模型判定失败";
        }
        return switch (code) {
            case "JUDGE_TIMEOUT" -> "模型判定超时";
            case "JUDGE_INVALID_JSON" -> "Judge 返回了非法 JSON";
            case "JUDGE_INVALID_SCHEMA" -> "Judge 返回了无效的字段或证据编号";
            default -> "模型判定失败";
        };
    }

    private static String defaultAnswerMessage(String code) {
        if (code == null) {
            return "回答生成失败";
        }
        return switch (code) {
            case "ANSWER_TIMEOUT" -> "回答模型超时";
            case "ANSWER_EMPTY" -> "回答模型返回了空内容";
            case "ANSWER_NO_CITATIONS" -> "回答未包含有效引用";
            case "ANSWER_CITATION_ZERO" -> "回答包含无效引用编号 [0]";
            case "ANSWER_CITATION_OUT_OF_RANGE" -> "回答引用了未展示的证据编号";
            default -> "回答生成失败";
        };
    }

    private record RetrievalOutcome(
            List<Evidence> evidence, String errorCode, String errorMessage, long elapsedMs) {}
}