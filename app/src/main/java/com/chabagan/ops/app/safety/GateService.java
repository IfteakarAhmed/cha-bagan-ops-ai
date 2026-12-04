package com.chabagan.ops.app.safety;

import com.chabagan.ops.app.api.RoleGuard;
import com.chabagan.ops.app.slo.SloConfigService;
import com.chabagan.ops.app.store.DatasetInfo;
import com.chabagan.ops.app.store.IncidentRepository;
import com.chabagan.ops.app.store.EventLog;
import com.chabagan.ops.core.incident.EventTypes;
import com.chabagan.ops.core.incident.Permission;
import com.chabagan.ops.core.observe.Clock;
import com.chabagan.ops.core.remediation.LadderFacts;
import com.chabagan.ops.core.remediation.LadderPolicy;
import com.chabagan.ops.core.remediation.ProposedAction;
import com.chabagan.ops.core.safety.Controller;
import com.chabagan.ops.core.safety.Decision;
import com.chabagan.ops.core.safety.GateContext;
import com.chabagan.ops.core.safety.SafetyConfig;
import com.chabagan.ops.core.safety.SyncWindow;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Service;

/**
 * The safety gate for the application: it gathers the facts the guards read (cause, changes, controllers, windows,
 * blast radius, counts), runs the chain and gives back the decision. It holds no rule: rules are the guards and their
 * configuration. Also builds the ladder policy from the configuration.
 */
@Service
public class GateService {

    private final CauseReader causes;
    private final FlapPredictor flap;
    private final GuardRegistry guards;
    private final SafetyConfigService safety;
    private final LadderConfigService ladder;
    private final SloConfigService slo;
    private final IncidentRepository incidents;
    private final EventLog events;
    private final RoleGuard roles;
    private final Clock clock;
    private final ObjectMapper mapper;
    private final com.chabagan.ops.core.safety.AutonomyOverrides overrides;

    GateService(CauseReader causes, FlapPredictor flap, GuardRegistry guards, SafetyConfigService safety,
            LadderConfigService ladder, SloConfigService slo, IncidentRepository incidents, EventLog events,
            RoleGuard roles, Clock clock, ObjectMapper mapper,
            com.chabagan.ops.core.safety.AutonomyOverrides overrides) {
        this.overrides = overrides;
        this.causes = causes;
        this.flap = flap;
        this.guards = guards;
        this.safety = safety;
        this.ladder = ladder;
        this.slo = slo;
        this.incidents = incidents;
        this.events = events;
        this.roles = roles;
        this.clock = clock;
        this.mapper = mapper;
    }

    /** What the ladder policy reads for this incident, and the cause behind it. Empty when nothing is attributed yet. */
    public record Basis(CauseView cause, LadderFacts facts) {
    }

    public LadderPolicy policy() {
        Map<String, com.chabagan.ops.core.safety.Level> perAction = safety.current().agent().perAction();
        return new LadderPolicy(ladder.current(), perAction);
    }

    public Optional<Basis> basis(String incidentId, DatasetInfo d) {
        Optional<CauseView> cause = causes.read(incidentId, d);
        if (cause.isEmpty()) {
            return Optional.empty();
        }
        CauseView c = cause.get();
        JsonNode radius = incidents.find(incidentId).map(i -> parse(i.blastRadius())).orElse(null);
        String scope = radius == null || radius.path("scope").isMissingNode() ? null : radius.path("scope").asText();
        List<String> services = new ArrayList<>();
        if (radius != null) {
            radius.path("services").forEach(s -> services.add(s.path("service").asText()));
        }
        LadderFacts facts = new LadderFacts(c.attributed(), c.causeKind(), c.mechanism(), c.objectRef(), c.field(),
                c.hasPreviousValue(), scope, services, c.symptomService());
        return Optional.of(new Basis(c, facts));
    }

    /**
     * Runs the chain for one action. {@code approvedBy} is the person whose approval is on record for this exact
     * action (null if none); {@code identicalPlans} how many times this action on this target was already planned.
     */
    public Decision evaluate(String incidentId, DatasetInfo d, Basis basis, ProposedAction action, String key,
            String approvedBy, int identicalPlans) {
        return guards.chain().run(context(incidentId, d, basis, action, key, approvedBy, identicalPlans, Long.MAX_VALUE));
    }

    /**
     * The chain again at execution time, from the worker. The per-hour budget counts requests, so the request being
     * executed must not count against itself: only requests recorded before {@code requestEventId} are counted.
     */
    public Decision evaluateAtExecution(String incidentId, DatasetInfo d, Basis basis, ProposedAction action, String key,
            String approvedBy, long requestEventId) {
        return guards.chain().run(context(incidentId, d, basis, action, key, approvedBy, 0, requestEventId));
    }

    GateContext context(String incidentId, DatasetInfo d, Basis basis, ProposedAction action, String key, String approvedBy,
            int identicalPlans) {
        return context(incidentId, d, basis, action, key, approvedBy, identicalPlans, Long.MAX_VALUE);
    }

    GateContext context(String incidentId, DatasetInfo d, Basis basis, ProposedAction action, String key, String approvedBy,
            int identicalPlans, long beforeEventId) {
        SafetyConfig base = safety.current();
        // A person's kill switch and per-incident level (recorded events) sit on top of the file.
        SafetyConfig cfg = new SafetyConfig(base.chain(), base.humanRecency(), base.emergency(), base.gitops(),
                base.blastRadius(), overrides.apply(base.agent(), incidentId));
        var ctx = d.context();
        Set<String> humans = new LinkedHashSet<>();
        if (ctx.facts().get(cfg.humanRecency().principalsContextKey()) instanceof List<?> l) {
            l.forEach(x -> humans.add(String.valueOf(x)));
        }
        List<Controller> controllers = controllers(ctx.facts().get(cfg.gitops().controllersContextKey()));
        List<SyncWindow> windows = windows(ctx.facts().get(cfg.gitops().syncWindowsContextKey()));
        List<com.chabagan.ops.core.safety.ChangeFact> changes = action.target() != null
                && action.target().equals(basis.cause().objectRef()) ? basis.cause().changes() : List.of();
        Map<String, Object> evidence = Map.of();
        Map<String, Object> predicted = Map.of();
        Controller owner = controllers.stream().filter(k -> k.selfHeal() && changes.stream().anyMatch(k::owns)).findFirst().orElse(null);
        if (owner != null) {
            evidence = flap.evidence(d, owner, cfg);
            predicted = flap.predict(d, basis.cause(), owner, changes, cfg, slo.current());
        }
        // Requests, not executions: with a queue, a burst of accepted requests would all pass before the first one ran.
        int lastHour = events.countRequestsSince(EventTypes.ACTION_REQUESTED, clock.now().minus(Duration.ofHours(1)), beforeEventId);
        return GateContext.builder(action, clock.now(), cfg).incident(incidentId).changes(changes).humans(humans)
                .emergencyPattern(ctx.declaredEmergencyPattern()).controllers(controllers).windows(windows)
                .gitopsEvidence(evidence).flap(predicted).blast(basis.facts().scope(), basis.facts().services())
                .identicalPlans(identicalPlans).actionsLastHour(lastHour).approved(approvedBy).key(key)
                .approverRoles(roles.table().holders(Permission.APPROVE)).build();
    }

    public SafetyConfig config() {
        return safety.current();
    }

    @SuppressWarnings("unchecked")
    private static List<Controller> controllers(Object raw) {
        List<Controller> out = new ArrayList<>();
        if (raw instanceof List<?> l) {
            for (Object o : l) {
                if (o instanceof Map<?, ?> m) {
                    Map<String, Object> x = (Map<String, Object>) m;
                    List<Integer> backoff = new ArrayList<>();
                    if (x.get("self_heal_backoff_seconds") instanceof List<?> b) {
                        b.forEach(v -> backoff.add(((Number) v).intValue()));
                    }
                    out.add(new Controller(str(x.get("name")), str(x.get("app")), str(x.get("path")),
                            Boolean.TRUE.equals(x.get("auto_sync")), Boolean.TRUE.equals(x.get("self_heal")),
                            x.get("revert_within_seconds") instanceof Number n ? n.intValue() : null, backoff));
                }
            }
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private static List<SyncWindow> windows(Object raw) {
        List<SyncWindow> out = new ArrayList<>();
        if (raw instanceof List<?> l) {
            for (Object o : l) {
                if (o instanceof Map<?, ?> m) {
                    Map<String, Object> x = (Map<String, Object>) m;
                    List<String> apps = new ArrayList<>();
                    if (x.get("applications") instanceof List<?> a) {
                        a.forEach(v -> apps.add(String.valueOf(v)));
                    }
                    out.add(new SyncWindow(str(x.get("controller")), str(x.get("kind")), str(x.get("schedule")),
                            str(x.get("duration")), apps, Boolean.TRUE.equals(x.get("manual_sync")), str(x.get("timezone")),
                            x.get("active_at_end") instanceof Boolean b ? b : null));
                }
            }
        }
        return out;
    }

    private static String str(Object o) {
        return o == null ? null : o.toString();
    }

    private JsonNode parse(String json) {
        try {
            return json == null ? null : mapper.readTree(json);
        } catch (java.io.IOException e) {
            return null;
        }
    }
}
