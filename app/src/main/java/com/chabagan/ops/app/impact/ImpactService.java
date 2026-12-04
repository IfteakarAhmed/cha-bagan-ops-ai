package com.chabagan.ops.app.impact;

import com.chabagan.ops.app.slo.IndicatorService;
import com.chabagan.ops.app.slo.SloConfigService;
import com.chabagan.ops.app.store.Actor;
import com.chabagan.ops.app.store.DatasetInfo;
import com.chabagan.ops.core.attribution.Attribution;
import com.chabagan.ops.core.impact.Impact;
import com.chabagan.ops.core.impact.ImpactEngine;
import com.chabagan.ops.core.observe.MetricsQuery;
import com.chabagan.ops.core.slo.SliResult;
import com.chabagan.ops.core.slo.SloConfig;
import org.springframework.stereotype.Service;

/** R3 in the application: the indicator of the failing edge service, then blast radius, retry amplification, severity. */
@Service
public class ImpactService {

    private final ImpactConfigService config;
    private final SloConfigService slo;
    private final IndicatorService indicators;
    private final MetricsQuery metrics;

    public ImpactService(ImpactConfigService config, SloConfigService slo, IndicatorService indicators, MetricsQuery metrics) {
        this.config = config;
        this.slo = slo;
        this.indicators = indicators;
        this.metrics = metrics;
    }

    /** Computes the impact of an attribution over the stored dataset. The indicator is recorded as R1 does. */
    public Impact assess(DatasetInfo d, Attribution a, Actor who) {
        String service = a.symptomService();
        SloConfig sloConfig = slo.current();
        SliResult sli = null;
        if (service != null && sloConfig.services().containsKey(service)) {
            sli = indicators.indicators(d, sloConfig, service, who, IndicatorService.TRIGGER_REQUEST, false).get(0).indicator();
            if (sli != null && "none".equals(sli.primaryPath())) {
                sli = null;
            }
        }
        return new ImpactEngine(config.current(), metrics).assess(d.context(), a, sloConfig, sli, service);
    }
}
