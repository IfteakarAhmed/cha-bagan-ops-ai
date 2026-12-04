package com.chabagan.ops.app.safety;

import com.chabagan.ops.app.ingest.PathResolver;
import com.chabagan.ops.core.verify.VerificationPolicy;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** config/verification.yaml as a {@link VerificationPolicy}; re-read when the file changes. */
@Service
public class VerificationConfigService {

    private final ReloadingConfig<VerificationPolicy> config;

    public VerificationConfigService(@Value("${ops.verification.path:config/verification.yaml}") String path) {
        this.config = new ReloadingConfig<>(List.of(PathResolver.resolve(path)), f -> parse(Yaml.read(f.get(0))), "verification");
    }

    public VerificationPolicy current() {
        return config.current();
    }

    static VerificationPolicy parse(Map<String, Object> root) {
        Map<String, Object> v = Yaml.map(root.get("verification"), "verification");
        double below = Double.parseDouble(Yaml.req(v, "recovered_burn_below", "verification"));
        if (below <= 0) {
            throw new IllegalArgumentException("verification.recovered_burn_below must be positive");
        }
        Map<String, Object> sim = Yaml.map(v.get("simulated"), "verification.simulated");
        Map<String, Double> residual = new LinkedHashMap<>();
        Yaml.map(sim.get("actions"), "verification.simulated.actions").forEach((action, o) -> residual.put(action,
                Double.parseDouble(Yaml.req(Yaml.map(o, action), "residual_error_rate", "verification.simulated.actions." + action))));
        return new VerificationPolicy(below, Yaml.integer(v.get("min_post_action_seconds"), 30, "min_post_action_seconds"),
                Yaml.str(v.get("attempt_context_key")), Yaml.integer(v.get("escalate_after_failed_verifications"), 1,
                        "escalate_after_failed_verifications"), Yaml.bool(sim.get("enabled"), false), Yaml.bool(sim.get("requires_cause_removed"), true), residual);
    }
}
