package com.chabagan.ops.app.remediation;

import com.chabagan.ops.core.remediation.Remediation;
import java.util.List;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * Picks the Remediation adapter by name from configuration ({@code ops.remediation.adapter}). The name is read on every
 * call, so a changed property switches the adapter without touching the code that executes. An unknown name is an error
 * that lists the adapters there are, never a silent fallback.
 */
@Component
public class RemediationSelector {

    private final List<Remediation> adapters;
    private final Environment env;

    public RemediationSelector(List<Remediation> adapters, Environment env) {
        this.adapters = adapters;
        this.env = env;
        current();   // fail at startup on a bad name
    }

    public Remediation current() {
        String name = env.getProperty("ops.remediation.adapter", SimulatedClusterRemediation.NAME).trim();
        return adapters.stream().filter(a -> a.name().equalsIgnoreCase(name)).findFirst().orElseThrow(() ->
                new IllegalStateException("ops.remediation.adapter '" + name + "' is not available; adapters: "
                        + adapters.stream().map(Remediation::name).toList()));
    }
}
