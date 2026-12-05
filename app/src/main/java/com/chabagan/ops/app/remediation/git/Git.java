package com.chabagan.ops.app.remediation.git;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * A thin wrapper around the {@code git} command in one directory. The user's global and system git configuration is
 * ignored (no signing, no hooks, no prompts), so the same call does the same thing on every machine. The identity and
 * the time of a commit are passed in, never read from the machine: time comes from the Clock port.
 */
final class Git {

    /** Who a commit is by, and when (the Clock port's time). */
    record Identity(String name, String email, Instant at) {
    }

    /** The command ran and exited non-zero. */
    static final class Failure extends RuntimeException {
        private final int code;
        private final String output;

        Failure(String command, int code, String output) {
            super("git " + command + " exited " + code + ": " + output.strip());
            this.code = code;
            this.output = output;
        }

        int code() {
            return code;
        }

        String output() {
            return output;
        }
    }

    /** git itself could not be started or did not answer in time. */
    static final class Unavailable extends RuntimeException {
        Unavailable(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private final Path dir;
    private final int timeoutSeconds;

    Git(Path dir, int timeoutSeconds) {
        this.dir = dir;
        this.timeoutSeconds = timeoutSeconds;
    }

    Path dir() {
        return dir;
    }

    /** Output of a successful command (stdout and stderr together), or a {@link Failure}. */
    String run(Identity who, String... args) {
        List<String> cmd = new ArrayList<>(List.of("git", "-c", "core.hooksPath=/dev/null", "-c", "commit.gpgsign=false",
                "-c", "tag.gpgsign=false", "-c", "core.autocrlf=false", "-c", "init.defaultBranch=main", "-c", "advice.detachedHead=false",
                "-c", "protocol.file.allow=always"));
        cmd.addAll(List.of(args));
        ProcessBuilder pb = new ProcessBuilder(cmd).directory(dir.toFile()).redirectErrorStream(true);
        Map<String, String> env = pb.environment();
        env.put("GIT_CONFIG_GLOBAL", "/dev/null");
        env.put("GIT_CONFIG_SYSTEM", "/dev/null");
        env.put("GIT_TERMINAL_PROMPT", "0");
        env.put("GIT_EDITOR", "true");
        env.put("LC_ALL", "C");
        if (who != null) {
            String date = who.at().getEpochSecond() + " +0000";
            env.put("GIT_AUTHOR_NAME", who.name());
            env.put("GIT_AUTHOR_EMAIL", who.email());
            env.put("GIT_COMMITTER_NAME", who.name());
            env.put("GIT_COMMITTER_EMAIL", who.email());
            env.put("GIT_AUTHOR_DATE", date);
            env.put("GIT_COMMITTER_DATE", date);
        }
        String shown = String.join(" ", args.length > 3 ? List.of(args).subList(0, 3) : List.of(args));
        try {
            Process p = pb.start();
            p.getOutputStream().close();
            CompletableFuture<String> out = CompletableFuture.supplyAsync(() -> {
                try {
                    return new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
                } catch (IOException e) {
                    return "";
                }
            });
            if (!p.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                throw new Unavailable("git " + shown + " did not finish in " + timeoutSeconds + " s", null);
            }
            String text = out.get(5, TimeUnit.SECONDS);
            if (p.exitValue() != 0) {
                throw new Failure(shown, p.exitValue(), text);
            }
            return text;
        } catch (IOException e) {
            throw new Unavailable("git could not be started (is it installed and on the PATH?): " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Unavailable("interrupted while running git " + shown, e);
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException e) {
            throw new Unavailable("git " + shown + " output could not be read: " + e.getMessage(), e);
        }
    }

    String run(String... args) {
        return run(null, args);
    }

    /** First line of the output, trimmed. */
    String line(String... args) {
        String s = run(args).strip();
        int nl = s.indexOf('\n');
        return nl < 0 ? s : s.substring(0, nl).strip();
    }

    /** Runs the command and reports only whether it succeeded. */
    boolean ok(String... args) {
        try {
            run(args);
            return true;
        } catch (Failure e) {
            return false;
        }
    }
}
