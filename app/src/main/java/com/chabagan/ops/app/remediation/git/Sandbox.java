package com.chabagan.ops.app.remediation.git;

import com.chabagan.ops.core.observe.ConfigRevision;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The managed-config sandbox: one REAL local git repository per loaded dataset, derived from the dataset's own
 * configuration revisions (never typed in). Layout under the configured root:
 *
 * <pre>
 * &lt;root&gt;/&lt;dataset&gt;/.managed-config.json   marker + seed fingerprint + fixture-commit to git-hash map
 * &lt;root&gt;/&lt;dataset&gt;/origin.git/            the bare "remote"; its trunk branch is what the GitOps controller deploys
 * &lt;root&gt;/&lt;dataset&gt;/work/                  the adapter's working clone (branches, reverts, merges happen here)
 * &lt;root&gt;/&lt;dataset&gt;/deployed/pointer.json  what the simulated GitOps controller has applied
 * </pre>
 *
 * Each recorded change becomes a real commit (author, message and time of the revision; one commit per fixture commit id
 * even when it changes several files) carrying the trailer {@code Fixture-Commit: <id>} and the lightweight tag
 * {@code fx/<id>}. A git hash cannot be chosen, so the fixture's commit id is a NAME for the real hash: change events
 * keep naming the fixture id, and {@link #resolveChange} maps it to the commit that exists in this repository.
 */
final class Sandbox {

    private static final Logger log = LoggerFactory.getLogger(Sandbox.class);
    private static final ObjectMapper JSON = new ObjectMapper();
    static final String MARKER = ".managed-config.json";

    /** What the simulated GitOps controller has applied. */
    record Pointer(String commit, String previous, String syncedAt, String source, String pullRequest) {
    }

    private final Path root;
    private final String trunk;
    private final int timeoutSeconds;
    private final Git.Identity seedBot;

    Sandbox(GitOpsConfig cfg) {
        this.root = Path.of(cfg.root());
        this.trunk = cfg.trunk();
        this.timeoutSeconds = cfg.gitTimeoutSeconds();
        this.seedBot = new Git.Identity(cfg.botName(), cfg.botEmail(), Instant.EPOCH);
    }

    // ------------------------------------------------------------------------------------------------ layout

    String trunk() {
        return trunk;
    }

    Path dir(String dataset) {
        return root.resolve(safe(dataset));
    }

    Git work(String dataset) {
        return new Git(dir(dataset).resolve("work"), timeoutSeconds);
    }

    Git origin(String dataset) {
        return new Git(dir(dataset).resolve("origin.git"), timeoutSeconds);
    }

    Path pointerFile(String dataset) {
        return dir(dataset).resolve("deployed").resolve("pointer.json");
    }

    Path pausedFile(String dataset) {
        return dir(dataset).resolve("deployed").resolve(".paused");
    }

    private static String safe(String dataset) {
        String s = dataset.replaceAll("[^A-Za-z0-9._-]", "_");
        return s.isEmpty() || s.startsWith(".") ? "_" + s : s;
    }

    // ------------------------------------------------------------------------------------------------ seeding

    /** Creates the repository from the revisions if it does not exist or was made from different revisions. */
    void ensureSeeded(String dataset, List<ConfigRevision> revisions) {
        Path dir = dir(dataset);
        String fingerprint = fingerprint(revisions);
        Path marker = dir.resolve(MARKER);
        if (Files.exists(marker)) {
            if (fingerprint.equals(readMarker(marker).get("fingerprint"))) {
                return;
            }
            delete(dir);                           // made from other data (another seed, another reading): start again
        } else if (Files.exists(dir)) {
            throw new IllegalStateException(dir + " exists and is not a managed-config dataset folder; refusing to touch it");
        }
        try {
            Files.createDirectories(dir);
            writeMarker(marker, dataset, null, Map.of());
            Map<String, String> hashes = seed(dataset, revisions);
            writeMarker(marker, dataset, fingerprint, hashes);
        } catch (IOException e) {
            throw new UncheckedIOException("could not create the sandbox repository for " + dataset, e);
        }
    }

    private Map<String, String> seed(String dataset, List<ConfigRevision> revisions) throws IOException {
        Path dir = dir(dataset);
        Path originDir = dir.resolve("origin.git");
        Files.createDirectories(originDir);
        new Git(originDir, timeoutSeconds).run("init", "--bare", "--initial-branch=" + trunk);
        new Git(dir, timeoutSeconds).run("clone", "--quiet", originDir.toString(), "work");
        Git w = work(dataset);
        w.run("checkout", "--quiet", "-B", trunk);

        List<ConfigRevision> sorted = new ArrayList<>(revisions);
        sorted.sort(Comparator.comparing(ConfigRevision::committedAt).thenComparing(ConfigRevision::id));

        // The state before the first recorded change: each field's previous value as its first revision saw it.
        Map<String, Obj> state = new LinkedHashMap<>();
        Map<String, Boolean> seen = new LinkedHashMap<>();
        for (ConfigRevision r : sorted) {
            Optional<String> path = safePath(r.path());
            if (path.isEmpty() || r.field() == null) {
                continue;
            }
            Obj o = state.computeIfAbsent(path.get(), k -> new Obj(r));
            if (seen.putIfAbsent(path.get() + "\0" + r.field(), true) == null && r.previousValue() != null) {
                o.fields.put(r.field(), r.previousValue());
            }
        }
        Instant first = sorted.isEmpty() ? Instant.EPOCH.plusSeconds(86400) : sorted.get(0).committedAt().minusSeconds(60);
        for (Map.Entry<String, Obj> e : state.entrySet()) {
            if (!e.getValue().fields.isEmpty()) {
                write(w, e.getKey(), e.getValue());
            }
        }
        w.run("add", "-A");
        w.run(id(seedBot.name(), seedBot.email(), first), "commit", "--quiet", "--allow-empty", "-m",
                "seed: configuration before the first recorded change", "-m",
                "Derived from the dataset's configuration revisions (previous values); nothing is typed in.");

        // One commit per fixture commit id, in time order.
        Map<String, List<ConfigRevision>> commits = new LinkedHashMap<>();
        for (ConfigRevision r : sorted) {
            commits.computeIfAbsent(r.commitSha() != null && !r.commitSha().isBlank() ? r.commitSha() : "rev-" + r.id(),
                    k -> new ArrayList<>()).add(r);
        }
        Map<String, String> hashes = new LinkedHashMap<>();
        for (Map.Entry<String, List<ConfigRevision>> c : commits.entrySet()) {
            ConfigRevision head = c.getValue().get(0);
            for (ConfigRevision r : c.getValue()) {
                Optional<String> path = safePath(r.path());
                if (path.isEmpty() || r.field() == null) {
                    log.warn("revision {} has no usable path or field; it is not part of the sandbox repository", r.id());
                    continue;
                }
                Obj o = state.computeIfAbsent(path.get(), k -> new Obj(r));
                if (r.currentValue() == null) {
                    o.fields.remove(r.field());
                } else {
                    o.fields.put(r.field(), r.currentValue());
                }
                write(w, path.get(), o);
            }
            w.run("add", "-A");
            String ids = String.join(", ", c.getValue().stream().map(ConfigRevision::id).toList());
            String subject = firstLine(head.message(), "change " + c.getKey());
            String body = (head.message() == null ? "" : stripControl(head.message()) + "\n\n")
                    + "Fixture-Commit: " + c.getKey() + "\nChange-Records: " + ids + "\nOriginal-Author: " + stripControl(String.valueOf(head.author()))
                    + "\nOriginal-Committed-At: " + head.committedAt();
            Instant at = head.committedAt();
            w.run(id(authorName(head.author()), authorEmail(head.author()), at), "commit", "--quiet", "--allow-empty", "-m", subject, "-m", body);
            String hash = w.line("rev-parse", "HEAD");
            hashes.put(c.getKey(), hash);
            w.run("tag", "-f", tagName(c.getKey()), hash);
        }
        w.run("push", "--quiet", "origin", trunk);
        w.run("push", "--quiet", "origin", "--tags");
        Files.createDirectories(pointerFile(dataset).getParent());
        writePointer(dataset, new Pointer(w.line("rev-parse", "HEAD"), null, first.toString(), "seed: the controller is in sync with the trunk", null));
        return hashes;
    }

    private static final class Obj {
        final String repository;
        final String kind;
        final String name;
        final Map<String, String> fields = new TreeMap<>();

        Obj(ConfigRevision r) {
            this.repository = r.repository();
            String p = r.path();
            String base = p.substring(p.lastIndexOf('/') + 1).replaceAll("\\.ya?ml$", "");
            this.kind = r.objectKind() != null && !r.objectKind().isBlank() ? r.objectKind() : "Config";
            this.name = r.objectName() != null && !r.objectName().isBlank() ? r.objectName() : base;
        }
    }

    private void write(Git w, String path, Obj o) throws IOException {
        Path file = w.dir().resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, ConfigFile.render(new ConfigFile.Doc(o.repository, o.kind, o.name, o.fields)), StandardCharsets.UTF_8);
    }

    /** A path from the data is untrusted: it must stay inside the repository and cannot touch .git. */
    static Optional<String> safePath(String p) {
        if (p == null || p.isBlank() || p.contains("\\") || p.contains("\0")) {
            return Optional.empty();
        }
        Path n = Path.of(p).normalize();
        if (n.isAbsolute() || n.startsWith("..") || n.getNameCount() == 0) {
            return Optional.empty();
        }
        for (Path part : n) {
            if (part.toString().equals(".git") || part.toString().startsWith(".")) {
                return Optional.empty();
            }
        }
        String s = n.toString();
        return Optional.of(s.endsWith(".yaml") || s.endsWith(".yml") ? s : s + ".yaml");
    }

    // ------------------------------------------------------------------------------------------------ reading

    Optional<String> resolveChange(String dataset, String ref) {
        if (ref == null || ref.isBlank()) {
            return Optional.empty();
        }
        Git w = work(dataset);
        try {
            return Optional.of(w.line("rev-parse", "--verify", "--quiet", "refs/tags/" + tagName(ref) + "^{commit}"));
        } catch (Git.Failure notATag) {
            if (ref.matches("[0-9a-fA-F]{7,40}")) {
                try {
                    return Optional.of(w.line("rev-parse", "--verify", "--quiet", ref + "^{commit}"));
                } catch (Git.Failure unknown) {
                    return Optional.empty();
                }
            }
            return Optional.empty();
        }
    }

    String trunkHead(String dataset) {
        return origin(dataset).line("rev-parse", "refs/heads/" + trunk);
    }

    /** The object {@code Kind/name} as the commit holds it. */
    Optional<ConfigFile.Doc> readObject(String dataset, String commit, String objectRef) {
        return findObject(dataset, commit, objectRef).map(Found::doc);
    }

    record Found(String path, ConfigFile.Doc doc) {
    }

    Optional<Found> findObject(String dataset, String commit, String objectRef) {
        Git w = work(dataset);
        for (String path : w.run("ls-tree", "-r", "--name-only", commit).split("\\R")) {
            if (path.endsWith(".yaml") || path.endsWith(".yml")) {
                try {
                    ConfigFile.Doc d = ConfigFile.parse(w.run("show", commit + ":" + path));
                    if (d.objectRef().equals(objectRef)) {
                        return Optional.of(new Found(path, d));
                    }
                } catch (IllegalArgumentException notOurs) {
                    // a file that is not in the managed format cannot be the object
                }
            }
        }
        return Optional.empty();
    }

    /** The working tree (whatever is checked out) as the object's file holds it. */
    Optional<ConfigFile.Doc> readObjectInWorkTree(String dataset, String objectRef) {
        Path wd = work(dataset).dir();
        try (Stream<Path> files = Files.walk(wd)) {
            for (Path f : (Iterable<Path>) files.filter(p -> !p.startsWith(wd.resolve(".git")) && p.toString().matches(".*\\.ya?ml"))::iterator) {
                try {
                    ConfigFile.Doc d = ConfigFile.parse(Files.readString(f));
                    if (d.objectRef().equals(objectRef)) {
                        return Optional.of(d);
                    }
                } catch (IllegalArgumentException | IOException ignored) {
                    // not in the managed format
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return Optional.empty();
    }

    boolean sameTree(String dataset, String a, String b) {
        Git w = work(dataset);
        return w.line("rev-parse", a + "^{tree}").equals(w.line("rev-parse", b + "^{tree}"));
    }

    long count(String dataset, String commit) {
        return Long.parseLong(work(dataset).line("rev-list", "--count", commit));
    }

    // ------------------------------------------------------------------------------------------------ pointer

    Pointer pointer(String dataset) {
        try {
            Map<String, Object> m = JSON.readValue(Files.readString(pointerFile(dataset)), new TypeReference<LinkedHashMap<String, Object>>() {
            });
            return new Pointer((String) m.get("commit"), (String) m.get("previous"), (String) m.get("synced_at"), (String) m.get("source"),
                    (String) m.get("pull_request"));
        } catch (IOException e) {
            throw new UncheckedIOException("the deployed pointer of " + dataset + " cannot be read", e);
        }
    }

    void writePointer(String dataset, Pointer p) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("commit", p.commit());
        m.put("previous", p.previous());
        m.put("synced_at", p.syncedAt());
        m.put("source", p.source());
        m.put("pull_request", p.pullRequest());
        try {
            Files.createDirectories(pointerFile(dataset).getParent());
            Files.writeString(pointerFile(dataset), JSON.writerWithDefaultPrettyPrinter().writeValueAsString(m) + "\n");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // ------------------------------------------------------------------------------------------------ reset

    /** Deletes every dataset folder under the root that carries the marker; anything else is left alone. */
    static int resetAll(GitOpsConfig cfg) {
        Path root = Path.of(cfg.root());
        if (!Files.isDirectory(root)) {
            return 0;
        }
        int n = 0;
        try (Stream<Path> children = Files.list(root)) {
            for (Path d : (Iterable<Path>) children.filter(p -> Files.exists(p.resolve(MARKER)))::iterator) {
                delete(d);
                n++;
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return n;
    }

    private static void delete(Path dir) {
        if (!Files.exists(dir.resolve(MARKER))) {
            throw new IllegalStateException("refusing to delete " + dir + ": it is not a managed-config dataset folder");
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            for (Path p : (Iterable<Path>) walk.sorted(Comparator.reverseOrder())::iterator) {
                Files.delete(p);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("could not delete " + dir, e);
        }
    }

    // ------------------------------------------------------------------------------------------------ helpers

    static String tagName(String ref) {
        return "fx/" + ref.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    private static Git.Identity id(String name, String email, Instant at) {
        return new Git.Identity(name, email, at);
    }

    private static String authorEmail(String author) {
        if (author != null && author.matches("[^\\s@]+@[^\\s@]+")) {
            return author;
        }
        String n = author == null ? "unknown" : author.replaceAll("[^A-Za-z0-9._-]", "-");
        return (n.isBlank() ? "unknown" : n) + "@fixtures.invalid";
    }

    private static String authorName(String author) {
        if (author == null || author.isBlank()) {
            return "unknown";
        }
        int at = author.indexOf('@');
        String n = (at > 0 ? author.substring(0, at) : author).replaceAll("[<>\\n\\r]", " ").strip();
        return n.isEmpty() ? "unknown" : n;
    }

    private static String firstLine(String message, String dflt) {
        if (message == null || message.isBlank()) {
            return dflt;
        }
        String s = stripControl(message).lines().findFirst().orElse(dflt).strip();
        return s.isEmpty() ? dflt : s;
    }

    static String stripControl(String s) {
        return s.replaceAll("[\\p{Cntrl}&&[^\\n\\t]]", " ");
    }

    private static String fingerprint(List<ConfigRevision> revisions) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            revisions.stream().sorted(Comparator.comparing(ConfigRevision::id)).forEach(r -> md.update(String.join("|",
                    String.valueOf(r.id()), String.valueOf(r.repository()), String.valueOf(r.path()), String.valueOf(r.objectKind()),
                    String.valueOf(r.objectName()), String.valueOf(r.field()), String.valueOf(r.previousValue()), String.valueOf(r.currentValue()),
                    String.valueOf(r.commitSha()), String.valueOf(r.author()), String.valueOf(r.committedAt()), String.valueOf(r.message()),
                    "\n").getBytes(StandardCharsets.UTF_8)));
            return HexFormat.of().formatHex(md.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Map<String, Object> readMarker(Path marker) {
        try {
            return JSON.readValue(Files.readString(marker), new TypeReference<LinkedHashMap<String, Object>>() {
            });
        } catch (IOException e) {
            return Map.of();
        }
    }

    private static void writeMarker(Path marker, String dataset, String fingerprint, Map<String, String> hashes) throws IOException {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("dataset", dataset);
        m.put("fingerprint", fingerprint);
        m.put("fixture_commits", hashes);
        m.put("note", "created from the dataset's configuration revisions; deleted by POST /admin/reset");
        Files.writeString(marker, JSON.writerWithDefaultPrettyPrinter().writeValueAsString(m) + "\n");
    }
}
