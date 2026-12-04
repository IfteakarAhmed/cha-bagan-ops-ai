package com.chabagan.ops.core.impact;

import com.chabagan.ops.core.attribution.Attribution;
import com.chabagan.ops.core.observe.RequestObservation;
import com.chabagan.ops.core.observe.ServiceInfo;
import com.chabagan.ops.core.slo.Indicator;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Who is affected, measured along the real call direction only: the failing service and the services that call it
 * (a failure travels from callee to caller), never siblings, never what it calls, never services that merely share a
 * namespace or a team. A failure confined to a canary subset or one replica stays that subset or that replica.
 */
public record BlastRadius(
        String scope,
        String basis,
        List<AffectedService> services,
        List<String> instances,
        UserVisible userVisible,
        List<AffectedRoute> routes,
        List<String> healthyRoutes,
        List<NotAffected> notAffected,
        List<String> notes) {

    public static final String SERVICE_WIDE = "SERVICE_WIDE";
    public static final String CANARY_SUBSET = "CANARY_SUBSET";
    public static final String SINGLE_INSTANCE = "SINGLE_INSTANCE";
    public static final String INTERNAL_DEPENDENCY = "INTERNAL_DEPENDENCY";
    public static final String UNATTRIBUTED_OBSERVED = "UNATTRIBUTED_OBSERVED";

    /** {@code role}: origin (where it fails) or caller. {@code limit} narrows the service to a subset or replica. */
    public record AffectedService(String service, String role, int hops, Boolean edgePath, String via, String limit) {
    }

    public record UserVisible(String service, long requests, long errors, double errorRate) {
    }

    public record AffectedRoute(String route, long requests, long errors, double errorRate) {
    }

    public record NotAffected(String service, String reason) {
    }

    /** The replicas of the failing service, when the data lists them. */
    public record Replicas(List<String> pods, Double ready, Double desired) {
    }

    public List<String> serviceIds() {
        return services.stream().map(AffectedService::service).toList();
    }

    public static BlastRadius compute(Attribution a, DependencyGraph graph, List<ServiceInfo> directory,
            List<RequestObservation> userVisibleRows, Set<String> failureOutcomes, Indicator visible, String edgeService,
            Replicas replicas) {
        List<String> notes = new ArrayList<>();
        List<String> origins;
        String scope;
        String basis;
        if (!a.attributed()) {
            origins = a.failingServices() != null && !a.failingServices().isEmpty() ? a.failingServices()
                    : a.symptomService() == null ? List.of() : List.of(a.symptomService());
            scope = UNATTRIBUTED_OBSERVED;
            basis = "no cause was attributed; the radius is where the failing evidence points " + origins
                    + (a.failingServices() == null || a.failingServices().isEmpty()
                            ? " (the service users see failing: no destination evidence names another)" : "");
        } else if (Attribution.CANARY_ROUTE.equals(a.causeKind())) {
            origins = nonEmpty(a.failingServices(), a.symptomService());
            scope = CANARY_SUBSET;
            basis = "failures are confined to the " + (a.object().subset() == null ? "canary" : a.object().subset())
                    + " subset of " + a.object().ref() + "; stable traffic is healthy";
        } else if (Attribution.WORKLOAD_INSTANCE.equals(a.causeKind())) {
            origins = nonEmpty(a.failingServices(), a.object().appliesTo());
            scope = SINGLE_INSTANCE;
            basis = "failures are confined to " + a.object().ref() + ": one replica, not the service";
        } else {
            origins = nonEmpty(a.failingServices(), a.object().appliesTo());
            scope = a.object().userVisible() ? SERVICE_WIDE : INTERNAL_DEPENDENCY;
            basis = a.object().ref() + " configures " + origins + (a.object().userVisible()
                    ? ": the service and the services that call it, along the call path"
                    : ": off the edge request path, an internal dependency; no user-visible callers are assumed");
        }

        Map<String, AffectedService> services = new LinkedHashMap<>();
        List<String> instances = new ArrayList<>();
        for (String origin : origins) {
            Boolean edge = edgeOf(directory, origin);
            String limit = null;
            if (SCOPE_LIMITED.contains(scope)) {
                limit = CANARY_SUBSET.equals(scope)
                        ? "canary subset only; the stable subset serves"
                        : replicaText(a.object().name(), replicas);
            }
            services.putIfAbsent(origin, new AffectedService(origin, "origin", 0, edge, null, limit));
            if (SCOPE_LIMITED.contains(scope)) {
                continue;
            }
            if (!graph.contains(origin)) {
                notes.add(origin + " is not in the dependency graph of the edge path: no caller is assumed");
                continue;
            }
            for (Map.Entry<String, Integer> c : graph.callersOf(origin).entrySet()) {
                services.putIfAbsent(c.getKey(), new AffectedService(c.getKey(), "caller", c.getValue(),
                        edgeOf(directory, c.getKey()), String.join(" -> ", graph.pathFrom(c.getKey(), origin)), null));
            }
        }
        if (SINGLE_INSTANCE.equals(scope)) {
            instances.add(a.object().name());
        }

        List<NotAffected> not = new ArrayList<>();
        String first = origins.isEmpty() ? null : origins.get(0);
        for (ServiceInfo s : directory) {
            if (!services.containsKey(s.id())) {
                not.add(new NotAffected(s.id(), reason(s.id(), first, scope, graph, replicas)));
            }
        }

        Map<String, long[]> byRoute = new LinkedHashMap<>();
        for (RequestObservation r : userVisibleRows) {
            long[] c = byRoute.computeIfAbsent(r.route(), k -> new long[2]);
            c[0]++;
            if (failureOutcomes.contains(r.outcome())) {
                c[1]++;
            }
        }
        List<AffectedRoute> routes = new ArrayList<>();
        List<String> healthy = new ArrayList<>();
        byRoute.forEach((route, c) -> {
            if (c[1] > 0) {
                routes.add(new AffectedRoute(route, c[0], c[1], (double) c[1] / c[0]));
            } else {
                healthy.add(route);
            }
        });
        routes.sort(Comparator.comparingLong(AffectedRoute::errors).reversed());
        UserVisible uv = visible == null ? null : new UserVisible(edgeService, visible.total(), visible.errors(), visible.errorRate());
        return new BlastRadius(scope, basis, List.copyOf(services.values()), List.copyOf(instances), uv, List.copyOf(routes),
                List.copyOf(healthy), List.copyOf(not), List.copyOf(notes));
    }

    private static final Set<String> SCOPE_LIMITED = Set.of(CANARY_SUBSET, SINGLE_INSTANCE);

    private static List<String> nonEmpty(List<String> preferred, String fallback) {
        if (preferred != null && !preferred.isEmpty()) {
            return preferred;
        }
        return fallback == null ? List.of() : List.of(fallback);
    }

    private static Boolean edgeOf(List<ServiceInfo> directory, String id) {
        return directory.stream().filter(s -> s.id().equals(id)).map(ServiceInfo::edgePath).findFirst().orElse(null);
    }

    private static String replicaText(String pod, Replicas r) {
        if (r == null || r.desired() == null) {
            return "one replica (" + pod + ")";
        }
        String ready = r.ready() == null ? "" : String.format(Locale.US, "; %.0f of %.0f ready", r.ready(), r.desired());
        return String.format(Locale.US, "replica %s: 1 of %.0f%s", pod, r.desired(), ready);
    }

    private static String reason(String service, String origin, String scope, DependencyGraph g, Replicas replicas) {
        if (origin == null) {
            return "no failing service was identified";
        }
        if (SINGLE_INSTANCE.equals(scope)) {
            return "the service is up: only the replica named is affected";
        }
        if (CANARY_SUBSET.equals(scope)) {
            return "stable traffic is healthy; only the canary subset fails";
        }
        if (!g.contains(origin)) {
            return "no call path from " + origin + " to it is known: not assumed affected";
        }
        if (!g.contains(service)) {
            return "not on the edge request path: no call path to " + origin + ", so it does not share its failure";
        }
        if (g.calleesOf(origin).containsKey(service)) {
            return "called by " + origin + ", not a caller of it: a failure travels to callers, not to dependencies";
        }
        return "sibling branch: it neither calls nor is called by " + origin;
    }

    /** Services of the radius that users reach: the edge-path ones. */
    public Set<String> userFacing() {
        Set<String> out = new LinkedHashSet<>();
        for (AffectedService s : services) {
            if (Boolean.TRUE.equals(s.edgePath())) {
                out.add(s.service());
            }
        }
        return out;
    }
}
