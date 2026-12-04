#!/usr/bin/env bash
# One live run of scenario A with the language model (adapter llm), printing what really happened.
#
#   export LLM_API_KEY=...        # your Gemini key; this script never prints it and never writes it anywhere
#   scripts/live-llm-run.sh
#
# It starts its OWN API process on $PORT (default 8011) from the built jar, with a temporary copy of config/agent.yaml
# whose adapter is llm (the repository config is not touched), replays scenario A, runs the agent once and prints:
#   - /agent/status  (which adapter is really in use, the model, the circuit breaker)
#   - the run result (outcome, adapter, what_i_did)
#   - every ai_assessment, adapter_fallback and agent_output_rejected event of the incident, as recorded
# Whether a model answered or the rules did is read from those events, not assumed. Needs: Postgres up (docker compose up -d db),
# the jar (./mvnw -q package -DskipTests), jq, curl, JDK 21. It adds one dataset and one incident; it does not reset anything.
set -u
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(cd "$HERE/.." && pwd)"
PORT="${PORT:-8011}"
BASE="http://localhost:$PORT"
READING="${READING:-corrected}"
JAR="$ROOT/app/target/app-0.1.0-SNAPSHOT.jar"

[ -n "${LLM_API_KEY:-}" ] || { echo "LLM_API_KEY is not exported in this shell. export it, then run again (the key is read from the environment only)." >&2; exit 2; }
[ -f "$JAR" ] || { echo "no jar at $JAR: run ./mvnw -q package -DskipTests" >&2; exit 2; }
command -v jq >/dev/null && command -v curl >/dev/null || { echo "jq and curl are required" >&2; exit 2; }
export JAVA_HOME="${JAVA_HOME:-$(/usr/libexec/java_home -v 21 2>/dev/null)}"
JAVA="${JAVA_HOME:+$JAVA_HOME/bin/}java"

TMP="$(mktemp -d)"
trap 'kill "${PID:-0}" 2>/dev/null; rm -rf "$TMP"' EXIT
sed 's/^  adapter: rules .*$/  adapter: llm/' "$ROOT/config/agent.yaml" > "$TMP/agent.yaml"
# LLM_BASE_URL (optional) points the run at another OpenAI-compatible endpoint, e.g. a local stand-in for a dry run of this script
[ -n "${LLM_BASE_URL:-}" ] && sed -i.bak "s|^    base_url: .*$|    base_url: $LLM_BASE_URL|" "$TMP/agent.yaml"
grep -q '^  adapter: llm$' "$TMP/agent.yaml" || { echo "could not switch the adapter in the temporary config" >&2; exit 2; }

echo "starting a throwaway API on :$PORT with adapter=llm ..."
( cd "$ROOT" && SERVER_PORT="$PORT" AGENT_PATH="$TMP/agent.yaml" exec "$JAVA" -jar "$JAR" --spring.profiles.active=api > "$TMP/api.log" 2>&1 ) &
PID=$!
for _ in $(seq 1 60); do curl -sf "$BASE/healthz" >/dev/null 2>&1 && break; sleep 1; done
curl -sf "$BASE/healthz" >/dev/null || { echo "the API did not start; log tail:" >&2; tail -20 "$TMP/api.log" >&2; exit 1; }

H=(-H "X-Actor: live-run" -H 'content-type: application/json')
api() { curl -s "${H[@]}" -H "X-Role: $1" -X "$2" "$BASE$3" ${4:+-d "$4"}; }

echo; echo "== GET /agent/status (before)"; api sre_oncall GET /agent/status | jq '.adapter'
DS="$(api platform_engineer POST "/scenarios/replay?file=$READING/scenario-A.compact.json" | jq -r .dataset_id)"
INC="$(api platform_engineer GET "/scenarios/$DS/attribution" | jq -r .incident_id)"
echo; echo "== scenario A: dataset $DS, incident $INC"
echo; echo "== POST /incidents/$INC/agent/run"
RUN="$(api sre_oncall POST "/incidents/$INC/agent/run" '{}')"
echo "$RUN" | jq '{outcome, status, adapter, what_i_did}'
echo; echo "== recorded events (ai_assessment, adapter_fallback, agent_output_rejected)"
api sre_oncall GET "/incidents/$INC/timeline" | jq '.events[] | select(.type=="ai_assessment" or .type=="adapter_fallback" or .type=="agent_output_rejected") | {type, payload}'
echo; echo "== GET /agent/status (after)"; api sre_oncall GET /agent/status | jq '.adapter'
echo; echo "== verdict"
N="$(api sre_oncall GET "/incidents/$INC/timeline" | jq '[.events[] | select(.type=="ai_assessment" and .payload.status=="accepted")] | length')"
if [ "$N" -gt 0 ]; then echo "a language model answered and $N assessment(s) passed the guardrails."
else echo "NO accepted model assessment: either the model did not answer (see adapter_fallback / unavailable above) or its reply was rejected (see agent_output_rejected)."; fi
