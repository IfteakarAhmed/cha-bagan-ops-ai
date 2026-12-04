package com.chabagan.ops.core.remediation;

import java.util.Map;

/** What the cluster holds for one object: its version (counts every change) and its fields. */
public record ObjectState(String objectRef, long version, Map<String, String> fields) {
}
