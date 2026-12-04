package com.chabagan.ops.app.health;

import com.chabagan.ops.app.store.StoreHealth;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Labels reads while execution is refused: {@code X-Ops-Mode: read-only-analysis}. The UI shows the banner from it; a
 * script can see that what it reads is analysis only. Probes at most once a second.
 */
@Component
public class ReadOnlyModeFilter extends OncePerRequestFilter {

    public static final String HEADER = "X-Ops-Mode";
    public static final String VALUE = "read-only-analysis";

    private final StoreHealth health;

    public ReadOnlyModeFilter(StoreHealth health) {
        this.health = health;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !"GET".equals(request.getMethod()) || request.getRequestURI().startsWith("/healthz")
                || request.getRequestURI().startsWith("/readyz");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (!health.cached().executionAllowed()) {
            response.setHeader(HEADER, VALUE);
        }
        chain.doFilter(request, response);
    }
}
