package com.agentic.rag.model;

import com.agentic.rag.domain.Evidence;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

/**
 * Answer node semantics from the old llm.py plus the missing citation-0 boundary check.
 * Only items actually shown to the model may be cited; [n] is renumbered from 1 over the
 * selected evidence passed to this service.
 */
@Service
public class GroundedAnswerService {

    private static final Pattern CITATION = Pattern.compile("\\[(\\d+)\\]");

    private final AnswerGateway gateway;

    public GroundedAnswerService(AnswerGateway gateway) {
        this.gateway = gateway;
    }

    public record AnswerResult(String answer, List<String> sourceIds, List<Integer> citedNumbers) {}

    public AnswerResult answer(String query, List<Evidence> answerEvidence) {
        EvidenceContext.Rendered rendered = EvidenceContext.render(answerEvidence);
        if (rendered.shownCount() == 0) {
            throw new AnswerException("ANSWER_EMPTY_EVIDENCE", "没有可提供给回答模型的证据");
        }
        String userPrompt = EvidenceJudge.METHOD_USER_PREFIX + query + "\n\n证据：\n" + rendered.text();
        String raw;
        try {
            raw = gateway.answer(userPrompt);
        } catch (ModelInvocationException e) {
            String code = "MODEL_TIMEOUT".equals(e.code()) ? "ANSWER_TIMEOUT" : "ANSWER_CALL_FAILED";
            throw new AnswerException(code, EvidenceJudge.safeMessage(e));
        } catch (RuntimeException e) {
            throw new AnswerException("ANSWER_CALL_FAILED", "模型调用失败");
        }
        return validate(raw, answerEvidence, rendered.shownCount());
    }

    /** Parses and validates citations in a raw answer against the shown evidence count. */
    public static AnswerResult validate(String raw, List<Evidence> answerEvidence, int shownCount) {
        String answer = raw == null ? "" : raw.trim();
        if (answer.isEmpty()) {
            throw new AnswerException("ANSWER_EMPTY", "回答模型返回了空内容");
        }
        Matcher matcher = CITATION.matcher(answer);
        List<Integer> numbers = new ArrayList<>();
        while (matcher.find()) {
            String digits = matcher.group(1);
            if (digits.length() > 9) {
                throw new AnswerException("ANSWER_CITATION_OUT_OF_RANGE", "回答引用了未展示的证据编号");
            }
            int number = Integer.parseInt(digits);
            if (number == 0) {
                throw new AnswerException("ANSWER_CITATION_ZERO", "回答包含无效引用编号 [0]");
            }
            if (number < 1 || number > shownCount) {
                throw new AnswerException("ANSWER_CITATION_OUT_OF_RANGE", "回答引用了未展示的证据编号");
            }
            numbers.add(number);
        }
        if (numbers.isEmpty()) {
            throw new AnswerException("ANSWER_NO_CITATIONS", "回答未包含有效的来源引用");
        }
        LinkedHashSet<String> sourceIds = new LinkedHashSet<>();
        for (int number : numbers) {
            sourceIds.add(answerEvidence.get(number - 1).sourceId());
        }
        return new AnswerResult(answer, List.copyOf(sourceIds), List.copyOf(numbers));
    }
}