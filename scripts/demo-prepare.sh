#!/usr/bin/env bash
# Demo preparation: checks the stack, resets the demo data, replays scenario A, runs the agent once, prints a checklist.
#
#   scripts/demo-prepare.sh              # check + reset + replay A + one agent run
#   scripts/demo-prepare.sh --check      # read-only checks (no reset, no replay, no agent run)
#
# WIPES the database the API uses (POST /admin/reset, X-Role: platform_engineer) and the managed-config/ sandbox.
# Environment (all optional):
#   BASE         API base url (the load balancer or one instance)   default http://localhost:8080
#   WORKER       worker health url                                  default http://localhost:8003
#   OLLAMA       Ollama base url                                    default http://localhost:11434
#   DB_PORT      Postgres host port                                 default 5433
#   READING      fixture folder                                     default corrected
#   ATTEMPTS     fresh tries when the model sends the incident to NEEDS_REVIEW   default 3
# Exit code 0 only if every check is green. The script never starts or stops anything itself.
set -u
CHECK_ONLY=0; [ "${1:-}" = "--check" ] && CHECK_ONLY=1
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

# ---- 4. Ollama: reachable and the configured model is pulled (only checked when the llm adapter is configured)
MODEL="$(yamlval "$ROOT/config/agent.yaml" model)"
TAGS="$(curl -s -m 8 "$OLLAMA/api/tags")"
if [ -n "$TAGS" ] && jq -e '.models' >/dev/null 2>&1 <<<"$TAGS"; then
  if jq -e --arg m "$MODEL" '[.models[].name] | index($m)' >/dev/null <<<"$TAGS"; then ok "Ollama reachable at $OLLAMA and model $MODEL is pulled"; elif [ "$CONF" != llm ]; then note "Ollama is up but model '$MODEL' is not pulled (not needed: adapter $CONF)"; else bad "Ollama is up but model '$MODEL' is not pulled (ollama pull $MODEL)"; fi
elif [ "$CONF" != llm ]; then note "Ollama is not reachable at $OLLAMA (not needed: adapter $CONF)"
else bad "Ollama is not reachable at $OLLAMA (the llm adapter would fall back to rules; see the fallback in docs/DEMO-SCRIPT.md)"; fi
if [ "$CONF" = llm ] && [ "$INUSE" != llm ]; then bad "adapter llm is configured but the API is using '$INUSE' ($(jq -r '.adapter.fallback_reason // "no reason given"' <<<"$S")). For a local Ollama start the API with LLM_API_KEY=local-no-key (any placeholder; Ollama ignores it)"; fi

if [ "$CHECK_ONLY" = 1 ] || [ "$RED" -gt 0 ]; then
  [ "$RED" -gt 0 ] && [ "$CHECK_ONLY" = 0 ] && note "stopping before the reset: fix the red items first (nothing was changed)"
else
  # ---- 5. reset, replay A, run the agent once. The local model is not deterministic: when it disagrees with the rules the
  # guardrail (correctly) sends the incident to NEEDS_REVIEW, and the click path cannot plan from there. So the whole
  # sequence is repeated from a fresh reset, up to ATTEMPTS times (default 3), until the incident can be planned.
  ATTEMPTS="${ATTEMPTS:-3}"; N=0; READY=0
  while [ "$N" -lt "$ATTEMPTS" ] && [ "$READY" = 0 ]; do
    N=$((N + 1)); START_RED=$RED
    [ "$N" -gt 1 ] && note "attempt $N of $ATTEMPTS: resetting and trying again"
    RESET="$(H -XPOST -H 'X-Role: platform_engineer' "$BASE/admin/reset")"
    if [ "$(jq -r .reset <<<"$RESET" 2>/dev/null)" = true ]; then ok "reset done (next incident id $(jq -r .next_incident_id <<<"$RESET"); sandbox repositories removed: $(jq -r '.sandbox_repositories_removed // "n/a"' <<<"$RESET"))"; else bad "POST /admin/reset failed: $RESET"; break; fi
    REP="$(H -XPOST -H 'X-Role: platform_engineer' "$BASE/scenarios/replay?file=$READING/scenario-A.compact.json")"
    DS="$(jq -r '.dataset_id // empty' <<<"$REP" 2>/dev/null)"
    if [ -n "$DS" ] && [ "$(jq -r .status <<<"$REP")" != error ]; then ok "scenario A replayed as dataset $DS ($(jq -r '.counts.request_observations' <<<"$REP") requests)"; else bad "replay failed: $REP"; break; fi
    ATT="$(H -H 'X-Role: platform_engineer' "$BASE/scenarios/$DS/attribution")"
    INC="$(jq -r '.incident_id // empty' <<<"$ATT")"
    if [ "$(jq -r '.attribution.status' <<<"$ATT")" = ATTRIBUTED ] && [ -n "$INC" ]; then ok "incident $INC attributed: $(jq -r '.attribution.summary' <<<"$ATT" | cut -c1-110)"; else bad "attribution did not produce an ATTRIBUTED incident: $(jq -c '.attribution.status' <<<"$ATT")"; break; fi
    T0=$(date +%s); T=240 RUN="$(H -XPOST -H 'X-Role: sre_oncall' -H 'Content-Type: application/json' -d '{}' "$BASE/incidents/$INC/agent/run")"
    OUT="$(jq -r '.outcome // empty' <<<"$RUN" 2>/dev/null)"
    if [ -n "$OUT" ]; then ok "agent run finished in $(( $(date +%s) - T0 )) s: outcome=$OUT, adapter=$(jq -r '.adapter.in_use // .adapter // "?"' <<<"$RUN" | tr -d '\n'), plan $(jq -r '.plan_id // "-"' <<<"$RUN")"; else bad "agent run failed: $(echo "$RUN" | cut -c1-200)"; break; fi
    TL="$(H "$BASE/incidents/$INC/timeline")"
    AI="$(jq '[.events[] | select(.type=="ai_assessment")] | length' <<<"$TL" 2>/dev/null)"
    FB="$(jq '[.events[] | select(.type=="adapter_fallback")] | length' <<<"$TL" 2>/dev/null)"
    if [ "$CONF" != llm ]; then note "adapter $CONF: no ai_assessment events are expected (the rules fallback; say so on stage)"
    elif [ "${AI:-0}" -gt 0 ]; then ok "$AI ai_assessment event(s) exist on $INC ($(jq -r '[.events[] | select(.type=="ai_assessment") | .payload.task] | join(", ")' <<<"$TL"))"; else bad "no ai_assessment events on $INC (fallback events: ${FB:-0}): the language model did not answer; use the rules fallback in docs/DEMO-SCRIPT.md"; break; fi
    STATUS="$(jq -r .status <<<"$(H "$BASE/incidents/$INC")")"
    case "$STATUS" in
      NEEDS_REVIEW|ESCALATED)
        note "incident $INC is $STATUS ($(jq -r '[.events[] | select(.type=="agent_run_finished")] | last | .payload.note // .payload.reason // "no reason"' <<<"$TL" | cut -c1-140)); the click path cannot plan from here"
        # the attempt does not count as a failure while there are attempts left: the next one starts from a clean reset
        RED=$START_RED; GREEN=$((GREEN)); ;;
      *) READY=1; ok "incident $INC is $STATUS: the click path can start (docs/DEMO-SCRIPT.md)" ;;
    esac
  done
  if [ "$READY" = 0 ] && [ "$RED" -eq 0 ]; then
    bad "after $ATTEMPTS attempt(s) the incident is not plannable (the model keeps disagreeing with the rules). Use the rules fallback in docs/DEMO-SCRIPT.md, then run this script again"
  fi
fi

echo; echo "=== demo checklist ($BASE) ==="
for l in "${LINES[@]}"; do echo "$l"; done
echo; if [ "$RED" -eq 0 ]; then printf '\033[32mGREEN: %d checks passed\033[0m\n' "$GREEN"; else printf '\033[31mRED: %d failed, %d passed\033[0m\n' "$RED" "$GREEN"; fi
[ "$RED" -eq 0 ]
