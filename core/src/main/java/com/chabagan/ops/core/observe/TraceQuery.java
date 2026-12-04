package com.chabagan.ops.core.observe;

import java.util.List;

public interface TraceQuery {
    List<TraceSpan> spans(String datasetId, String traceId, String service, int limit, int offset);
}
