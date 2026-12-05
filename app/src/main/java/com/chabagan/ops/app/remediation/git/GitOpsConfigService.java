package com.chabagan.ops.app.remediation.git;

import com.chabagan.ops.app.ingest.PathResolver;
import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/**
 * config/gitops.yaml, re-read when the file changes (a broken edit keeps the last good value; a broken file at startup
 * fails startup). {@code ops.remediation.git.root} overrides {@code gitops.root} (tests, another disk).
 */
@Service
public class GitOpsConfigService implements GitOpsConfigSource {

    private static final Logger log = LoggerFactory.getLogger(GitOpsConfigService.class);

    private final Path file;
    private final String rootOverride;
    private GitOpsConfig current;
    private String stamp;

    public GitOpsConfigService(@Value("${ops.gitops.path:config/gitops.yaml}") String path,
            @Value("${ops.remediation.git.root:}") String rootOverride) {
        this.file = PathResolver.resolve(path);
        this.rootOverride = rootOverride == null ? "" : rootOverride.trim();
        try {
            this.current = load();
            this.stamp = stamp();
        } catch (IOException | RuntimeException e) {
            throw new IllegalStateException("Cannot load gitops configuration " + file + ": " + e.getMessage(), e);
        }
    }

    @Override
    public synchronized GitOpsConfig current() {
        try {
            String now = stamp();
            if (!now.equals(stamp)) {
                current = load();
                stamp = now;
                log.info("Configuration reloaded from {}", file);
            }
        } catch (IOException | RuntimeException e) {
            log.error("Configuration {} not reloaded, keeping the last good one: {}", file, e.getMessage());
        }
        return current;
    }

    @SuppressWarnings("unchecked")
    private GitOpsConfig load() throws IOException {
        Map<String, Object> root;
        try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            Object parsed = new org.yaml.snakeyaml.Yaml(new SafeConstructor(new LoaderOptions())).load(r);
            root = parsed instanceof Map<?, ?> m ? (Map<String, Object>) m : new LinkedHashMap<>();
        }
        GitOpsConfig c = GitOpsConfig.parse(root);
        Path project = projectRoot();
        String base = rootOverride.isEmpty() ? c.root() : rootOverride;
        Path resolved = Path.of(base).isAbsolute() ? Path.of(base) : project.resolve(base);
        return new GitOpsConfig(resolved.toString(), c.trunk(), c.botName(), c.botEmail(), c.branchTemplate(), c.undoBranchTemplate(),
                c.gitTimeoutSeconds(), c.ci(), c.sync());
    }

    /** The folder that holds config/: a relative root is anchored there, so it does not matter which module Maven runs in. */
    private Path projectRoot() {
        Path parent = file.toAbsolutePath().getParent();
        return parent != null && parent.getParent() != null ? parent.getParent() : Path.of("").toAbsolutePath();
    }

    private String stamp() throws IOException {
        return Files.getLastModifiedTime(file).toMillis() + ":" + Files.size(file);
    }
}
