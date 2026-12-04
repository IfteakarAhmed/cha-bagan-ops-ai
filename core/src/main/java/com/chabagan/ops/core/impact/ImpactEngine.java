package com.chabagan.ops.core.impact;

import com.chabagan.ops.core.attribution.Attribution;
import com.chabagan.ops.core.attribution.Signals;
import com.chabagan.ops.core.observe.MetricsQuery;
import com.chabagan.ops.core.observe.RequestObservation;
import com.chabagan.ops.core.observe.ScenarioContext;
import com.chabagan.ops.core.slo.Exclusion;
import com.chabagan.ops.core.slo.ExclusionFactory;
import com.chabagan.ops.core.slo.SliResult;
import com.chabagan.ops.core.slo.SloConfig;
import com.chabagan.ops.core.slo.SloConfig.ServiceSlo;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** R3: reads the stored dataset through the metrics port, always scoped to the dataset id. Pure given its inputs. */
public final class ImpactEngine {

    private final ImpactConfig cfg;
    private final MetricsQuery metrics;

    public ImpactEngine(ImpactConfig cfg, MetricsQuery metrics) {
        this.cfg = cfg;
        this.metrics = metrics;
    }

    /**
     * @param sli the indicator of {@code service} (null when the service has no SLO: no burn, said in the reason)
     * @param slo the SLO configuration whose exclusions define what is user-visible
     */
    public Impact assess(ScenarioContext ctx, Attribution a, SloConfig slo, SliResult sli, String service) {
        String id = ctx.datasetId();
        ServiceSlo serviceSlo = slo.services().get(service);
        Set<String> failure = serviceSlo == null ? Set.of("error") : serviceSlo.failureOutcomes();
        List<RequestObservation> rows = metrics.requests(id, null, null, Integer.MAX_VALUE, 0).stream()
                .filter(r -> service != null && service.equals(r.service())).toList();
        List<Exclusion> enabled = slo.exclusions().stream().filter(SloConfig.ExclusionRule::enabled)
                .map(ExclusionFactory::create).toList();
        List<RequestObservation> visibleRows = rows.stream().filter(r -> enabled.stream().noneMatch(e -> e.matches(r))).toList();

        DependencyGraph graph = DependencyGraph.fromEdgePath(ctx.edgePath());
        BlastRadius.Replicas replicas = replicas(ctx, id, a);
        BlastRadius radius = BlastRadius.compute(a, graph, ctx.services(), visibleRows, failure,
                sli == null ? null : sli.userVisible(), service, replicas);
        RetryAmplification retry = RetryAmplification.compute(id, cfg.retry(), metrics, sli, rows, failure);
        Severity severity = SeverityPolicy.decide(a, sli, radius, cfg.severity());

        Impact.ErrorRates rates = null;
        if (sli != null && sli.userVisible() != null) {
            var primary = "requests".equals(sli.primaryPath()) ? sli.requests() : sli.metrics();
            rates = new Impact.ErrorRates(primary.raw(), sli.userVisible(), sli.primaryPath(),
                    "internal = every attempt before any exclusion; user-visible = what the error budget is charged on");
        }
        return new Impact(service, rates, retry, radius, severity);
    }

    @SuppressWarnings("unchecked")
    private BlastRadius.Replicas replicas(ScenarioContext ctx, String id, Attribution a) {
        var rc = cfg.replicas();
        if (rc == null || !Attribution.WORKLOAD_INSTANCE.equals(a.causeKind()) || a.object() == null
                || a.object().appliesTo() == null) {
            return null;
        }
        String service = a.object().appliesTo();
        List<String> pods = new ArrayList<>();
        Object listed = ctx.facts() == null ? null : ctx.facts().get(rc.contextKey());
        if (listed instanceof Map<?, ?> m && m.get(service) instanceof List<?> l) {
            l.forEach(p -> pods.add(String.valueOf(p)));
        }
        return new BlastRadius.Replicas(pods, gauge(id, rc.ready(), rc.label(), service), gauge(id, rc.desired(), rc.label(), service));
    }

    private Double gauge(String id, String name, String label, String value) {
        if (name == null) {
            return null;
        }
        return Signals.totals(metrics.samples(id, name, null, null, Integer.MAX_VALUE, 0)).stream()
                .filter(t -> value.equals(t.labels().get(label))).map(Signals.SeriesTotal::value).findFirst().orElse(null);
    }
}
