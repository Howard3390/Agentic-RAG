package com.agentic.rag.model;

import com.agentic.rag.domain.Evidence;
import com.agentic.rag.domain.JudgeDecision;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

/**
 * Judge node semantics from the old llm.py: numbered evidence context, JSON extraction and
 * strict business validation (boolean sufficient, string-array missing_info, 1-based integer
 * supporting_ids within the items actually shown to the model).
 */
@Service
public class EvidenceJudge {

    public static final String METHOD_USER_PREFIX = "问题：";

    private static final Pattern JSON_OBJECT = Pattern.compile("\\{.*\\}", Pattern.DOTALL);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final JudgeGateway gateway;

    public EvidenceJudge(JudgeGateway gateway) {
        this.gateway = gateway;
    }

    public JudgeDecision judge(String query, List<Evidence> orderedEvidence) {
        EvidenceContext.Rendered rendered = EvidenceContext.render(orderedEvidence);
        if (rendered.shownCount() == 0) {
            throw new JudgeException("JUDGE_NO_EVIDENCE_CONTEXT", "没有可提供给判定模型的证据");
        }
        String userPrompt = buildUserPrompt(query, rendered.text());
        String raw;
        try {
            raw = gateway.judge(userPrompt);
        } catch (ModelInvocationException e) {
            String code = "MODEL_TIMEOUT".equals(e.code()) ? "JUDGE_TIMEOUT" : "JUDGE_CALL_FAILED";
            throw new JudgeException(code, safeMessage(e));
        } catch (RuntimeException e) {
            throw new JudgeException("JUDGE_CALL_FAILED", "模型调用失败");
        }
        return parse(raw, rendered.shownCount());
    }

    /** Exposed for tests: builds the exact user message sent to the Judge role. */
    public static String buildUserPrompt(String query, String renderedContext) {
        return METHOD_USER_PREFIX + query + "\n\n证据：\n" + renderedContext;
    }

    static String safeMessage(ModelInvocationException e) {
        String message = e.getMessage();
        if (message != null && !message.isBlank()) {
            return message;
        }
        return "MODEL_TIMEOUT".equals(e.code()) ? "模型调用超时" : "模型调用失败";
    }

    /** Parses and strictly validates a raw Judge response. */
    public static JudgeDecision parse(String raw, int shownCount) {
        if (raw == null || raw.isBlank()) {
            throw new JudgeException("JUDGE_INVALID_JSON", "Judge 未返回 JSON");
        }
        Matcher matcher = JSON_OBJECT.matcher(raw);
        if (!matcher.find()) {
            throw new JudgeException("JUDGE_INVALID_JSON", "Judge 未返回 JSON");
        }
        JsonNode root;
        try {
            root = MAPPER.readTree(matcher.group());
        } catch (JsonProcessingException e) {
            throw new JudgeException("JUDGE_INVALID_JSON", "Judge 返回了无法解析的 JSON");
        }
        if (root == null || !root.isObject()) {
            throw new JudgeException("JUDGE_INVALID_SCHEMA", "Judge 结果不是 JSON 对象");
        }
        JsonNode sufficientNode = root.get("sufficient");
        if (sufficientNode == null || !sufficientNode.isBoolean()) {
            throw new JudgeException("JUDGE_INVALID_SCHEMA", "Judge 结果缺少布尔类型的 sufficient 字段");
        }
        JsonNode idsNode = root.get("supporting_ids");
        List<Integer> ids = new ArrayList<>();
        if (idsNode != null) {
            if (!idsNode.isArray()) {
                throw new JudgeException("JUDGE_INVALID_SCHEMA", "Judge 返回了无效的证据编号");
            }
            for (JsonNode idNode : idsNode) {
                if (!idNode.isIntegralNumber() || !idNode.canConvertToInt()) {
                    throw new JudgeException("JUDGE_INVALID_SCHEMA", "Judge 返回了无效的证据编号");
                }
                int id = idNode.intValue();
                if (id < 1 || id > shownCount) {
                    throw new JudgeException("JUDGE_INVALID_SCHEMA", "Judge 返回了无效的证据编号");
                }
                ids.add(id);
            }
        }
        JsonNode missingNode = root.get("missing_info");
        List<String> missing = new ArrayList<>();
        if (missingNode != null) {
            if (!missingNode.isArray()) {
                throw new JudgeException("JUDGE_INVALID_SCHEMA", "Judge 返回了无效的 missing_info");
            }
            for (JsonNode item : missingNode) {
                if (!item.isTextual()) {
                    throw new JudgeException("JUDGE_INVALID_SCHEMA", "Judge 返回了无效的 missing_info");
                }
                missing.add(item.asText());
            }
        }
        String reason = "";
        JsonNode reasonNode = root.get("reason");
        if (reasonNode != null && !reasonNode.isNull() && !reasonNode.isContainerNode()) {
            reason = reasonNode.asText().trim();
        }
        boolean sufficient = sufficientNode.booleanValue() && !ids.isEmpty();
        return new JudgeDecision(
                sufficient,
                reason,
                sufficient ? List.of() : List.copyOf(missing),
                sufficient ? List.copyOf(ids) : List.of());
    }
}