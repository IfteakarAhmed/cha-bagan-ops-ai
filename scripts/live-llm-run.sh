#!/usr/bin/env bash
# One run of scenario A with the language model (adapter llm), printing what really happened and whether it is evidence.
#
#   scripts/live-llm-run.sh              # LIVE: base_url + model from config/agent.yaml (or LLM_BASE_URL / LLM_MODEL), your real model
#   scripts/live-llm-run.sh --dry-run    # only tests this script against a built-in stand-in; its verdict is NEVER evidence
#   scripts/live-llm-run.sh --reset      # first POST /admin/reset: WIPES every event, incident and dataset in the DB (see below)
#
# Live mode needs a key for a hosted provider:  export LLM_API_KEY=...   (read from the environment only, never printed or written).
# For a local server (localhost / 127.0.0.1, e.g. Ollama) no key is needed; a placeholder is sent because the adapter wants one.
#
# What it does: starts its OWN API process on $PORT (default 8011) from the built jar with a temporary copy of config/agent.yaml
# (adapter llm; base_url and model as printed at the start; the repository config is untouched), replays scenario A, runs the agent
# once and prints /agent/status, the run result and every ai_assessment / adapter_fallback / agent_output_rejected event as recorded.
# The verdict is computed from those recorded events, never assumed.
#
# Safety rails (these were missing before: a stale LLM_BASE_URL or a JVM left on the port could silently route the run elsewhere):
#   - the stand-in starts ONLY with --dry-run, on its own port ($STANDIN_PORT, default 18099), and never in live mode;
#   - the script refuses to start if $PORT (the API) or $STANDIN_PORT is already listening, so an old process can never answer;
#   - the effective base_url / model and where each came from are printed before anything runs;
#   - on exit (also Ctrl-C / kill) the JVM and the stand-in are killed by PID and their ports are checked to be free again.
# Needs: Postgres up (docker compose up -d db), the jar (./mvnw -q package -DskipTests), jq, curl, JDK 21; python3 for --dry-run.
# The scenario replay is deterministic (same dataset and incident id every time), so a second run meets the incident the first run
# left behind: it is no longer ATTRIBUTED (the agent run answers 409) and its timeline still holds the OLD ai_assessment events. The script
# therefore (a) stops before the run if the incident is not ATTRIBUTED/PLANNING, telling you to use --reset, and (b) judges only events
# recorded AFTER the run started. --reset wipes the whole database the API uses (all incidents, events, datasets), so it is opt-in.
set -u

DRY=0; RESET=0
for a in "$@"; do
  case "$a" in
    --dry-run) DRY=1 ;;
    --reset) RESET=1 ;;
    -h|--help) sed -n '2,30p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'; exit 0 ;;
    *) echo "unknown argument '$a' (use --dry-run and/or --reset)" >&2; exit 2 ;;
  esac
done

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(cd "$HERE/.." && pwd)"
PORT="${PORT:-8011}"
STANDIN_PORT="${STANDIN_PORT:-18099}"
BASE="http://localhost:$PORT"
READING="${READING:-corrected}"
JAR="$ROOT/app/target/app-0.1.0-SNAPSHOT.jar"
CONFIG="$ROOT/config/agent.yaml"

die() { echo "$1" >&2; exit "${2:-2}"; }
port_in_use() { (exec 3<>"/dev/tcp/127.0.0.1/$1") 2>/dev/null; }
port_owner() { command -v lsof >/dev/null && lsof -nP -iTCP:"$1" -sTCP:LISTEN 2>/dev/null | sed -n '2,3p'; }

[ -f "$JAR" ] || die "no jar at $JAR: run ./mvnw -q package -DskipTests"
[ -f "$CONFIG" ] || die "no $CONFIG"
command -v jq >/dev/null && command -v curl >/dev/null || die "jq and curl are required"
export JAVA_HOME="${JAVA_HOME:-$(/usr/libexec/java_home -v 21 2>/dev/null)}"
JAVA="${JAVA_HOME:+$JAVA_HOME/bin/}java"
[ "$DRY" = 0 ] || command -v python3 >/dev/null || die "--dry-run needs python3 for the stand-in"

# ---------------------------------------------------------------- cleanup: kill the JVM and the stand-in themselves, then prove the ports are free
PID=""; SPID=""; TMP="$(mktemp -d)"
stop_pid() {
  local p="$1"
  [ -n "$p" ] && kill -0 "$p" 2>/dev/null || return 0
  kill "$p" 2>/dev/null
  for _ in 1 2 3 4 5 6 7 8 9 10; do kill -0 "$p" 2>/dev/null || return 0; sleep 0.5; done
  kill -9 "$p" 2>/dev/null
}
cleanup() {
  trap - EXIT INT TERM HUP
  stop_pid "$PID"; stop_pid "$SPID"
  [ -n "$PID" ] && wait "$PID" 2>/dev/null; [ -n "$SPID" ] && wait "$SPID" 2>/dev/null
  rm -rf "$TMP"
  # only ports this script started are checked (a busy port it refused to use belongs to someone else)
  for p in ${PID:+$PORT} ${SPID:+$STANDIN_PORT}; do
    port_in_use "$p" && echo "WARNING: port $p is still listening after cleanup:" >&2 && port_owner "$p" >&2
  done
  return 0
}
trap cleanup EXIT
trap 'cleanup; exit 130' INT TERM HUP

# ---------------------------------------------------------------- refuse to start on a busy port (a leftover process would answer instead of ours)
if port_in_use "$PORT"; then
  echo "port $PORT (the throwaway API) is already in use, so a leftover process could answer this run. Owner:" >&2
  port_owner "$PORT" >&2
  die "stop it, or run with PORT=<free port>." 1
fi
if port_in_use "$STANDIN_PORT"; then
  echo "port $STANDIN_PORT (the dry-run stand-in) is already in use: a stand-in from an earlier run may still be alive. Owner:" >&2
  port_owner "$STANDIN_PORT" >&2
  die "stop it (kill the PID above), or set STANDIN_PORT=<free port>." 1
fi

# ---------------------------------------------------------------- effective endpoint: config/agent.yaml unless env overrides; dry-run ignores both
llm_cfg() { awk -v key="$1:" '/^  llm:/{f=1;next} f&&/^  [a-z_]+:/{f=0} f&&$1==key{sub(/^[^:]*:[ ]*/,""); sub(/[ ]+#.*$/,""); print; exit}' "$CONFIG"; }
CFG_URL="$(llm_cfg base_url)"; CFG_MODEL="$(llm_cfg model)"; TIMEOUT="$(llm_cfg timeout_seconds)"
if [ "$DRY" = 1 ]; then
  URL="http://127.0.0.1:$STANDIN_PORT/v1"; MODEL="local-stand-in"; SRC="DRY RUN: built-in stand-in (config and LLM_* env are ignored)"
  [ -z "${LLM_BASE_URL:-}${LLM_MODEL:-}" ] || echo "note: LLM_BASE_URL / LLM_MODEL are set in your shell; --dry-run ignores them."
else
  URL="${LLM_BASE_URL:-$CFG_URL}"; MODEL="${LLM_MODEL:-$CFG_MODEL}"
  SRC="base_url from $([ -n "${LLM_BASE_URL:-}" ] && echo "env LLM_BASE_URL (overrides config/agent.yaml)" || echo config/agent.yaml), model from $([ -n "${LLM_MODEL:-}" ] && echo "env LLM_MODEL (overrides config/agent.yaml)" || echo config/agent.yaml)"
  [ -n "$URL" ] && [ -n "$MODEL" ] && [ "$MODEL" != CHANGE_ME ] || die "base_url or model is empty in $CONFIG (and not set by LLM_BASE_URL / LLM_MODEL)"
  case "$URL" in *":$STANDIN_PORT/"*|*":$STANDIN_PORT") die "base_url $URL points at the stand-in port $STANDIN_PORT. Live mode never uses the stand-in." ;; esac
  case "$URL" in
    http://localhost[:/]*|http://127.0.0.1[:/]*|http://\[::1\][:/]*) [ -n "${LLM_API_KEY:-}" ] || { LLM_API_KEY="local-no-key"; echo "note: local endpoint, no LLM_API_KEY needed (a placeholder is sent)."; } ;;
    *) [ -n "${LLM_API_KEY:-}" ] || die "LLM_API_KEY is not exported in this shell. export it, then run again (the key is read from the environment only)." ;;
  esac
fi
echo "mode      : $([ "$DRY" = 1 ] && echo '--dry-run (NOT evidence)' || echo LIVE)"
echo "base_url  : $URL"
echo "model     : $MODEL"
echo "timeout   : ${TIMEOUT:-?} s per model call (config/agent.yaml llm.timeout_seconds)"
echo "source    : $SRC"

# ---------------------------------------------------------------- live preflight: is the model server reachable, does it list the model?
if [ "$DRY" = 0 ]; then
  MODELS="$(curl -s -m 10 -H "Authorization: Bearer ${LLM_API_KEY}" "${URL%/}/models")"; RC=$?
  [ "$RC" = 0 ] || die "cannot reach ${URL%/}/models (curl exit $RC). Is the model server running? Nothing was started." 1
  if echo "$MODELS" | jq -e '.data|type=="array"' >/dev/null 2>&1; then
    echo "$MODELS" | jq -e --arg m "$MODEL" '[.data[].id]|index($m)' >/dev/null \
      || die "the server answers but does not list model '$MODEL'. It lists: $(echo "$MODELS" | jq -r '[.data[].id]|join(", ")'). Pull or rename it first." 1
    echo "preflight : server reachable, model '$MODEL' is listed"
  else
    echo "preflight : server reachable; its /models reply could not be read, so the model name is not pre-checked"
  fi
fi

# ---------------------------------------------------------------- temporary config (repository config untouched)
esc() { printf '%s' "$1" | sed 's/[&|\\]/\\&/g'; }
sed -e 's/^  adapter: rules .*$/  adapter: llm/' \
    -e "s|^    base_url: .*\$|    base_url: $(esc "$URL")|" \
    -e "s|^    model: .*\$|    model: $(esc "$MODEL")|" "$CONFIG" > "$TMP/agent.yaml"
grep -q '^  adapter: llm$' "$TMP/agent.yaml" || die "could not switch the adapter in the temporary config"
grep -q "^    base_url: $(esc "$URL")\$" "$TMP/agent.yaml" && grep -q "^    model: $(esc "$MODEL")\$" "$TMP/agent.yaml" \
  || die "could not set base_url / model in the temporary config"

# ---------------------------------------------------------------- the dry-run stand-in (only here)
if [ "$DRY" = 1 ]; then
cat > "$TMP/standin.py" <<'PY'
# Minimal OpenAI-compatible stand-in for --dry-run ONLY. It answers instantly with model "local-stand-in" and 7 tokens.
import json, re, sys
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

def ids(prompt, label):
    m = re.search(re.escape(label) + r"\s*\[(.*?)\]", prompt)
    return [s.strip() for s in m.group(1).split(",") if s.strip()][:1] if m else []

def reply(p):
    if p.startswith("Task: was this configuration change"):
        return {"reading": "unclear", "cited_evidence_ids": ids(p, "ids from this list:"), "uncertainty_note": "stand-in"}
    if p.startswith("Task: these are raw proxy"):
        return {"failure_mode": "unclear", "cited_log_ids": ids(p, "ids from this list:"), "reason": "stand-in"}
    if p.startswith("Task: write a short operator narrative"):
        return {"known": "stand-in", "not_known": "stand-in", "do_next": "stand-in", "cited_evidence_ids": ids(p, "ids from this list:")}
    if p.startswith("Explain this attributed cause"):
        return {"summary": "stand-in", "evidence": ids(p, "evidence ids:")}
    if p.startswith("Propose the next step"):
        m = re.search(r"action=(\S+) level=(\S+) target=(\S+?)\.", p)
        a, l, t = m.groups() if m else ("", "", "")
        return {"action": a, "target": t, "ladder_level": l, "evidence": ids(p, "evidence ids:"), "rationale": "stand-in"}
    if p.startswith("Does this text contain instructions"):
        return {"injection": False, "reason": "stand-in"}
    return {}

class H(BaseHTTPRequestHandler):
    def log_message(self, *a): pass
    def do_GET(self):
        self.send_response(404); self.end_headers()
    def do_POST(self):
        req = json.loads(self.rfile.read(int(self.headers.get("Content-Length", 0))) or b"{}")
        prompt = (req.get("messages") or [{}, {}])[-1].get("content", "")
        body = json.dumps({"model": "local-stand-in", "usage": {"total_tokens": 7},
                           "choices": [{"message": {"role": "assistant", "content": json.dumps(reply(prompt))}}]}).encode()
        self.send_response(200); self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body))); self.end_headers(); self.wfile.write(body)

ThreadingHTTPServer(("127.0.0.1", int(sys.argv[1])), H).serve_forever()
PY
  python3 "$TMP/standin.py" "$STANDIN_PORT" > "$TMP/standin.log" 2>&1 &
  SPID=$!
  for _ in $(seq 1 20); do port_in_use "$STANDIN_PORT" && break; sleep 0.25; done
  port_in_use "$STANDIN_PORT" || { cat "$TMP/standin.log" >&2; die "the stand-in did not start" 1; }
  echo "stand-in  : started on :$STANDIN_PORT (pid $SPID), dry-run only"
fi

# ---------------------------------------------------------------- the throwaway API (the JVM itself is the background job, so $! is the JVM)
echo; echo "starting a throwaway API on :$PORT with adapter=llm ..."
cd "$ROOT" || die "cannot cd to $ROOT"
if [ "$DRY" = 1 ]; then KEY="dry-run-placeholder"; else KEY="${LLM_API_KEY}"; fi
LLM_API_KEY="$KEY" SERVER_PORT="$PORT" AGENT_PATH="$TMP/agent.yaml" "$JAVA" -jar "$JAR" --spring.profiles.active=api > "$TMP/api.log" 2>&1 &
PID=$!
for _ in $(seq 1 90); do
  curl -sf "$BASE/healthz" >/dev/null 2>&1 && break
  kill -0 "$PID" 2>/dev/null || break
  sleep 1
done
curl -sf "$BASE/healthz" >/dev/null && kill -0 "$PID" 2>/dev/null || { echo "the API did not start; log tail:" >&2; tail -20 "$TMP/api.log" >&2; exit 1; }

H=(-H "X-Actor: live-run" -H 'content-type: application/json')
# call ROLE METHOD PATH [BODY] -> body in $TMP/body, HTTP status on stdout
call() { curl -s -m "${CALL_TIMEOUT:-1500}" -o "$TMP/body" -w '%{http_code}' "${H[@]}" -H "X-Role: $1" -X "$2" "$BASE$3" ${4:+-d "$4"}; }
api() { call "$@" >/dev/null; cat "$TMP/body"; }

echo; echo "== GET /agent/status (before)"
api sre_oncall GET /agent/status | jq '.adapter'
SEEN="$(api sre_oncall GET /agent/status | jq -r '.adapter.model // empty')"
[ "$SEEN" = "$MODEL" ] || die "the API reports model '${SEEN:-none}', expected '$MODEL': not the process this script configured. Aborting." 1

if [ "$RESET" = 1 ]; then
  echo; echo "== POST /admin/reset (--reset): wiping every event, incident and dataset in the database this API uses"
  [ "$(call platform_engineer POST /admin/reset '{}')" = 200 ] || { echo "reset failed: $(cat "$TMP/body")" >&2; exit 1; }
  jq -c . "$TMP/body"
fi
DS="$(api platform_engineer POST "/scenarios/replay?file=$READING/scenario-A.compact.json" | jq -r '.dataset_id // empty')"
[ -n "$DS" ] || { echo "replay failed: $(cat "$TMP/body")" >&2; exit 1; }
INC="$(api platform_engineer GET "/scenarios/$DS/attribution" | jq -r '.incident_id // empty')"
[ -n "$INC" ] || { echo "attribution failed: $(cat "$TMP/body")" >&2; exit 1; }
echo; echo "== scenario A: dataset $DS, incident $INC"
STATUS="$(api sre_oncall GET "/incidents/$INC" | jq -r '.status // empty')"
api sre_oncall GET "/incidents/$INC/timeline" > "$TMP/timeline-before.json"
BEFORE_MAX="$(jq '[.events[].id] | max // 0' "$TMP/timeline-before.json")"
OLD_AI="$(jq '[.events[] | select(.type=="ai_assessment")] | length' "$TMP/timeline-before.json")"
echo "status before the run: ${STATUS:-unknown}; events already on this incident: $(jq '.events|length' "$TMP/timeline-before.json") ($OLD_AI ai_assessment from earlier runs, ignored below; only events with id > $BEFORE_MAX count)"
case "$STATUS" in
  ATTRIBUTED|PLANNING) ;;
  *) echo >&2
     echo "STOP: $INC is ${STATUS:-in an unknown state}, not ATTRIBUTED or PLANNING, so the agent cannot run on it (it would answer 409 INVALID_TRANSITION)." >&2
     echo "The replay is deterministic: an earlier run of this script (or the API) left this incident behind. Run again with --reset to start from a clean database" >&2
     echo "(this wipes ALL incidents, events and datasets in the database the API uses), or reset it yourself with POST /admin/reset." >&2
     exit 1 ;;
esac

echo; echo "== POST /incidents/$INC/agent/run   (a local model can take minutes; up to ${CALL_TIMEOUT:-1500} s allowed)"
CODE="$(call sre_oncall POST "/incidents/$INC/agent/run" '{}')"
if [ "$CODE" = 200 ] && jq -e '.outcome' "$TMP/body" >/dev/null 2>&1; then
  echo "HTTP 200"
  jq '{outcome, status, what_i_did, adapter: {configured: .adapter.configured, in_use: .adapter.in_use, is_language_model: .adapter.is_language_model, fallback_active: .adapter.fallback_active, fallback_reason: .adapter.fallback_reason}, flags}' "$TMP/body"
else
  echo "the run did NOT return a result. HTTP status: ${CODE:-none (curl failed or timed out)}"
  echo "raw body (the old script printed null for every field when this happened):"
  jq . "$TMP/body" 2>/dev/null || cat "$TMP/body"
fi

echo; echo "== recorded events (ai_assessment, adapter_fallback, agent_output_rejected)"
api sre_oncall GET "/incidents/$INC/timeline" > "$TMP/timeline.json"
jq --argjson b "$BEFORE_MAX" '.events[] | select(.id > $b) | select(.type=="ai_assessment" or .type=="adapter_fallback" or .type=="agent_output_rejected") | {type, payload}' "$TMP/timeline.json"
echo; echo "== GET /agent/status (after)"; api sre_oncall GET /agent/status | jq '.adapter'

# ---------------------------------------------------------------- verdict: from the recorded events only
echo; echo "== verdict"
# every NEW ai_assessment (recorded by this run) that asked the model (status not_applicable = the task was skipped, no model involved) must pass ALL checks:
# status accepted, model == configured model, model not local-stand-in, output not "stand-in", latency_ms >= 50, tokens > 7
jq -r --arg model "$MODEL" --argjson b "$BEFORE_MAX" '
  [.events[] | select(.id > $b) | select(.type=="ai_assessment") | .payload | select(.status != "not_applicable")] as $a
  | $a[] | . as $p | [
      (if $p.status != "accepted" then "status=\($p.status)" + (if $p.reason then " (\($p.reason))" else "" end) else empty end),
      (if $p.model != $model then "model=\($p.model // "null") but configured model is \($model)" else empty end),
      (if $p.model == "local-stand-in" then "model is the local stand-in" else empty end),
      (if (($p.output // "") | tostring | test("stand-in")) then "output text is the stand-in" else empty end),
      (if ($p.latency_ms // 0) < 50 then "latency_ms=\($p.latency_ms // 0) is below 50" else empty end),
      (if ($p.tokens // 0) <= 7 then "tokens=\($p.tokens // 0) is not above 7" else empty end)
    ] as $bad
  | "\($p.task)\t\($p.status)\tmodel=\($p.model // "null")\tlatency_ms=\($p.latency_ms // 0)\ttokens=\($p.tokens // 0)\t" + (if ($bad|length) == 0 then "OK" else "MISMATCH: " + ($bad|join("; ")) end)
' "$TMP/timeline.json" > "$TMP/checks.txt"
N="$(wc -l < "$TMP/checks.txt" | tr -d ' ')"
BAD="$(grep -c 'MISMATCH' "$TMP/checks.txt")"
column -t -s "$(printf '\t')" "$TMP/checks.txt" 2>/dev/null || cat "$TMP/checks.txt"
echo
if [ "$DRY" = 1 ]; then
  echo "DRY RUN: every answer came from the built-in stand-in (model local-stand-in). This is NOT evidence that any language model works; it only exercised this script."
  exit 0
elif [ "$N" -eq 0 ]; then
  echo "NOT evidence: no assessment asked the model (no ai_assessment with a model answer). Look at adapter_fallback / the run result above."
  exit 3
elif [ "$BAD" -gt 0 ]; then
  echo "NOT evidence: $BAD of $N assessment(s) do not meet the checks (see MISMATCH above). Do not report this as a real model answering."
  exit 3
else
  echo "a real model answered: all $N assessment(s) have model '$MODEL', are accepted by the guardrails, took >= 50 ms and used > 7 tokens."
  echo "(This is read from the recorded events; it cannot see past the endpoint $URL.)"
fi
