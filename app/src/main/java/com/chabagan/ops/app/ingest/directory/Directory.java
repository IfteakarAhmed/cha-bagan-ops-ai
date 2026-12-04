package com.chabagan.ops.app.ingest.directory;

import com.chabagan.ops.core.observe.ServiceInfo;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Known services and mesh objects. Lookups are exact: {@code fx-rates-service} is not {@code fx-rates-cache}.
 * {@code fingerprint} identifies the content, so a replay can tell that the directory changed.
 */
public record Directory(List<ServiceInfo> services, List<DirObject> objects, String fingerprint) {

    public record DirObject(String kind, String name, String repository, String path) {
    }

    public static Directory of(List<ServiceInfo> services, List<DirObject> objects) {
        String canon = services.stream()
                .map(s -> String.join("|", s.id(), String.valueOf(s.name()), String.valueOf(s.owner()),
                        String.valueOf(s.edgePath())))
                .sorted().collect(Collectors.joining("\n"))
                + "\n--\n"
                + objects.stream().map(o -> String.join("|", o.kind(), o.name(), o.repository(), o.path()))
                        .sorted().collect(Collectors.joining("\n"));
        return new Directory(List.copyOf(services), List.copyOf(objects), sha256(canon));
    }

    public Directory withServices(List<ServiceInfo> replacement) {
        return of(replacement, objects);
    }

    public boolean knowsService(String id) {
        return id != null && services.stream().anyMatch(s -> s.id().equals(id));
    }

    /**
     * Known when repository + path name a listed object and, where the caller states a kind and name, those match.
     * Null kind/name means "not stated".
     */
    public boolean knowsObject(String repository, String path, String kind, String name) {
        return objects.stream().anyMatch(o -> o.path().equals(path)
                && (repository == null || o.repository().equals(repository))
                && (kind == null || o.kind().equals(kind))
                && (name == null || o.name().equals(name)));
    }

    /** True when any listed object lives at this repository path. */
    public boolean knowsPath(String path) {
        return path != null && objects.stream().anyMatch(o -> o.path().equals(path));
    }

    public Set<String> serviceIds() {
        return services.stream().map(ServiceInfo::id).collect(Collectors.toSet());
    }

    static String sha256(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
