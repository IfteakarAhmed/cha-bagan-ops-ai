package com.chabagan.ops.app.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chabagan.ops.core.agent.AiReasoner;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The llm adapter and its circuit breaker against a stub HTTP server: success, 429, timeout, open and half-open. */
class LlmReasonerTest {

    private static final String KEY = "test-key-not-a-secret";
    private StubLlm stub;
    private AtomicLong clockMs;
    private LlmCircuitBreaker breaker;

    @BeforeEach
    void up() throws Exception {
        stub = new StubLlm();
        clockMs = new AtomicLong(1_000_000);
        breaker = new LlmCircuitBreaker(clockMs::get);
    }

    @AfterEach
    void down() {
        stub.close();
    }

    private LlmReasoner adapter(int timeoutSeconds) {
        var cfg = new AgentConfigService.Llm(stub.baseUrl() + "/", "stub-model", "X", timeoutSeconds, 0.0, "json_object", 3, 60);
        var adv = new AgentConfigService.Advisory(12, List.of(), Map.of("UO", "overflow"), 120, List.of());
        return new LlmReasoner(cfg, adv, KEY, new ObjectMapper(), HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(timeoutSeconds)).build(), breaker);
    }

    private static AiReasoner.IntentInput intent() {
        return new AiReasoner.IntentInput("INC-1", "DestinationRule/x", "2026-01-01T00:00:00Z", List.of(new AiReasoner.ChangeView("CFG-1", "abc",
                "a@b.example", "2026-01-01T00:00:00Z", 5, "hotfix: cap", "f", "200", "20", false)), List.of());
    }

    @Test
    void aSuccessfulCallSendsTheConfiguredModelAtTemperatureZeroAndReturnsTextTokensAndLatency() {
        stub.behaviour = p -> StubLlm.Response.ok("```json\n{\"reading\":\"unclear\"}\n```");
        var r = adapter(5).assessIntent(intent());
        assertThat(r.adapter()).isEqualTo("llm");
        assertThat(r.raw()).isEqualTo("{\"reading\":\"unclear\"}");        // the code fence is stripped
        assertThat(r.tokens()).isEqualTo(42);
        assertThat(r.model()).isEqualTo("stub-model-1");
        assertThat(r.latencyMs()).isGreaterThanOrEqualTo(0);
        var req = stub.requests.get(0);
        assertThat(req.get("model").asText()).isEqualTo("stub-model");
        assertThat(req.get("temperature").asDouble()).isZero();
        assertThat(req.get("response_format").get("type").asText()).isEqualTo("json_object");
        assertThat(stub.authHeaders.get(0)).isEqualTo("Bearer " + KEY);
        // the commit message is wrapped as untrusted data, and the key is never part of the prompt
        String prompt = req.get("messages").get(1).get("content").asText();
        assertThat(prompt).contains("<untrusted>hotfix: cap</untrusted>").doesNotContain(KEY);
        assertThat(breaker.snapshot()).containsEntry("state", "closed");
    }

    @Test
    void aRateLimitIsAFailureAndTheCallerGetsAnException() {
        stub.behaviour = p -> StubLlm.Response.status(429);
        assertThatThrownBy(() -> adapter(5).assessIntent(intent())).hasMessageContaining("429");
        assertThat(breaker.snapshot()).containsEntry("consecutive_failures", 1);
    }

    @Test
    void aTimeoutIsAFailure() {
        stub.behaviour = p -> StubLlm.Response.slow("{}", 2500);
        assertThatThrownBy(() -> adapter(1).assessIntent(intent())).hasMessageContaining("timeout");
        assertThat(breaker.snapshot()).containsEntry("consecutive_failures", 1);
    }

    @Test
    void anEmptyReplyIsAFailure() {
        stub.behaviour = p -> StubLlm.Response.ok("");
        assertThatThrownBy(() -> adapter(5).assessIntent(intent())).hasMessageContaining("no content");
    }

    @Test
    void threeFailuresOpenTheBreakerAndAnOpenBreakerMakesNoNetworkCall() {
        stub.behaviour = p -> StubLlm.Response.status(503);
        var a = adapter(5);
        for (int i = 0; i < 3; i++) {
            assertThatThrownBy(() -> a.assessIntent(intent())).isInstanceOf(IllegalStateException.class).hasMessageContaining("503");
        }
        assertThat(stub.hits.get()).isEqualTo(3);
        assertThat(breaker.snapshot()).containsEntry("state", "open");
        assertThat(breaker.isOpen()).isTrue();

        assertThatThrownBy(() -> a.assessIntent(intent())).isInstanceOf(LlmCircuitBreaker.OpenException.class).hasMessageContaining("circuit breaker open");
        clockMs.addAndGet(59_000);
        assertThatThrownBy(() -> a.assessIntent(intent())).isInstanceOf(LlmCircuitBreaker.OpenException.class);
        assertThat(stub.hits.get()).as("no request while open").isEqualTo(3);
    }

    @Test
    void afterSixtySecondsOneTrialGoesOutAndItsSuccessClosesTheBreaker() {
        stub.behaviour = p -> StubLlm.Response.status(500);
        var a = adapter(5);
        for (int i = 0; i < 3; i++) {
            assertThatThrownBy(() -> a.assessIntent(intent())).isInstanceOf(IllegalStateException.class);
        }
        clockMs.addAndGet(61_000);
        assertThat(breaker.snapshot()).containsEntry("state", "half_open");

        stub.behaviour = p -> StubLlm.Response.ok("{\"reading\":\"unclear\"}");
        assertThat(a.assessIntent(intent()).raw()).contains("unclear");
        assertThat(stub.hits.get()).isEqualTo(4);
        assertThat(breaker.snapshot()).containsEntry("state", "closed").containsEntry("consecutive_failures", 0);
        a.assessIntent(intent());
        assertThat(stub.hits.get()).isEqualTo(5);
    }

    @Test
    void aFailedTrialReopensTheBreakerForAnotherPeriod() {
        stub.behaviour = p -> StubLlm.Response.status(429);
        var a = adapter(5);
        for (int i = 0; i < 3; i++) {
            assertThatThrownBy(() -> a.assessIntent(intent())).isInstanceOf(IllegalStateException.class);
        }
        clockMs.addAndGet(61_000);
        assertThatThrownBy(() -> a.assessIntent(intent())).isInstanceOf(IllegalStateException.class).hasMessageContaining("429");   // the trial
        assertThat(stub.hits.get()).isEqualTo(4);
        assertThat(breaker.snapshot()).containsEntry("state", "open");
        assertThatThrownBy(() -> a.assessIntent(intent())).isInstanceOf(LlmCircuitBreaker.OpenException.class);
        assertThat(stub.hits.get()).isEqualTo(4);
        clockMs.addAndGet(61_000);
        stub.behaviour = p -> StubLlm.Response.ok("{}");
        a.assessIntent(intent());
        assertThat(breaker.snapshot()).containsEntry("state", "closed");
    }

    @Test
    void aSuccessBetweenFailuresResetsTheCount() {
        var a = adapter(5);
        stub.behaviour = p -> StubLlm.Response.status(500);
        assertThatThrownBy(() -> a.assessIntent(intent())).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> a.assessIntent(intent())).isInstanceOf(IllegalStateException.class);
        stub.behaviour = p -> StubLlm.Response.ok("{}");
        a.assessIntent(intent());
        stub.behaviour = p -> StubLlm.Response.status(500);
        assertThatThrownBy(() -> a.assessIntent(intent())).isInstanceOf(IllegalStateException.class);
        assertThat(breaker.snapshot()).containsEntry("state", "closed").containsEntry("consecutive_failures", 1);
    }
}
