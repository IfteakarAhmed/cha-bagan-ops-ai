package com.chabagan.ops.app.remediation.git;

/** Where the adapter reads its configuration from (re-read when the file changes; a test supplies a fixed value). */
public interface GitOpsConfigSource {
    GitOpsConfig current();
}
