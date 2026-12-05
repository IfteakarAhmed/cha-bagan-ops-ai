# ADR 0005: Guardrails are enforced outside the model

Status: accepted. The `llm` adapter is implemented and tested against a stub HTTP server; no live-model run is recorded in the repository.

## Context
A language model can be wrong, can be talked into things by text in logs or commit messages, and is unavailable sometimes. An incident commander that lets a model decide would inherit all three failures.
Logs, commit messages, PR text and span attributes are untrusted data (CLAUDE.md rule 6).

## Decision
**The model is advisory; the rules keep decision authority.** The default reasoner is `rules` (`reasoning.adapter` in `config/agent.yaml`): no model, no network. With `adapter: llm` the model does three advisory tasks only
(`intent_assessment`, `failure_mode_reading`, `operator_narrative`). Its reply is stored as an `ai_assessment` event beside the rules' own reading and changes no decision, plan, autonomy level or approval.
Attribution, the ladder, the safety chain and verification run identically with or without a model. The only effect of a model: if both it and the rules hold a decisive reading and they differ, the incident goes to `NEEDS_REVIEW` and the agent proposes no plan.

**Guardrails are code** (`core/.../agent/Guardrails.java`, `JsonShape.java`, `Advisory.java`; configured in `config/agent.yaml`):
- **Input:** text from logs, commits and spans goes to the model inside `<untrusted>` tags; lines matching `guardrails.input.patterns` are withheld and flagged (`agent_input_flagged`). No code path takes instructions from text.
- **Tool:** only the allowlist (`tools.read|propose|write`, the ladder's rungs, `extra_allowed_actions`); everything else is refused. (`config/agent.yaml` says writes need a dry run and an idempotency key; I found no code that checks a dry-run flag, so only the idempotency key is enforced, by the Remediation port.)
- **Output:** the reply must parse against its JSON schema (`required_fields`), cite only evidence ids that exist in the store (log ids must be lines the model was shown), and the narrative has a word limit and forbidden probability phrasing. Failure → `agent_output_rejected`.
- **Policy:** a reply that carries `forbidden_keys` (autonomy, approval, kill switch…) or `forbidden_text` ("skip the approval") is refused. Model output can never raise autonomy or bypass the safety chain (ADR 0003); the agent goes through the same gate and acts only at L3.
- **Budget:** `budgets` (steps, tool calls, tokens, identical plans, actions per hour). Not all are enforced yet: the wall-clock budget is not (see README limits).
- **Kill switch:** `POST /agent/kill-switch` or `autonomy.kill_switch` in the YAML drops every incident to L0. `PUT /incidents/{id}/autonomy` sets a person's level.
- **Circuit breaker:** `LlmCircuitBreaker` wraps the only outbound adapter: 3 consecutive failures, timeouts or HTTP 429/5xx open it for 60 s, then one trial call. On failure the `rules` reasoner answers, an `adapter_fallback` event is recorded, advisory records are stored with `status: unavailable` and `manual_review: true`. Timeout is 90 s because the configured model is local.
- **Model in the repo's config:** `qwen2.5:7b-instruct` through an OpenAI-compatible endpoint, `http://localhost:11434/v1` (Ollama), temperature 0. `LLM_API_KEY` is read from the environment, never from a file.

## Consequences
- The decisions a judge sees are reproducible: same data and config give the same attribution, plan and gate verdict, with or without a model.
- The model's value is limited to wording and a second opinion; a weak local 7B model cannot hurt, only add `NEEDS_REVIEW` flags or be rejected.
- Pattern-based input flagging misses differently worded injections. They are still never executed, because nothing reads instructions from text. Tested: scenario Q (`AgentInjectionScenarioTest`).
- Not built: a UI for the agent, autonomy and kill-switch endpoints; a wall-clock budget; a recorded live run against the local model (`scripts/live-llm-run.sh` exists to make one).
- A guard that is code needs a test per guard; a prompt-only rule would need none and prove nothing.

## Alternatives
- **Let the model decide, validate afterwards.** Rejected: authority would still sit with the weakest component.
- **Prompt-level rules ("never roll back without approval").** Can be argued around by injected text.
- **No model at all.** Safest, and the default, but the statement asks for an agentic layer and the advisory tasks add a second reading at no risk.
- **Hosted model by default.** Needs a key and a network path; a local model keeps the demo self-contained.
