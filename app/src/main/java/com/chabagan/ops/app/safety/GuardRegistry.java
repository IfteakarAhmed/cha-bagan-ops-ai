package com.chabagan.ops.app.safety;

import com.chabagan.ops.core.safety.Guard;
import com.chabagan.ops.core.safety.SafetyChain;
import java.util.ArrayList;
import java.util.List;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AssignableTypeFilter;
import org.springframework.stereotype.Component;

/**
 * Finds every {@link Guard} in {@code core.safety.guard} and builds the chain in the order of {@code safety.chain}.
 * A new guard is a new class in that package plus its name in the config: no existing guard and no registry code is
 * edited. The chain is rebuilt when the configured order changes.
 */
@Component
public class GuardRegistry {

    static final String PACKAGE = "com.chabagan.ops.core.safety.guard";

    private final SafetyConfigService config;
    private final List<Guard> available;
    private List<String> builtFor;
    private SafetyChain chain;

    public GuardRegistry(SafetyConfigService config) {
        this.config = config;
        this.available = discover();
        chain();   // fail at startup if the configured chain and the guard classes disagree
    }

    public synchronized SafetyChain chain() {
        List<String> order = config.current().chain();
        if (chain == null || !order.equals(builtFor)) {
            chain = SafetyChain.of(available, order);
            builtFor = List.copyOf(order);
        }
        return chain;
    }

    static List<Guard> discover() {
        ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AssignableTypeFilter(Guard.class));
        List<Guard> out = new ArrayList<>();
        for (BeanDefinition d : scanner.findCandidateComponents(PACKAGE)) {
            try {
                out.add((Guard) Class.forName(d.getBeanClassName()).getDeclaredConstructor().newInstance());
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("guard " + d.getBeanClassName() + " needs a public no-argument constructor", e);
            }
        }
        return out;
    }
}
