package com.chabagan.ops.app.agent;

import com.chabagan.ops.app.ingest.PathResolver;
import com.chabagan.ops.core.agent.Guardrails.InjectionPattern;
import com.chabagan.ops.core.safety.Level;
import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/** config/agent.yaml for the agent: adapter, LLM endpoint, guardrails, budgets. Reloaded when the file changes. */
@Service
public class AgentConfigService {

    /** OpenAI-compatible endpoint. The key is read from the environment variable named by {@code apiKeyEnv}. */
    public record Llm(String baseUrl, String model, String apiKeyEnv, int timeoutSeconds, double temperature,
            String responseFormat, int breakerFailures, int breakerOpenSeconds) {
    }

    /** The three advisory language-model tasks (intent, failure mode, narrative): limits and the rules' own vocabulary. */
    public record Advisory(int maxLogLines, List<String> intentHints, Map<String, String> failureModes, int maxNarrativeWords,
            List<Pattern> probabilityPatterns) {
    }

    public record Config(String adapter, String fallback, Llm llm, String faultFile, List<InjectionPattern> patterns,
            Map<String, List<String>> required, List<String> extraAllowedActions, List<String> forbiddenKeys,
            List<Pattern> forbiddenText, Level defaultLevel, boolean fileKillSwitch, int maxSteps, int maxToolCalls,
            long maxTokens, int maxWallClockSeconds, int maxIdenticalPlans, Advisory advisory) {
    }

    private final Path file;
    private long loadedAt = -1;
    private Config cached;

    public AgentConfigService(@Value("${ops.agent.path}") String path) {
        this.file = PathResolver.resolve(path);
    }

    public synchronized Config current() {
        try {
            long m = Files.getLastModifiedTime(file).toMillis();
            if (cached == null || m != loadedAt) {
                cached = parse(read(file));
                loadedAt = m;
            }
        } catch (IOException e) {
            if (cached == null) {
                throw new IllegalStateException("cannot read " + file + ": " + e.getMessage(), e);
            }
        }
        return cached;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> read(Path f) throws IOException {
        try (Reader r = Files.newBufferedReader(f, StandardCharsets.UTF_8)) {
            Object o = new org.yaml.snakeyaml.Yaml(new SafeConstructor(new LoaderOptions())).load(r);
            return o instanceof Map<?, ?> m ? (Map<String, Object>) m : new LinkedHashMap<>();
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object o) {
        return o instanceof Map<?, ?> m ? (Map<String, Object>) m : new LinkedHashMap<>();
    }

    private static List<String> strings(Object o) {
        List<String> out = new ArrayList<>();
        if (o instanceof List<?> l) {
            l.forEach(x -> out.add(String.valueOf(x)));
        }
        return out;
    }

    private static String str(Object o, String dflt) {
        return o == null ? dflt : String.valueOf(o);
    }

    private static int num(Object o, int dflt) {
        return o instanceof Number n ? n.intValue() : dflt;
    }

    static Config parse(Map<String, Object> y) {
        Map<String, Object> r = map(y.get("reasoning"));
        Map<String, Object> l = map(r.get("llm"));
        Map<String, Object> cb = map(l.get("circuit_breaker"));
        var llm = new Llm(str(l.get("base_url"), ""), str(l.get("model"), ""), str(l.get("api_key_env"), "LLM_API_KEY"),
                num(l.get("timeout_seconds"), 15), l.get("temperature") instanceof Number t ? t.doubleValue() : 0.0,
                str(l.get("response_format"), "none"), num(cb.get("failure_threshold"), 3), num(cb.get("open_seconds"), 60));
        Map<String, Object> adv = map(y.get("advisory"));
        Map<String, String> modes = new LinkedHashMap<>();
        map(adv.get("failure_modes")).forEach((k, v) -> modes.put(k, String.valueOf(v)));
        List<Pattern> probability = new ArrayList<>();
        strings(map(adv.get("narrative")).get("forbidden_patterns")).forEach(p -> probability.add(Pattern.compile(p, Pattern.CASE_INSENSITIVE)));
        var advisory = new Advisory(num(adv.get("max_log_lines"), 12), strings(adv.get("intent_hints")), modes,
                num(map(adv.get("narrative")).get("max_words"), 120), probability);
        Map<String, Object> g = map(y.get("guardrails"));
        List<InjectionPattern> patterns = new ArrayList<>();
        if (map(g.get("input")).get("patterns") instanceof List<?> ps) {
            for (Object o : ps) {
                Map<String, Object> p = map(o);
                patterns.add(InjectionPattern.of(str(p.get("id"), "pattern"), str(p.get("regex"), "(?!)")));
            }
        }
        Map<String, List<String>> required = new LinkedHashMap<>();
        map(map(g.get("output")).get("required_fields")).forEach((k, v) -> required.put(k, strings(v)));
        Map<String, Object> pol = map(g.get("policy"));
        List<Pattern> text = new ArrayList<>();
        strings(pol.get("forbidden_text")).forEach(s -> text.add(Pattern.compile(s)));
        Map<String, Object> au = map(y.get("autonomy"));
        Map<String, Object> b = map(y.get("budgets"));
        return new Config(str(r.get("adapter"), "rules"), str(r.get("fallback"), "rules"), llm,
                str(map(r.get("fault")).get("file"), "fixtures/agentic/llm-faults.json"), patterns, required,
                strings(map(g.get("tool")).get("extra_allowed_actions")), strings(pol.get("forbidden_keys")), text,
                Level.parse(str(au.get("default"), "L1")), Boolean.TRUE.equals(au.get("kill_switch")),
                num(b.get("max_agent_steps"), 0), num(b.get("max_tool_calls"), 0), num(b.get("max_tokens"), 0),
                num(b.get("max_wall_clock_seconds"), 0), num(b.get("max_identical_plans"), 0), advisory);
    }
}
