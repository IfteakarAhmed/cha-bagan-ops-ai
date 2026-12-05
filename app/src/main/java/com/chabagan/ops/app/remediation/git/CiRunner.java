package com.chabagan.ops.app.remediation.git;

import com.chabagan.ops.app.ingest.PathResolver;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Runs the CI check: the configured script, on the pull request's checked-out branch, with the rules of
 * config/gitops.yaml. The script's exit status decides. If CI cannot run at all (no interpreter, no script, a timeout, no
 * answer) the result is a FAILURE with the reason: a change is never merged because its check could not be run.
 */
final class CiRunner {

    /** {@code detail} is what the script printed (checks, violations) or the reason it could not run. */
    record Result(boolean passed, Map<String, Object> detail, long durationMs) {
    }

    private static final ObjectMapper JSON = new ObjectMapper();

    Result run(Path checkout, GitOpsConfig.Ci ci) {
        long t0 = System.nanoTime();
        Path script = PathResolver.resolve(ci.script());
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("script", ci.script());
        if (!Files.isRegularFile(script)) {
            return failed(detail, "the CI script " + ci.script() + " does not exist", t0);
        }
        Path rules = null;
        try {
            rules = Files.createTempFile("ci-rules-", ".json");
            Files.writeString(rules, JSON.writeValueAsString(ci.rules()), StandardCharsets.UTF_8);
            Process p = new ProcessBuilder(List.of(ci.interpreter(), "-I", script.toString(), checkout.toString(), rules.toString()))
                    .redirectErrorStream(false).start();
            p.getOutputStream().close();
            CompletableFuture<String> out = CompletableFuture.supplyAsync(() -> read(p.getInputStream()));
            CompletableFuture<String> err = CompletableFuture.supplyAsync(() -> read(p.getErrorStream()));
            if (!p.waitFor(ci.timeoutSeconds(), TimeUnit.SECONDS)) {
                p.destroyForcibly();
                return failed(detail, "the CI script did not finish in " + ci.timeoutSeconds() + " s", t0);
            }
            String stdout = out.get(5, TimeUnit.SECONDS).strip();
            String stderr = err.get(5, TimeUnit.SECONDS).strip();
            if (stdout.isEmpty()) {
                return failed(detail, "the CI script printed no result (exit " + p.exitValue() + "): " + shorten(stderr), t0);
            }
            Map<String, Object> printed;
            try {
                printed = JSON.readValue(stdout.substring(stdout.lastIndexOf('\n') + 1), new TypeReference<LinkedHashMap<String, Object>>() {
                });
            } catch (IOException e) {
                return failed(detail, "the CI script's result is not JSON: " + shorten(stdout), t0);
            }
            detail.putAll(printed);
            boolean passed = p.exitValue() == 0 && Boolean.TRUE.equals(printed.get("passed"));
            detail.put("exit_code", p.exitValue());
            detail.put("passed", passed);
            return new Result(passed, detail, millis(t0));
        } catch (IOException e) {
            return failed(detail, "the CI script could not be started: " + e.getMessage(), t0);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return failed(detail, "interrupted while waiting for CI", t0);
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException e) {
            return failed(detail, "the CI output could not be read: " + e.getMessage(), t0);
        } finally {
            if (rules != null) {
                try {
                    Files.deleteIfExists(rules);
                } catch (IOException ignored) {
                    // a temp file left behind is harmless
                }
            }
        }
    }

    private static Result failed(Map<String, Object> detail, String reason, long t0) {
        detail.put("passed", false);
        detail.put("ci_error", reason);
        return new Result(false, detail, millis(t0));
    }

    private static long millis(long t0) {
        return (System.nanoTime() - t0) / 1_000_000;
    }

    private static String read(java.io.InputStream in) {
        try {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        }
    }

    private static String shorten(String s) {
        return s.length() > 300 ? s.substring(0, 300) + "..." : s;
    }
}
