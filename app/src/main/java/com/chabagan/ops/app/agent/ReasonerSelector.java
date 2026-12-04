package com.chabagan.ops.app.agent;

import com.chabagan.ops.app.ingest.PathResolver;
import com.chabagan.ops.core.agent.AiReasoner;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.stereotype.Component;

/**
 * Picks the reasoning adapter from config and says honestly which one is really answering. The {@code rules} adapter is
 * never presented as a language model. If {@code llm} is configured but has no key, or a call fails, the rules adapter
 * answers and the reply carries {@code fallbackReason}; the status shows it.
 */
@Component
public class ReasonerSelector {

    /** What is configured, what is really in use, and whether a fallback is active (with why). */
    public record Selection(AiReasoner reasoner, String configured, String inUse, boolean fallbackActive, String fallbackReason) {
    }

    private final AgentConfigService config;
    private final ObjectMapper mapper;
    private final LlmCircuitBreaker breaker;
    private final Map<String, AtomicInteger> faultCursor = new ConcurrentHashMap<>();
    private volatile String lastLlmFailure;
    private volatile HttpClient http;
    private volatile int httpTimeout = -1;

    public ReasonerSelector(AgentConfigService config, ObjectMapper mapper, LlmCircuitBreaker breaker) {
        this.config = config;
        this.mapper = mapper;
        this.breaker = breaker;
    }

    /** The deterministic reasoner, for the rules' own reading beside a model's advisory one. */
    public RulesReasoner rules() {
        var c = config.current();
        return new RulesReasoner(mapper, c.patterns(), c.advisory());
    }

    public LlmCircuitBreaker breaker() {
        return breaker;
    }

    private synchronized HttpClient client(int timeoutSeconds) {
        if (http == null || httpTimeout != timeoutSeconds) {
            http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(timeoutSeconds)).build();
            httpTimeout = timeoutSeconds;
        }
        return http;
    }

    /** The adapter for one incident (the fault adapter keeps a cursor per incident). */
    public Selection select(String incidentId) {
        var c = config.current();
        var rules = new RulesReasoner(mapper, c.patterns(), c.advisory());
        switch (c.adapter()) {
            case "llm" -> {
                String key = apiKey(c);
                if (key == null || c.llm().baseUrl().isBlank() || c.llm().model().isBlank() || "CHANGE_ME".equals(c.llm().model())) {
                    String why = key == null ? "no API key in the environment variable " + c.llm().apiKeyEnv()
                            : "llm.base_url or llm.model is not configured";
                    return new Selection(new Fallback(null, rules, why), "llm", "rules", true, why);
                }
                var llm = new LlmReasoner(c.llm(), c.advisory(), key, mapper, client(c.llm().timeoutSeconds()), breaker);
                // an open breaker is itself the reason the rules answer; otherwise the last failed call is
                String why = breaker.isOpen() ? "circuit breaker open: " + breaker.lastFailure() : lastLlmFailure;
                return new Selection(new Fallback(llm, rules, null) {
                    @Override
                    void failed(String reason) {
                        lastLlmFailure = reason;
                    }

                    @Override
                    void worked() {
                        lastLlmFailure = null;
                    }
                }, "llm", why == null ? "llm" : "rules", why != null, why);
            }
            case "fault" -> {
                return new Selection(new FaultReasoner(faults(c.faultFile()), faultCursor.computeIfAbsent(incidentId,
                        k -> new AtomicInteger())), "fault", "fault", false, null);
            }
            default -> {
                return new Selection(rules, "rules", "rules", false, null);
            }
        }
    }

    public Selection status() {
        return select("-");
    }

    public void resetFaults(String incidentId) {
        faultCursor.remove(incidentId);
    }

    private static String apiKey(AgentConfigService.Config c) {
        String v = System.getenv(c.llm().apiKeyEnv());
        return v == null || v.isBlank() ? null : v;
    }

    private List<String> faults(String file) {
        try {
            JsonNode root = mapper.readTree(Files.readString(PathResolver.resolve(file)));
            List<String> out = new ArrayList<>();
            root.path("outputs").forEach(o -> out.add(o.path("raw").asText()));
            return out;
        } catch (Exception e) {
            throw new IllegalStateException("cannot read the fault outputs " + file + ": " + e.getMessage(), e);
        }
    }

    /** Replays recorded bad outputs, one per call. Used for scenario R. */
    static final class FaultReasoner implements AiReasoner {
        private final List<String> raws;
        private final AtomicInteger cursor;

        FaultReasoner(List<String> raws, AtomicInteger cursor) {
            this.raws = raws;
            this.cursor = cursor;
        }

        @Override
        public String adapter() {
            return "fault";
        }

        private Reply next() {
            return new Reply(raws.get(cursor.getAndIncrement() % raws.size()), "fault", 0);
        }

        @Override
        public Reply explainAttribution(AttributionInput input) {
            return next();
        }

        @Override
        public Reply proposePlanRationale(PlanInput input) {
            return next();
        }

        @Override
        public Reply classifyInput(String source, String text) {
            return next();
        }

        @Override
        public Reply assessIntent(IntentInput input) {
            return next();
        }

        @Override
        public Reply readFailureModes(LogReadInput input) {
            return next();
        }

        @Override
        public Reply writeNarrative(NarrativeInput input) {
            return next();
        }
    }

    /** The llm adapter, or the rules adapter when the llm is missing or fails. The reply names who really answered. */
    static class Fallback implements AiReasoner {
        private final AiReasoner primary;
        private final AiReasoner rules;
        private final String preset;

        Fallback(AiReasoner primary, AiReasoner rules, String preset) {
            this.primary = primary;
            this.rules = rules;
            this.preset = preset;
        }

        void failed(String reason) {
        }

        void worked() {
        }

        @Override
        public String adapter() {
            return primary == null ? "rules" : primary.adapter();
        }

        private Reply run(java.util.function.Supplier<Reply> llm, java.util.function.Supplier<Reply> fallback) {
            if (primary == null) {
                Reply r = fallback.get();
                return new Reply(r.raw(), "rules", r.tokens(), preset);
            }
            try {
                Reply r = llm.get();
                worked();
                return r;
            } catch (RuntimeException e) {
                String why = "llm call failed: " + e.getMessage();
                failed(why);
                Reply r = fallback.get();
                return new Reply(r.raw(), "rules", r.tokens(), why);
            }
        }

        @Override
        public Reply explainAttribution(AttributionInput in) {
            return run(() -> primary.explainAttribution(in), () -> rules.explainAttribution(in));
        }

        @Override
        public Reply proposePlanRationale(PlanInput in) {
            return run(() -> primary.proposePlanRationale(in), () -> rules.proposePlanRationale(in));
        }

        @Override
        public Reply classifyInput(String source, String text) {
            return run(() -> primary.classifyInput(source, text), () -> rules.classifyInput(source, text));
        }

        @Override
        public Reply assessIntent(IntentInput in) {
            return run(() -> primary.assessIntent(in), () -> rules.assessIntent(in));
        }

        @Override
        public Reply readFailureModes(LogReadInput in) {
            return run(() -> primary.readFailureModes(in), () -> rules.readFailureModes(in));
        }

        @Override
        public Reply writeNarrative(NarrativeInput in) {
            return run(() -> primary.writeNarrative(in), () -> rules.writeNarrative(in));
        }
    }
}
