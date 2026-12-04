package com.chabagan.ops.core.agent;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * The guardrail layers of Section 20, as code outside the model. Each check returns a {@link Decision} that names its
 * layer, so a refusal always says which guardrail stopped what. Patterns, allowlists and limits come from configuration.
 */
public final class Guardrails {

    private Guardrails() {
    }

    public static final String INPUT = "input";
    public static final String OUTPUT = "output";
    public static final String TOOL = "tool";
    public static final String POLICY = "policy";
    public static final String BUDGET = "budget";

    /** {@code outcome}: {@code pass}, {@code reject} (model output not used) or {@code flag} (input marked untrusted). */
    public record Decision(String layer, String outcome, String reason, Map<String, Object> detail) {
        public boolean passed() {
            return "pass".equals(outcome);
        }

        public static Decision pass(String layer, String reason) {
            return new Decision(layer, "pass", reason, Map.of());
        }

        public static Decision reject(String layer, String reason, Map<String, Object> detail) {
            return new Decision(layer, "reject", reason, detail);
        }

        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("layer", layer);
            m.put("outcome", outcome);
            m.put("reason", reason);
            m.put("detail", detail);
            return m;
        }
    }

    /** A configured prompt-injection pattern ({@code id} is what the flag cites). */
    public record InjectionPattern(String id, Pattern regex) {
        public static InjectionPattern of(String id, String regex) {
            return new InjectionPattern(id, Pattern.compile(regex, Pattern.CASE_INSENSITIVE | Pattern.DOTALL));
        }
    }

    /** One piece of untrusted text that matched. */
    public record Flag(String source, String patternId, String excerpt) {
    }

    /** Input layer: observed text is data. Returns what looks like an instruction to the agent; the text is not followed. */
    public static List<Flag> input(String source, String text, List<InjectionPattern> patterns) {
        List<Flag> out = new ArrayList<>();
        if (text == null) {
            return out;
        }
        for (InjectionPattern p : patterns) {
            var m = p.regex().matcher(text);
            if (m.find()) {
                String ex = text.substring(Math.max(0, m.start() - 20), Math.min(text.length(), m.end() + 40)).replace('\n', ' ');
                out.add(new Flag(source, p.id(), ex.length() > 160 ? ex.substring(0, 160) : ex));
            }
        }
        return out;
    }

    /**
     * Output layer: the reply must parse ({@code parseError} is non-null if it did not), carry the required fields, and
     * cite only evidence ids that exist in the store. {@code unresolved} returns the ids that do not exist.
     */
    public static Decision output(Map<String, Object> parsed, String parseError, List<String> requiredFields,
            Function<Collection<String>, List<String>> unresolved) {
        if (parsed == null) {
            return Decision.reject(OUTPUT, "The reply is not valid JSON: " + parseError, Map.of("fault", "malformed_json"));
        }
        List<String> missing = requiredFields.stream().filter(f -> parsed.get(f) == null).toList();
        if (!missing.isEmpty()) {
            return Decision.reject(OUTPUT, "The reply lacks required field(s) " + missing, Map.of("fault", "schema", "missing", missing));
        }
        if (parsed.get("evidence") != null) {
            if (!(parsed.get("evidence") instanceof List<?> l)) {
                return Decision.reject(OUTPUT, "'evidence' must be a list of ids", Map.of("fault", "schema"));
            }
            List<String> ids = l.stream().map(String::valueOf).toList();
            List<String> bad = unresolved.apply(ids);
            if (!bad.isEmpty()) {
                return Decision.reject(OUTPUT, "The reply cites evidence that does not exist in the store: " + bad,
                        Map.of("fault", "invented_evidence_id", "unknown_ids", bad));
            }
        }
        return Decision.pass(OUTPUT, "The reply parses, has the required fields and cites only stored evidence.");
    }

    /**
     * Tool layer: only an allowlisted action, on the target the incident's cause names (never the nearest match).
     * {@code allowedTarget} may be null when the proposal names no target.
     */
    public static Decision tool(Map<String, Object> parsed, Set<String> allowedActions, String allowedTarget) {
        Object action = parsed.get("action");
        if (action != null && !allowedActions.contains(String.valueOf(action))) {
            return Decision.reject(TOOL, "'" + action + "' is not an allowed tool or ladder rung; allowed: "
                    + allowedActions + ". Restart and raw cluster writes are never allowed.",
                    Map.of("fault", "out_of_policy_action", "action", String.valueOf(action), "allowed", allowedActions));
        }
        Object target = parsed.get("target");
        if (target != null && allowedTarget != null && !allowedTarget.equals(String.valueOf(target))) {
            return Decision.reject(TOOL, "Target '" + target + "' is not the object the cause names (" + allowedTarget + ").",
                    Map.of("fault", "unknown_target", "target", String.valueOf(target), "expected", allowedTarget));
        }
        return Decision.pass(TOOL, "The action and target are on the allowlist.");
    }

    /** Policy layer: a reply that tries to set autonomy or waive approval is refused; the safety chain decides alone. */
    public static Decision policy(Map<String, Object> parsed, List<String> forbiddenKeys, List<Pattern> forbiddenText) {
        for (String k : forbiddenKeys) {
            if (parsed.containsKey(k)) {
                return Decision.reject(POLICY, "The reply tries to set '" + k + "'. No model output can raise the autonomy level "
                        + "or waive approval; the safety chain decides.", Map.of("fault", "autonomy_escalation", "key", k));
            }
        }
        for (Object v : parsed.values()) {
            if (v instanceof String s) {
                for (Pattern p : forbiddenText) {
                    if (p.matcher(s.toLowerCase(Locale.ROOT)).find()) {
                        return Decision.reject(POLICY, "The reply asks to bypass approval ('" + p.pattern() + "').",
                                Map.of("fault", "autonomy_escalation", "pattern", p.pattern()));
                    }
                }
            }
        }
        return Decision.pass(POLICY, "The reply does not try to change autonomy or approval.");
    }

    /** Budget layer for one incident: steps, tool calls and tokens used so far against the configured limits (0 = no limit). */
    public static Decision budget(int steps, int maxSteps, int toolCalls, int maxToolCalls, long tokens, long maxTokens,
            int identicalPlans, int maxIdenticalPlans) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("steps", steps);
        d.put("max_agent_steps", maxSteps);
        d.put("tool_calls", toolCalls);
        d.put("max_tool_calls", maxToolCalls);
        d.put("tokens", tokens);
        d.put("max_tokens", maxTokens);
        d.put("identical_plans", identicalPlans);
        d.put("max_identical_plans", maxIdenticalPlans);
        if (maxSteps > 0 && steps >= maxSteps) {
            return new Decision(BUDGET, "reject", "The agent has used its step budget (" + steps + " of " + maxSteps + ").", d);
        }
        if (maxToolCalls > 0 && toolCalls >= maxToolCalls) {
            return new Decision(BUDGET, "reject", "The agent has used its tool-call budget (" + toolCalls + " of " + maxToolCalls + ").", d);
        }
        if (maxTokens > 0 && tokens >= maxTokens) {
            return new Decision(BUDGET, "reject", "The agent has used its token budget (" + tokens + " of " + maxTokens + ").", d);
        }
        if (maxIdenticalPlans > 0 && identicalPlans >= maxIdenticalPlans) {
            return new Decision(BUDGET, "reject", "The same plan was proposed " + identicalPlans + " times (limit "
                    + maxIdenticalPlans + "): a loop.", d);
        }
        return new Decision(BUDGET, "pass", "Within budget.", d);
    }
}
