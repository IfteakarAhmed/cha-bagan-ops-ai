package com.chabagan.ops.core;

/**
 * Marker for the pure domain module. Ports, stages, the safety chain and the lifecycle live below this package.
 * Nothing in {@code core} may import Spring, JDBC, HTTP clients, LLM SDKs, telemetry clients, Git or k8s libraries
 * (enforced by the ArchUnit test in the app module).
 */
public final class CoreModule {
    public static final String NAME = "cha-bagan-ops-ai core";

    private CoreModule() {
    }
}
