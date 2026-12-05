#!/usr/bin/env bash
# B5 demo: resets, replays scenario A, approves, lets the worker run the Git saga, and prints the pull request (id, branch,
# diff), the CI result and the sync event. Run end to end against the built jar.
#
#   scripts/git-remediation-demo.sh              # happy path
#   scripts/git-remediation-demo.sh --fail-ci    # CI fails -> compensation -> ESCALATED (uses a temp copy of config/gitops.yaml)
#
# WIPES the database the API uses (POST /admin/reset) and the managed-config/ sandbox. Starts its OWN API (8021) and worker
# (8023) from the built jar with REMEDIATION_ADAPTER=git, and kills them on exit. Needs: Postgres up, the jar
# (./mvnw -q package -DskipTests), jq, curl, git, python3, JDK 21.
set -u
FAIL_CI=0; [ "${1:-}" = "--fail-ci" ] && FAIL_CI=1
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
PORT="${PORT:-8021}"; WPORT="${WPORT:-8023}"; BASE="http://localhost:$PORT"
JAR="$ROOT/app/target/app-0.1.0-SNAPSHOT.jar"
export JAVA_HOME="${JAVA_HOME:-$(/usr/libexec/java_home -v 21 2>/dev/null)}"
JAVA="${JAVA_HOME:+$JAVA_HOME/bin/}java"
die() { echo "$1" >&2; exit 2; }
busy() { (exec 3<>"/dev/tcp/127.0.0.1/$1") 2>/dev/null; }
[ -f "$JAR" ] || die "no jar: run ./mvnw -q package -DskipTests"
busy "$PORT" && die "port $PORT is busy"; busy "$WPORT" && die "port $WPORT is busy"
TMP="$(mktemp -d)"; PIDS=""
cleanup() { trap - EXIT INT TERM; for p in $PIDS; do kill "$p" 2>/dev/null; done; rm -rf "$TMP"; }
trap cleanup EXIT; trap 'cleanup; exit 130' INT TERM

export REMEDIATION_ADAPTER=git
if [ "$FAIL_CI" = 1 ]; then   # every field name looks like a credential to this copy of the rules: CI must fail
  python3 - "$ROOT/config/gitops.yaml" "$TMP/gitops.yaml" <<'PY'
import re,sys
s=open(sys.argv[1]).read()
open(sys.argv[2],'w').write(re.sub(r'key_patterns:[^\n]*\n\s*- [^\n]*\n','key_patterns:\n        - "."\n',s))
PY
  export GITOPS_PATH="$TMP/gitops.yaml"
  export REMEDIATION_GIT_ROOT="$ROOT/managed-config"   # a relative root would otherwise resolve next to the temp config
fi
(cd "$ROOT" && SERVER_PORT="$PORT" exec "$JAVA" -jar "$JAR" --spring.profiles.active=api >"$TMP/api.log" 2>&1) & PIDS="$PIDS $!"
(cd "$ROOT" && WORKER_PORT="$WPORT" exec "$JAVA" -jar "$JAR" --spring.profiles.active=worker >"$TMP/worker.log" 2>&1) & PIDS="$PIDS $!"
for _ in $(seq 1 60); do [ "$(curl -s -o /dev/null -w '%{http_code}' "$BASE/readyz")" = 200 ] && break; sleep 1; done
[ "$(curl -s -o /dev/null -w '%{http_code}' "$BASE/readyz")" = 200 ] || { tail -20 "$TMP/api.log"; die "API not ready"; }

call() { curl -s -X "$1" -H "X-Actor: demo" -H "X-Role: $2" -H 'content-type: application/json' ${4:+-d "$4"} "$BASE$3"; }
echo "== reset + replay scenario A (adapter: git)"
call POST platform_engineer /admin/reset | jq -c '{reset, sandbox_repositories_removed}'
DS="$(call POST platform_engineer '/scenarios/replay?file=corrected/scenario-A.compact.json' | jq -r .dataset_id)"
INC="$(call GET platform_engineer "/scenarios/$DS/attribution" | jq -r .incident_id)"
PLAN="$(call POST sre_oncall "/incidents/$INC/plans" '{}')"
PID_="$(jq -r .plan_id <<<"$PLAN")"; ACT="$(jq -r '.plan.actions[0].action_id' <<<"$PLAN")"
ACTION="$(jq -r '.plan.actions[0].action' <<<"$PLAN")"; TARGET="$(jq -r '.plan.actions[0].target' <<<"$PLAN")"
echo "incident $INC, plan $PID_, action $ACT ($ACTION on $TARGET)"
call POST sre_oncall "/incidents/$INC/approvals" "{\"plan_id\":\"$PID_\",\"decision\":\"approve\"}" | jq -c '{decision: .decision}'
BODY="{\"plan_id\":\"$PID_\",\"action_id\":\"$ACT\",\"action\":\"$ACTION\",\"target\":\"$TARGET\",\"idempotency_key\":\"demo-$INC\"}"
call POST sre_oncall "/incidents/$INC/actions" "$BODY" | jq -c '{action_status}'
for _ in $(seq 1 60); do ST="$(call GET sre_oncall "/incidents/$INC" | jq -r .status)"; case "$ST" in VERIFYING|ESCALATED|RESOLVED) break;; esac; sleep 1; done
for _ in $(seq 1 15); do call GET sre_oncall "/incidents/$INC/remediation" | jq -e '.labels.verification != "not yet verified"' >/dev/null && break; sleep 1; done   # auto-verify runs just after the status moves
echo "incident status: $ST"
REM="$(call GET sre_oncall "/incidents/$INC/remediation")"
echo "== labels";        jq '.labels | del(.meaning)' <<<"$REM"
echo "== pull request";  jq -r '.pull_requests[0] | "id: \(.id)\nbranch: \(.branch)\nstatus: \(.status)  merge: \(.merge_status)\nrevert commit: \(.commit.revert)\nmerge commit: \(.commit.merge)"' <<<"$REM"
echo "== diff of the revert"; jq -r '.pull_requests[0].diff' <<<"$REM"
echo "== CI result";     jq '.pull_requests[0].ci | {passed, files_checked, checks, violations}' <<<"$REM"
echo "== git events (pr_opened ... sync_applied / remediation_compensated)"
call GET sre_oncall "/incidents/$INC/timeline" | jq -r '.events[] | select(.type|test("^(pr_|ci_|sync_|config_conflict|remediation_)")) | "\(.type): \(.note)"'
echo "== replay of the same action: no second pull request"
call POST sre_oncall "/incidents/$INC/actions" "$BODY" | jq -c '{replayed}'
call GET sre_oncall "/incidents/$INC/remediation" | jq -c '{pull_requests: (.pull_requests|length)}'
echo "== sandbox repository (real git)"
git -C "$ROOT/managed-config/$DS/origin.git" log --oneline --graph --decorate main | head -12
echo "deployed pointer: $(jq -c . "$ROOT/managed-config/$DS/deployed/pointer.json")"
