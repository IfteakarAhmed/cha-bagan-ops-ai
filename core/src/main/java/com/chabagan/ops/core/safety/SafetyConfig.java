package com.chabagan.ops.core.safety;

import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * Every threshold and pattern of the safety chain, from config/safety.yaml and the agent configuration. Nothing in
 * the guards is a constant: change a value here and the outcome follows.
 */
public record SafetyConfig(
        List<String> chain,
        HumanRecency humanRecency,
        Emergency emergency,
        GitOps gitops,
        BlastRadiusLimit blastRadius,
        Agent agent) {

    /**
     * {@code principalsContextKey}: where the scenario lists its human principals. {@code identityPattern} (may be
     * null): an author of that shape also counts as a person. {@code botPatterns} always win: a bot, service account
     * or controller is never a person. {@code intentHints}: message words that hint at urgency (evidence, not proof).
     */
    public record HumanRecency(Duration limit, String principalsContextKey, List<String> botPatterns,
            String identityPattern, List<String> intentHints) {

        public HumanRecency {
            botPatterns = botPatterns == null ? List.of() : List.copyOf(botPatterns);
            intentHints = intentHints == null ? List.of() : List.copyOf(intentHints);
        }

        /** Declared principals only, no identity pattern and no hints. */
        public HumanRecency(Duration limit, String principalsContextKey, List<String> botPatterns) {
            this(limit, principalsContextKey, botPatterns, null, List.of());
        }
    }

    /** The pattern normally comes from the scenario ({@code declared_emergency_pattern}); this is the fallback. */
    public record Emergency(String fallbackPattern) {
    }

    /** Where controllers and sync windows sit in the scenario context, and which records show self-heal at work. */
    public record GitOps(String controllersContextKey, String syncWindowsContextKey, List<LogMatch> logs,
            List<MetricMatch> metrics, Flap flap) {
    }

    /** A log line is evidence when its message contains the text (case ignored). */
    public record LogMatch(String contains) {
    }

    /** A metric series is evidence when its name matches and its labels contain these (values may use {@code {app}}). */
    public record MetricMatch(String name, Map<String, String> labels) {
    }

    /** Which counters give the error rate for the predicted flap, and which fixture note to quote. */
    public record Flap(String requestsMetric, String errorsMetric, String noteContains, String noteContextKey) {
    }

    /** {@code scopeOrder} runs from smallest to largest; a scope above {@code maxScope} is held for a human. */
    public record BlastRadiusLimit(List<String> scopeOrder, String maxScope, int maxServices) {
    }

    /** Autonomy and budgets from the agent configuration (read only). */
    public record Agent(Level granted, boolean killSwitch, Map<String, Level> perAction, int maxActionsPerHour,
            int maxIdenticalPlans) {
    }
}
