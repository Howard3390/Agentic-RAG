package com.agentic.rag.domain;

import com.agentic.rag.workflow.EvidencePool;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Per-request workflow state. A fresh instance is created for every request; shared services
 * never hold user evidence or request state.
 */
public final class RagState {

    private final String requestId;
    private final String mode;
    private final String query;
    private final String dataset;
    private final Stage maxStage;
    private final boolean retrieveOnly;

    private volatile Stage currentStage;
    private volatile List<Evidence> currentEvidence = List.of();
    private final Map<Stage, List<Evidence>> stageEvidence = new LinkedHashMap<>();
    private final EvidencePool evidencePool = new EvidencePool();
    private final CopyOnWriteArrayList<StageEvent> stageHistory = new CopyOnWriteArrayList<>();

    private volatile boolean sufficient;
    private volatile String judgeReason = "";
    private volatile List<String> missingInfo = List.of();
    private volatile List<Integer> supportingIds = List.of();
    private volatile List<Evidence> judgeEvidence = List.of();

    private String retrievalErrorCode;
    private String retrievalErrorMessage;
    private String judgeErrorCode;
    private String judgeErrorMessage;
    private String answerErrorCode;
    private String answerErrorMessage;

    private volatile String answer;
    private List<Evidence> answerEvidence = List.of();
    private List<String> answerSourceIds = List.of();
    private List<Integer> citedNumbers = List.of();

    /** True once at least one Judge call returned a schema-valid decision (sufficient or not). */
    private boolean anyValidJudgement;
    /** True if any retrieval or judge dependency error occurred during the request. */
    private boolean anyDependencyError;
    /** Latest stage that produced a dependency error. */
    private volatile Stage failedStage;
    /** Per-stage error codes accumulated across the request (not cleared on stage switch). */
    private final Map<Stage, String> stageErrors = new LinkedHashMap<>();

    private volatile long startedNanos = System.nanoTime();
    private volatile boolean technicalFailure;

    public RagState(
            String requestId,
            String mode,
            String query,
            String dataset,
            Stage maxStage,
            boolean retrieveOnly) {
        this.requestId = requestId;
        this.mode = mode;
        this.query = query;
        this.dataset = dataset;
        this.maxStage = maxStage;
        this.retrieveOnly = retrieveOnly;
        this.currentStage = Stage.DENSE;
    }

    /** Ordered evidence list actually sent to the Judge; reused when selecting answer evidence. */
    public List<Evidence> orderedEvidenceForJudge() {
        Stage stage = currentStage;
        List<Evidence> poolItems = evidencePool.items();
        List<Evidence> combined = new ArrayList<>();
        if (stage == Stage.LIGHT) {
            combined.addAll(currentEvidence);
            combined.addAll(poolItems);
        } else {
            combined.addAll(poolItems);
            combined.addAll(currentEvidence);
        }
        return combined;
    }

    /** Clears only the current round's judgement and errors; pool and history are kept. */
    public void advanceTo(Stage next) {
        this.currentStage = next;
        this.currentEvidence = List.of();
        this.retrievalErrorCode = null;
        this.retrievalErrorMessage = null;
        this.sufficient = false;
        this.judgeReason = "";
        this.missingInfo = List.of();
        this.supportingIds = List.of();
        this.judgeEvidence = List.of();
        this.judgeErrorCode = null;
        this.judgeErrorMessage = null;
    }

    public void recordEvent(StageEvent event) {
        stageHistory.add(event);
    }

    public void recordStageError(Stage stage, String code) {
        failedStage = stage;
        anyDependencyError = true;
        stageErrors.put(stage, code);
    }

    public List<StageEvent> snapshotHistory() {
        return List.copyOf(stageHistory);
    }

    public String requestId() {
        return requestId;
    }

    public String mode() {
        return mode;
    }

    public String query() {
        return query;
    }

    public String dataset() {
        return dataset;
    }

    public Stage maxStage() {
        return maxStage;
    }

    public boolean retrieveOnly() {
        return retrieveOnly;
    }

    public Stage currentStage() {
        return currentStage;
    }

    public List<Evidence> currentEvidence() {
        return currentEvidence;
    }

    public void setCurrentEvidence(List<Evidence> currentEvidence) {
        this.currentEvidence = List.copyOf(currentEvidence);
        this.stageEvidence.put(currentStage, List.copyOf(currentEvidence));
    }

    public Map<Stage, List<Evidence>> stageEvidence() {
        return stageEvidence;
    }

    public EvidencePool evidencePool() {
        return evidencePool;
    }

    public List<StageEvent> stageHistory() {
        return List.copyOf(stageHistory);
    }

    public boolean sufficient() {
        return sufficient;
    }

    public void setSufficient(boolean sufficient) {
        this.sufficient = sufficient;
    }

    public String judgeReason() {
        return judgeReason;
    }

    public void setJudgeReason(String judgeReason) {
        this.judgeReason = judgeReason == null ? "" : judgeReason;
    }

    public List<String> missingInfo() {
        return missingInfo;
    }

    public void setMissingInfo(List<String> missingInfo) {
        this.missingInfo = missingInfo == null ? List.of() : List.copyOf(missingInfo);
    }

    public List<Integer> supportingIds() {
        return supportingIds;
    }

    public void setSupportingIds(List<Integer> supportingIds) {
        this.supportingIds = supportingIds == null ? List.of() : List.copyOf(supportingIds);
    }

    public List<Evidence> judgeEvidence() {
        return judgeEvidence;
    }

    public void setJudgeEvidence(List<Evidence> judgeEvidence) {
        this.judgeEvidence = List.copyOf(judgeEvidence);
    }

    public String retrievalErrorCode() {
        return retrievalErrorCode;
    }

    public String retrievalErrorMessage() {
        return retrievalErrorMessage;
    }

    public void setRetrievalError(String code, String message) {
        this.retrievalErrorCode = code;
        this.retrievalErrorMessage = message;
    }

    public String judgeErrorCode() {
        return judgeErrorCode;
    }

    public String judgeErrorMessage() {
        return judgeErrorMessage;
    }

    public void setJudgeError(String code, String message) {
        this.judgeErrorCode = code;
        this.judgeErrorMessage = message;
    }

    public String answerErrorCode() {
        return answerErrorCode;
    }

    public String answerErrorMessage() {
        return answerErrorMessage;
    }

    public void setAnswerError(String code, String message) {
        this.answerErrorCode = code;
        this.answerErrorMessage = message;
    }

    public String answer() {
        return answer;
    }

    public void setAnswer(String answer) {
        this.answer = answer;
    }

    public List<Evidence> answerEvidence() {
        return answerEvidence;
    }

    public void setAnswerEvidence(List<Evidence> answerEvidence) {
        this.answerEvidence = List.copyOf(answerEvidence);
    }

    public List<String> answerSourceIds() {
        return answerSourceIds;
    }

    public void setAnswerSourceIds(List<String> answerSourceIds) {
        this.answerSourceIds = List.copyOf(answerSourceIds);
    }

    public List<Integer> citedNumbers() {
        return citedNumbers;
    }

    public void setCitedNumbers(List<Integer> citedNumbers) {
        this.citedNumbers = List.copyOf(citedNumbers);
    }

    public boolean anyValidJudgement() {
        return anyValidJudgement;
    }

    public void setAnyValidJudgement(boolean anyValidJudgement) {
        this.anyValidJudgement = anyValidJudgement;
    }

    public boolean anyDependencyError() {
        return anyDependencyError;
    }

    public Stage failedStage() {
        return failedStage;
    }

    public Map<Stage, String> stageErrors() {
        return stageErrors;
    }

    public long startedNanos() {
        return startedNanos;
    }

    public void markStarted() {
        this.startedNanos = System.nanoTime();
    }

    public long elapsedMs() {
        return Math.max(0, (System.nanoTime() - startedNanos) / 1_000_000L);
    }

    public boolean technicalFailure() {
        return technicalFailure;
    }

    public void setTechnicalFailure(boolean technicalFailure) {
        this.technicalFailure = technicalFailure;
    }

    public boolean hasDependencyErrors() {
        return retrievalErrorCode != null || judgeErrorCode != null || answerErrorCode != null;
    }

    public Map<Stage, String> snapshotStageErrors() {
        return new EnumMap<>(stageErrors);
    }
}