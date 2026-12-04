package com.chabagan.ops.app.incident;

import com.chabagan.ops.app.ingest.PathResolver;
import com.chabagan.ops.core.incident.Permission;
import com.chabagan.ops.core.incident.RoleTable;
import com.chabagan.ops.core.incident.RoleTable.Role;
import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/** Reads the role table from config/roles.yaml (ops.roles.path) and re-reads it when the file changes. */
@Service
public class RolesConfig {

    private static final Logger log = LoggerFactory.getLogger(RolesConfig.class);

    private final Path file;
    private RoleTable current;
    private long loadedModified = -1;
    private long loadedSize = -1;

    public RolesConfig(@Value("${ops.roles.path}") String configuredPath) {
        this.file = PathResolver.resolve(configuredPath);
        try {
            load();
        } catch (IOException | RuntimeException e) {
            throw new IllegalStateException("Cannot load roles configuration " + file + ": " + e.getMessage(), e);
        }
    }

    public synchronized RoleTable current() {
        try {
            if (Files.getLastModifiedTime(file).toMillis() != loadedModified || Files.size(file) != loadedSize) {
                load();
                log.info("Roles configuration reloaded from {}", file);
            }
        } catch (IOException | RuntimeException e) {
            log.error("Roles configuration {} not reloaded, keeping the last good one: {}", file, e.getMessage());
        }
        return current;
    }

    private void load() throws IOException {
        long modified = Files.getLastModifiedTime(file).toMillis();
        long size = Files.size(file);
        current = parse(file);
        loadedModified = modified;
        loadedSize = size;
    }

    @SuppressWarnings("unchecked")
    static RoleTable parse(Path file) throws IOException {
        Object parsed;
        try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            parsed = new Yaml(new SafeConstructor(new LoaderOptions())).load(r);
        }
        if (!(parsed instanceof Map<?, ?> root) || !(root.get("roles") instanceof List<?> list) || list.isEmpty()) {
            throw new IllegalArgumentException("'roles' must be a non-empty list");
        }
        List<Role> roles = new ArrayList<>();
        for (Object o : list) {
            if (!(o instanceof Map<?, ?> m) || !(m.get("id") instanceof String id) || id.isBlank()) {
                throw new IllegalArgumentException("every role needs an 'id'");
            }
            String name = m.get("name") instanceof String n && !n.isBlank() ? n : id;
            Set<Permission> perms = EnumSet.noneOf(Permission.class);
            if (m.get("permissions") instanceof List<?> ps) {
                for (Object p : ps) {
                    try {
                        perms.add(Permission.valueOf(String.valueOf(p).toUpperCase(Locale.ROOT)));
                    } catch (IllegalArgumentException e) {
                        throw new IllegalArgumentException("role " + id + ": unknown permission '" + p + "'");
                    }
                }
            }
            roles.add(new Role(id, name, perms));
        }
        return new RoleTable(roles);
    }
}
