package com.chabagan.ops.core.observe;

import java.time.Instant;
import java.util.List;

public interface LogQuery {
    List<LogLine> logs(String datasetId, String service, Instant from, Instant to, int limit, int offset);
}
