#!/usr/bin/env bash
# Demo preparation: checks the stack, resets the demo data, replays scenario A, runs the agent once, prints a checklist.
#
#   scripts/demo-prepare.sh              # DEFAULT path: adapter rules. check + reset + replay A + one agent run -> AWAITING_APPROVAL
#   scripts/demo-prepare.sh --ai         # AI SEGMENT: adapter llm (Ollama). same steps, one agent run, then the model readings
#                                        # next to the rules' readings. NEEDS_REVIEW (model and rules disagree) is a valid result.
#   scripts/demo-prepare.sh --check      # read-only checks for the default path (no reset, no replay, no agent run)
#   scripts/demo-prepare.sh --ai --check # read-only checks for the AI segment
#
# The script never edits config/agent.yaml and never starts or stops anything. The adapter is chosen by `reasoning.adapter`
# in config/agent.yaml; for the AI segment set `adapter: llm` and restart the API with LLM_API_KEY=local-no-key.
# WIPES the database the API uses (POST /admin/reset, X-Role: platform_engineer) and the managed-config/ sandbox.
# Environment (all optional):
#   BASE         API base url (the load balancer or one instance)   default http://localhost:8080
#   WORKER       worker health url                                  default http://localhost:8003
#   OLLAMA       Ollama base url                                    default http://localhost:11434
#   DB_PORT      Postgres host port                                 default 5433
#   READING      fixture folder                                     default corrected
# Exit code 0 only if every check is green. The script never starts or stops anything itself.
set -u
CHECK_ONLY=0; AI=0
for a in "$@"; do case "$a" in --check) CHECK_ONLY=1 ;; --ai) AI=1 ;; *) echo "usage: $0 [--ai] [--check]" >&2; exit 2 ;; esac; done
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"; ROOT="$(cd "$HERE/.." && pwd)"
BASE="${BASE:-http://localhost:8080}"; WORKER="${WORKER:-http://localhost:8003}"; OLLAMA="${OLLAMA:-http://localhost:11434}"
DB_PORT="${DB_PORT:-5433}"; READING="${READING:-corrected}"
command -v jq >/dev/null && command -v curl >/dev/null || { echo "jq and curl are required" >&2; exit 2; }

RED=0; GREEN=0; LINES=()
ok()   { GREEN=$((GREEN + 1)); LINES+=("$(printf '\033[32m[ OK ]\033[0m %s' "$1")"); }
bad()  { RED=$((RED + 1));     LINES+=("$(printf '\033[31m[FAIL]\033[0m %s' "$1")"); }
note() { LINES+=("$(printf '\033[33m[note]\033[0m %s' "$1")"); }
H() { curl -s -m "${T:-10}" -H "X-Actor: demo-prepare" "$@"; }
code() { curl -s -m 8 -o /dev/null -w '%{http_code}' "$@"; }
yamlval() { awk -v k="$2:" '$1==k{sub(/^[^:]*:[ ]*/,""); sub(/[ ]+#.*$/,""); print; exit}' "$1"; }

# ---- 1. Postgres (the container named in docker-compose, host port $DB_PORT) and the readiness the API reports
if (exec 3<>"/dev/tcp/127.0.0.1/$DB_PORT") 2>/dev/null; then ok "Postgres accepts connections on :$DB_PORT"; else bad "Postgres is not listening on :$DB_PORT (docker compose up -d db)"; fi
R="$(H "$BASE/readyz")"
if [ "$(jq -r '.status // empty' <<<"$R" 2>/dev/null)" = "READY" ]; then
  ok "API $BASE/readyz READY (database $(jq -r .checks.database <<<"$R"), event_store $(jq -r .checks.event_store <<<"$R"))"
else bad "API $BASE is not READY: ${R:-no answer}  (start it: SERVER_PORT=8080 java -jar app/target/app-0.1.0-SNAPSHOT.jar, or the nginx LB in stack/lb)"; fi

# ---- 2. worker
W="$(H "$WORKER/readyz")"
if [ -n "$W" ] && [ "$(code "$WORKER/readyz")" = 200 ]; then ok "worker $WORKER/readyz answers 200"; else bad "worker $WORKER/readyz does not answer 200: without it Run fix only queues"; fi

# ---- 3. agent status: adapter, kill switch
S="$(H "$BASE/agent/status")"
KILL="$(jq -r '.autonomy.kill_switch | tostring' <<<"$S" 2>/dev/null)"
CONF="$(jq -r '.adapter.configured // "?"' <<<"$S" 2>/dev/null)"
INUSE="$(jq -r '.adapter.in_use // "?"' <<<"$S" 2>/dev/null)"
if [ "$KILL" = false ]; then ok "kill switch is OFF"; else bad "kill switch is '$KILL' (turn it off: POST /agent/kill-switch {\"on\":false,\"reason\":\"demo\"} with X-Role: sre_oncall)"; fi
note "reasoning adapter: configured=$CONF in_use=$INUSE (model: $(jq -r '.adapter.model // "-"' <<<"$S" 2>/dev/null)); remediation adapter is read by the worker from REMEDIATION_ADAPTER (default in application.yml: $(grep -o 'REMEDIATION_ADAPTER:[a-z]*' "$ROOT/app/src/main/resources/application.yml" | cut -d: -f2))"

# ---- 4. Ollama: reachable and the configured model is pulled (red only for the AI segment, --ai)
MODEL="$(yamlval "$ROOT/config/agent.yaml" model)"
TAGS="$(curl -s -m 8 "$OLLAMA/api/tags")"
if [ -n "$TAGS" ] && jq -e '.models' >/dev/null 2>&1 <<<"$TAGS"; then
  if jq -e --arg m "$MODEL" '[.models[].name] | index($m)' >/dev/null <<<"$TAGS"; then ok "Ollama reachable at $OLLAMA and model $MODEL is pulled"; elif [ "$AI" = 0 ]; then note "Ollama is up but model '$MODEL' is not pulled (not needed for the default path)"; else bad "Ollama is up but model '$MODEL' is not pulled (ollama pull $MODEL)"; fi
elif [ "$AI" = 0 ]; then note "Ollama is not reachable at $OLLAMA (not needed for the default path)"
else bad "Ollama is not reachable at $OLLAMA (the AI segment needs it; the default path does not)"; fi
if [ "$AI" = 1 ]; then
  if [ "$CONF" != llm ]; then bad "AI segment: adapter is '$CONF', not llm. Set reasoning.adapter: llm in config/agent.yaml and restart the API with LLM_API_KEY=local-no-key"
  elif [ "$INUSE" != llm ]; then bad "AI segment: adapter llm is configured but the API is using '$INUSE' ($(jq -r '.adapter.fallback_reason // "no reason given"' <<<"$S")). Restart the API with LLM_API_KEY=local-no-key (any placeholder; Ollama ignores it)"; fi
else
  if [ "$CONF" != rules ]; then bad "default path expects adapter rules but the API has '$CONF'. Set reasoning.adapter: rules in config/agent.yaml (re-read on change); the llm adapter is the optional AI segment: --ai"; fi
fi

if [ "$CHECK_ONLY" = 1 ] || [ "$RED" -gt 0 ]; then
  [ "$RED" -gt 0 ] && [ "$CHECK_ONLY" = 0 ] && note "stopping before the reset: fix the red items first (nothing was changed)"
else
  # ---- 5. reset, replay A, run the agent once (one attempt, no retry: the result is what the audience will see)
  RESET="$(H -XPOST -H 'X-Role: platform_engineer' "$BASE/admin/reset")"
  if [ "$(jq -r .reset <<<"$RESET" 2>/dev/null)" = true ]; then ok "reset done (next incident id $(jq -r .next_incident_id <<<"$RESET"); sandbox repositories removed: $(jq -r '.sandbox_repositories_removed // "n/a"' <<<"$RESET"))"; else bad "POST /admin/reset failed: $RESET"; fi
  REP="$(H -XPOST -H 'X-Role: platform_engineer' "$BASE/scenarios/replay?file=$READING/scenario-A.compact.json")"
  DS="$(jq -r '.dataset_id // empty' <<<"$REP" 2>/dev/null)"
  if [ -n "$DS" ] && [ "$(jq -r .status <<<"$REP")" != error ]; then ok "scenario A replayed as dataset $DS ($(jq -r '.counts.request_observations' <<<"$REP") requests)"; else bad "replay failed: $REP"; DS=""; fi
  INC=""
  if [ -n "$DS" ]; then
    ATT="$(H -H 'X-Role: platform_engineer' "$BASE/scenarios/$DS/attribution")"
    INC="$(jq -r '.incident_id // empty' <<<"$ATT")"
    if [ "$(jq -r '.attribution.status' <<<"$ATT")" = ATTRIBUTED ] && [ -n "$INC" ]; then ok "incident $INC attributed: $(jq -r '.attribution.summary' <<<"$ATT" | cut -c1-110)"; else bad "attribution did not produce an ATTRIBUTED incident: $(jq -c '.attribution.status' <<<"$ATT")"; INC=""; fi
  fi
  if [ -n "$INC" ]; then
    T0=$(date +%s); T=240 RUN="$(H -XPOST -H 'X-Role: sre_oncall' -H 'Content-Type: application/json' -d '{}' "$BASE/incidents/$INC/agent/run")"
    OUT="$(jq -r '.outcome // empty' <<<"$RUN" 2>/dev/null)"
    SECS=$(( $(date +%s) - T0 ))
    if [ -n "$OUT" ]; then ok "agent run finished in $SECS s: outcome=$OUT, adapter in use=$(jq -r '.adapter.in_use // "?"' <<<"$RUN"), plan $(jq -r '.plan_id // "-"' <<<"$RUN")"; else bad "agent run failed: $(echo "$RUN" | cut -c1-200)"; fi
    TL="$(H "$BASE/incidents/$INC/timeline")"
    STATUS="$(jq -r .status <<<"$(H "$BASE/incidents/$INC")")"
    AIN="$(jq '[.events[] | select(.type=="ai_assessment")] | length' <<<"$TL" 2>/dev/null)"
    if [ "$AI" = 0 ]; then
      # default path (rules): the incident must be ready for the click path, and no model output is expected
      if [ "$STATUS" = AWAITING_APPROVAL ]; then ok "incident $INC is AWAITING_APPROVAL with plan $(jq -r '.plan_id // "-"' <<<"$RUN"): the click path can start (docs/DEMO-SCRIPT.md)"; else bad "incident $INC is $STATUS, expected AWAITING_APPROVAL"; fi
      [ "${AIN:-0}" -eq 0 ] && note "adapter rules: no ai_assessment events (correct: no language model is involved on this path)"
    else
      # AI segment: show the model reading beside the rules' reading. NEEDS_REVIEW (disagreement) is a valid, designed result.
      if [ "${AIN:-0}" -ge 1 ]; then
        ok "$AIN ai_assessment event(s) on $INC, advisory only, rules decide"
        note "model vs rules, per task:"
        while IFS= read -r l; do note "  $l"; done < <(jq -r '.events[] | select(.type=="ai_assessment") | .payload | "\(.task): model=\(.model_reading // .output.reading // "(see event)") rules=\(.rules_reading_value // "(see event)") comparison=\(.comparison // "-") latency=\(.latency_ms // "?") ms status=\(.status)"' <<<"$TL")
      else bad "no ai_assessment events on $INC: the language model did not answer (fallback events: $(jq '[.events[] | select(.type=="adapter_fallback")] | length' <<<"$TL"))"; fi
      case "$STATUS" in
        NEEDS_REVIEW) note "incident $INC is NEEDS_REVIEW: the model and the rules disagree; the guardrail is working, planning is refused, a human decides. $(jq -r '[.events[] | select(.type=="agent_run_finished")] | last | .payload.note // ""' <<<"$TL" | cut -c1-160)" ;;
        AWAITING_APPROVAL) note "incident $INC is AWAITING_APPROVAL: model and rules agree; the click path can continue" ;;
        *) note "incident $INC is $STATUS" ;;
      esac
      [ "$SECS" -gt 60 ] && note "the run took over 60 s: say so, a local 7B model on CPU is slow"
    fi
  fi
fi

echo; echo "=== demo checklist ($BASE) ==="
for l in "${LINES[@]}"; do echo "$l"; done
echo; if [ "$RED" -eq 0 ]; then printf '\033[32mGREEN: %d checks passed\033[0m\n' "$GREEN"; else printf '\033[31mRED: %d failed, %d passed\033[0m\n' "$RED" "$GREEN"; fi
[ "$RED" -eq 0 ]
