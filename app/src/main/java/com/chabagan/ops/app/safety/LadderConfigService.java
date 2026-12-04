package com.chabagan.ops.app.safety;

import com.chabagan.ops.app.ingest.PathResolver;
import com.chabagan.ops.core.remediation.Idempotency;
import com.chabagan.ops.core.remediation.LadderConfig;
import com.chabagan.ops.core.remediation.Rung;
import com.chabagan.ops.core.safety.Level;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** config/ladder.yaml as a {@link LadderConfig}, re-read when the file changes. */
@Service
public class LadderConfigService {

    private final ReloadingConfig<LadderConfig> config;
    private final Path file;

    public LadderConfigService(@Value("${ops.ladder.path}") String path) {
        this.file = PathResolver.resolve(path);
        this.config = new ReloadingConfig<>(List.of(file), f -> parse(Yaml.read(f.get(0))), "ladder");
    }

    public LadderConfig current() {
        return config.current();
    }

    public Path file() {
        return file;
    }

    static LadderConfig parse(Map<String, Object> root) {
        List<Rung> rungs = new ArrayList<>();
        for (Object o : Yaml.list(root.get("rungs"), "rungs")) {
            Map<String, Object> m = Yaml.map(o, "rungs[]");
            String id = Yaml.req(m, "id", "rungs[]");
            String where = "rungs[" + id + "]";
            Map<String, Object> w = Yaml.map(m.get("when"), where + ".when");
            Rung.Conditions when = new Rung.Conditions(Yaml.bool(w.get("always"), false),
                    set(w.get("cause_kind"), where), set(w.get("mechanism"), where), set(w.get("scope"), where),
                    w.get("attributed") == null ? null : Yaml.bool(w.get("attributed"), true),
                    w.get("has_previous_value") == null ? null : Yaml.bool(w.get("has_previous_value"), true));
            if (!when.always() && when.causeKinds().isEmpty() && when.mechanisms().isEmpty() && when.scopes().isEmpty()
                    && when.attributed() == null && when.hasPreviousValue() == null) {
                throw new IllegalArgumentException(where + ".when needs at least one condition or always: true");
            }
            String key = m.get("autonomy_key") == null ? id : Yaml.str(m.get("autonomy_key"));
            rungs.add(new Rung(id, Yaml.req(m, "level", where), Yaml.integer(m.get("order"), rungs.size() + 1, where + ".order"),
                    Idempotency.parse(Yaml.req(m, "idempotency", where)), Yaml.bool(m.get("reversible"), false),
                    Yaml.req(m, "reversibility", where), Yaml.req(m, "blast_radius", where),
                    Yaml.str(m.getOrDefault("applies_via", "cluster")), Yaml.bool(m.get("changes_target"), true),
                    Yaml.bool(m.get("terminal"), false), key, Level.parse(Yaml.req(m, "autonomy", where)), when,
                    Yaml.str(m.get("chosen_because")), Yaml.str(m.get("skip_reason"))));
        }
        return new LadderConfig(rungs);
    }

    private static Set<String> set(Object o, String where) {
        return new HashSet<>(Yaml.strings(o, where));
    }
}
