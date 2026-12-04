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

    /**
     * ADVISORY task 1. JSON {@code {"reading": deliberate_mitigation|probable_mistake|unclear, "cited_evidence_ids": [ids],
     * "uncertainty_note": text}}: was the change a deliberate mitigation or a probable mistake, from its message, author,
     * timing and diff. See {@link Advisory}; the reply never changes a decision.
     */
    Reply assessIntent(IntentInput input);

    /**
     * ADVISORY task 2. JSON {@code {"failure_mode": code|unclear, "cited_log_ids": [ids], "reason": text}}: the mesh failure
     * mode the unstructured proxy log lines show. The lines carry no response flag; that is the point.
     */
    Reply readFailureModes(LogReadInput input);

    /** ADVISORY task 3. JSON {@code {"known", "not_known", "do_next", "cited_evidence_ids"}}, at most 120 words in all. */
    Reply writeNarrative(NarrativeInput input);

    /**
     * What the adapter said, and what it cost. {@code adapter} is the adapter that answered (after any fallback);
     * {@code model} and {@code latencyMs} are set by the llm adapter only.
     */
    record Reply(String raw, String adapter, int tokens, String fallbackReason, String model, long latencyMs) {
        public Reply(String raw, String adapter, int tokens) {
            this(raw, adapter, tokens, null, null, 0);
        }

        public Reply(String raw, String adapter, int tokens, String fallbackReason) {
            this(raw, adapter, tokens, fallbackReason, null, 0);
        }
    }

    /** One change to the object the cause names. {@code message} is untrusted text, or a note that it was withheld. */
    record ChangeView(String id, String commit, String author, String committedAt, long minutesBeforeDecision, String message,
            String field, String previousValue, String currentValue, boolean declaredEmergency) {
    }

    record IntentInput(String incidentId, String objectRef, String decisionTime, List<ChangeView> changes, List<String> removedUntrusted) {
        public List<String> shownIds() {
            return changes.stream().map(ChangeView::id).distinct().toList();
        }
    }

    /** One access-log line. {@code flag} is the structured response flag: used by the rules reading, NEVER sent to a model. */
    record LogLine(String id, String service, String level, String message, String flag) {
    }

    record LogReadInput(String incidentId, List<LogLine> lines, java.util.Map<String, String> modes) {
        public List<String> shownIds() {
            return lines.stream().map(LogLine::id).toList();
        }
    }

    record NarrativeInput(String incidentId, String causeKind, String objectRef, String field, String ruleSummary,
            String ladderAction, String ladderReason, List<String> evidenceIds, int maxWords) {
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
