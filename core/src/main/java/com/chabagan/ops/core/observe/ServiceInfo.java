package com.chabagan.ops.core.observe;

/**
 * A service from the directory. A service seen in telemetry but missing from the directory is reported with
 * {@code known == false} and no owner or edge-path claim; it is never mapped to a similar name.
 */
public record ServiceInfo(String id, String name, String owner, Boolean edgePath, boolean known) {
}
