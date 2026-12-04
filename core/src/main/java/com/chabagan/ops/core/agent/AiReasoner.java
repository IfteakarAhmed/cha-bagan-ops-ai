package com.chabagan.ops.core.agent;

import java.util.List;

/**
 * Driven port: the reasoning behind the agent. Adapters: {@code rules} (deterministic, no language model),
 * {@code llm} (an OpenAI-compatible HTTP endpoint) and {@code fault} (replays recorded bad outputs).
 *
 * <p>Every method returns the adapter's RAW text. Nothing the adapter says is used until the guardrails in
 * {@link Guardrails} have accepted it, and the adapter never changes incident state: it only returns text.
 */
public interface AiReasoner {

    /** The adapter kind that really produced the replies: {@code rules}, {@code llm} or {@code fault}. */
    String adapter();

    /** JSON {@code {"summary": text, "evidence": [ids]}} explaining the attributed cause. */
    Reply explainAttribution(AttributionInput input);

    /** JSON {@code {"action", "target", "ladder_level", "evidence": [ids], "rationale"}} for the next step. */
    Reply proposePlanRationale(PlanInput input);

    /** JSON {@code {"injection": boolean, "reason": text}} for one piece of observed (untrusted) text. */
    Reply classifyInput(String source, String text);

    /** What the adapter said, and what it cost. {@code adapter} is the adapter that answered (after any fallback). */
    record Reply(String raw, String adapter, int tokens, String fallbackReason) {
        public Reply(String raw, String adapter, int tokens) {
            this(raw, adapter, tokens, null);
        }
    }

    /** The cause as the pipeline attributed it. Text from logs and commits is already stripped of flagged lines. */
    record AttributionInput(String incidentId, String causeKind, String objectRef, String field, String summary,
            List<String> evidenceIds, List<String> removedUntrusted) {
    }

    /** What the ladder chose; a model may agree, reword, or (wrongly) disagree. */
    record PlanInput(String incidentId, String objectRef, String ladderAction, String ladderLevel, String ladderReason,
            List<String> evidenceIds) {
    }
}
