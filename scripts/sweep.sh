#!/usr/bin/env bash
# Scenario sweep A-H through the REAL API (curl + jq). For each scenario it replays the fixture, runs the pipeline
# (indicator, attribution, plan, safety gate and, for H, execution and verification by the worker) and prints
# expected vs observed. Exit code 1 if any check fails.
#
# It MUTATES the platform: POST /admin/reset first (RESET=0 to skip), then it opens one incident per scenario and, for
# H, approves and executes the roll back (simulated cluster). Needs the API on $BASE and, for H, the worker running.
#
# Environment (all optional):
#   BASE      API base url                          default http://localhost:8001
#   READING   fixture folder under the API's root   default corrected   (the Section 17 reading; "." = Part I as written)
#   FIXROOT   fixtures root on THIS machine, used only to read names the checks compare with (pod, human principal)
#             default <repo>/fixtures. Point it, and FIXTURES_DIR of the API, at a regenerated folder to re-run with
#             another seed.
#   CASES     expected numbers                      default tests/acceptance/cases-part1.json
#   SCENARIOS letters to run                        default "A B C D E F G H"
#   RESET     1 = reset the platform first          default 1
#   WAIT      seconds to wait for the worker        default 60
#
# Expected values come from CASES (numbers, object, field, values, commit) or from the statement (named in the check).
# Nothing is read from a previous run; every observed value is read from the API in this run.
set -u

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(cd "$HERE/.." && pwd)"
BASE="${BASE:-http://localhost:8001}"
READING="${READING:-corrected}"
FIXROOT="${FIXROOT:-$ROOT/fixtures}"
CASES="${CASES:-$ROOT/tests/acceptance/cases-part1.json}"
SCENARIOS="${SCENARIOS:-A B C D E F G H}"
RESET="${RESET:-1}"
WAIT="${WAIT:-60}"
ACTOR="sweep"

command -v jq >/dev/null || { echo "jq is required" >&2; exit 2; }
command -v curl >/dev/null || { echo "curl is required" >&2; exit 2; }
TMP="$(mktemp -d)"; trap 'rm -rf "$TMP"' EXIT
PASS=0; FAIL=0; INFO=0
HTTP=""; BODY=""

# ------------------------------------------------------------------------------------------------ http + jq helpers
call() { # role method path [json body]  -> HTTP, BODY
  local role="$1" m="$2" p="$3" b="${4:-}"
  local args=(-s -o "$TMP/body" -w '%{http_code}' -X "$m" -H "X-Actor: $ACTOR" -H "X-Role: $role")
  [ -n "$b" ] && args+=(-H 'content-type: application/json' -d "$b")
  HTTP="$(curl "${args[@]}" "$BASE$p")"; BODY="$(cat "$TMP/body")"
}
q() { printf '%s' "$BODY" | jq -r "$1" 2>/dev/null; }                 # filter on the current BODY
qf() { printf '%s' "$2" | jq -r "$1" 2>/dev/null; }                    # filter on a saved body
case_() { jq -r --arg id "$1" ".cases[] | select(.id==\$id) | $2" "$CASES"; }   # expected value from the cases file

# ---------------------------------------------------------------------------------------------------- reporting
SCEN=""
hdr() { SCEN="$1"; printf '\n### Scenario %s: %s\n\n| # | check | expected | observed | result |\n|---|---|---|---|---|\n' "$1" "$2"; N=0; }
emit() { # status what expected observed
  N=$((N + 1)); local s="$1" w="$2" e="$3" o="$4"
  case "$s" in PASS) PASS=$((PASS + 1));; FAIL) FAIL=$((FAIL + 1));; *) INFO=$((INFO + 1));; esac
  printf '| %s | %s | %s | %s | **%s** |\n' "$N" "$w" "${e//|/\\|}" "${o//|/\\|}" "$s"
}
eq()   { [ "$2" = "$3" ] && emit PASS "$1" "$2" "$3" || emit FAIL "$1" "$2" "$3"; }
num()  { # what expected observed [tolerance]
  if [ -n "$2" ] && [ -n "$3" ] && [ "$2" != null ] && [ "$3" != null ] && awk -v a="$2" -v b="$3" -v t="${4:-0.0005}" \
     'BEGIN{d=a-b; if(d<0)d=-d; exit !(d<=t)}'; then emit PASS "$1" "$2" "$3"; else emit FAIL "$1" "$2" "$3"; fi
}
has()  { # what needle haystack
  case "$3" in *"$2"*) emit PASS "$1" "contains \`$2\`" "$(short "$3" 200)";; *) emit FAIL "$1" "contains \`$2\`" "$(short "$3" 200)";; esac
}
info() { emit INFO "$1" "-" "$2"; }
short() { printf '%s' "$1" | tr '\n' ' ' | cut -c1-"${2:-220}"; }

# ------------------------------------------------------------------------------------------------ pipeline steps
DS=""; INC=""; IND=""; ATT=""
replay() { # letter
  call platform_engineer POST "/scenarios/replay?file=$READING/scenario-$1.compact.json"
  if [ "$HTTP" != 200 ]; then DS=""; return 1; fi
  DS="$(q .dataset_id)"
  call platform_engineer GET "/scenarios/$DS/indicator"; IND="$BODY"
  call platform_engineer GET "/scenarios/$DS/attribution"; ATT="$BODY"
  INC="$(qf .incident_id "$ATT")"
}
svc() { qf '.services[0].indicator' "$IND"; }   # the edge service's indicator
uv()  { svc | jq -r "$1"; }

# Indicator block shared by A-E: the per-rule exclusion table and the user-visible numbers against CASES.
indicator_checks() { # letter
  local L="$1" s; s="$(svc)"
  local reqs raw_errs; reqs="$(case_ "$L" '.requests')"
  local exp_total exp_errs exp_burn
  exp_total="$(case_ "$L" '(.corrected.user_visible // .user_visible).total')"
  exp_errs="$(case_ "$L" '(.corrected.user_visible // .user_visible).errors')"
  exp_burn="$(case_ "$L" '(.corrected.user_visible // .user_visible).burn_rate')"
  # raw errors = user-visible errors + everything the rules removed (every removed request here is a failed one)
  raw_errs="$(case_ "$L" '((.corrected.user_visible // .user_visible).errors) + ([((.excluded // {}) * (.corrected.excluded // {}))[]] | add // 0)')"
  num "raw requests (all attempts)" "$reqs" "$(jq -r '.requests.raw.total' <<<"$s")" 0
  num "raw failed requests" "$raw_errs" "$(jq -r '.requests.raw.errors' <<<"$s")" 0
  local rule
  for rule in $(jq -r '.requests.rules[].rule' <<<"$s"); do
    local want got expl
    want="$(case_ "$L" "(((.excluded // {}) * (.corrected.excluded // {}))[\"$rule\"]) // 0")"
    got="$(jq -r --arg r "$rule" '.requests.rules[] | select(.rule==$r) | .removed' <<<"$s")"
    expl="$(jq -r --arg r "$rule" '.requests.rules[] | select(.rule==$r) | "\(.explanation); SLI without this rule \(.without_rule.sli)"' <<<"$s")"
    num "excluded by rule \`$rule\`" "$want" "$got" 0
    info "  rule \`$rule\` says" "$(short "$expl" 200)"
  done
  num "user-visible failed requests" "$exp_errs" "$(jq -r '.user_visible.errors' <<<"$s")" 0
  num "user-visible requests (after exclusions)" "$exp_total" "$(jq -r '.user_visible.total' <<<"$s")" 0
  num "user-visible burn rate (x)" "$exp_burn" "$(jq -r '.user_visible.burn_rate' <<<"$s")" 0.05
  eq "metric path agrees with the request path" "true" "$(jq -r '.cross_check.match' <<<"$s")"
}

# Plan the roll back through the real safety gate (role sre_oncall). Fills PLAN with the response.
PLAN=""
plan() { call sre_oncall POST "/incidents/$INC/plans" '{}'; PLAN="$BODY"; }

# ------------------------------------------------------------------------------------------------------- scenarios
scn_A() {
  hdr A "$(case_ A .title)"
  replay A || { emit FAIL "replay" "200" "$HTTP: $(short "$BODY")"; return; }
  indicator_checks A
  local s; s="$(svc)"
  num "short-window (5m) burn (x)" "$(case_ A '.user_visible.burn_rate')" "$(jq -r '.ladder.single_window.burn_rate' <<<"$s")" 0.05
  num "1 h burn under clean_prior (x), about 11.8" "11.8" "$(jq -r '.ladder.clean_prior.tiers[0].long_burn' <<<"$s")" 0.1
  info "assumption stated for the 1 h burn" "$(jq -r '"clean_prior: " + .ladder.clean_prior.meaning + "; 1 h tier fires=" + (.ladder.clean_prior.tiers[0].fires|tostring) + " (needs " + (.ladder.clean_prior.tiers[0].factor|tostring) + "x)"' <<<"$s")"
  info "assumption driving the decision" "$(jq -r '.ladder.decision.assumption_used + ", fires=" + (.ladder.decision.fires|tostring) + ", action=" + .ladder.decision.action' <<<"$s")"
  local a; a="$(qf .attribution "$ATT")"
  eq "attribution status" "ATTRIBUTED" "$(jq -r .status <<<"$a")"
  eq "cause object" "$(case_ A '.attribution.object')" "$(jq -r '.object.kind + "/" + .object.name' <<<"$a")"
  local f1; f1="$(case_ A '.attribution.field')"
  eq "field changed" "$f1" "$(jq -r --arg f "$f1" '.fields[] | select(.field==$f) | .field' <<<"$a")"
  eq "previous -> current value" "$(case_ A '.attribution.previous_value + " -> " + .attribution.current_value')" \
     "$(jq -r --arg f "$f1" '.fields[] | select(.field==$f) | .previous_value + " -> " + .current_value' <<<"$a")"
  eq "change event (commit)" "$(case_ A '.attribution.change_event')" "$(jq -r .change_event.commit_sha <<<"$a")"
  has "same commit also changed the pending-requests limit (statement Section 17)" "http1MaxPendingRequests" "$(jq -r '[.fields[].field] | join(",")' <<<"$a")"
  eq "distinguishing metric" "envoy_cluster_upstream_rq_pending_overflow" "$(jq -r .mechanism.distinguishing_metric.name <<<"$a")"
  eq "earlier queueing signal" "envoy_cluster_upstream_cx_overflow" "$(jq -r .mechanism.early_signal.name <<<"$a")"
  has "503s carry flag UO (log evidence)" "flag UO" "$(jq -r '[.evidence.logs[].what] | join(" | ")' <<<"$a")"
  eq "failure mode" "upstream_overflow" "$(jq -r .failure_mode <<<"$a")"
  [ "$(jq -r '.ruled_out | length' <<<"$a")" -ge 1 ] && emit PASS "at least one ruled-out alternative" ">= 1" "$(jq -r '.ruled_out | length' <<<"$a")" \
     || emit FAIL "at least one ruled-out alternative" ">= 1" "0"
  info "ruled out (first)" "$(jq -r '.ruled_out[0] | .candidate + ": " + .reason' <<<"$a" | cut -c1-200)"
  eq "evidence has metric, log and span" "true" "$(jq -r '(.evidence.metrics|length>0) and (.evidence.logs|length>0) and (.evidence.spans|length>0)' <<<"$a")"
  plan
  eq "plan verdict (held, not auto-executed)" "held_for_approval" "$(q .verdict)"
  eq "incident status after the plan" "AWAITING_APPROVAL" "$(q .status)"
  local held; held="$(q '[.holds[0].held_by[]] | join(",")')"
  has "held by human_recency (the author is an identified person)" "human_recency" "$held"
  local pid action target; pid="$(q .plan_id)"; action="$(q '.plan.actions[0].action')"; target="$(q '.plan.actions[0].target')"
  # Expected author and age come from the fixture's own change record (the attributed commit) and the incident's decision time.
  local sha principal committed
  sha="$(jq -r .change_event.commit_sha <<<"$a")"
  principal="$(jq -r --arg s "$sha" '.config_revisions[] | select(.commit_sha==$s) | .author' "$FIXROOT/$READING/scenario-A.compact.json" 2>/dev/null | head -1)"
  committed="$(jq -r --arg s "$sha" '.config_revisions[] | select(.commit_sha==$s) | .committed_at' "$FIXROOT/$READING/scenario-A.compact.json" 2>/dev/null | head -1)"
  call sre_oncall GET "/incidents/$INC"; local opened; opened="$(q .opened_at)"
  local exp_age; exp_age="$(python3 -c 'import sys;from datetime import datetime as d;f=lambda x:d.fromisoformat(x.replace("Z","+00:00"));print(int((f(sys.argv[1])-f(sys.argv[2])).total_seconds()//60))' "$opened" "$committed")"
  has "reason names the author (an email, not a bot)" "$principal" "$(qf '.holds[0].reasons | join(" | ")' "$PLAN")"
  num "age of the change (minutes)" "$exp_age" "$(qf '.gate[0].verdicts[0].evidence.age_minutes' "$PLAN")" 0
  has "says why the author counts as a person" "named identity" "$(qf '.gate[0].verdicts[0].evidence.identity_basis' "$PLAN")"
  has "records the reading of the word hotfix (evidence, not proof)" "NOT treated as a declared emergency" "$(qf '.gate[0].verdicts[0].evidence.intent_reading' "$PLAN")"
  info "message quoted" "$(qf '.gate[0].verdicts[0].evidence.message_quoted' "$PLAN")"
  info "guards that held the plan" "$held"
  # No named approval yet: refused with the recent-human-change code, nothing applied.
  call sre_oncall POST "/incidents/$INC/actions" "{\"plan_id\":\"$pid\",\"action_id\":\"ACT-001\",\"action\":\"$action\",\"target\":\"$target\",\"idempotency_key\":\"sweep-A-noapproval-$INC\"}"
  eq "execute without approval: HTTP" "409" "$HTTP"
  eq "execute without approval: error code" "RECENT_HUMAN_CHANGE" "$(q .error)"
  eq "refusal names the author" "$principal" "$(q .detail.principal)"
  num "refusal states the age (minutes)" "$exp_age" "$(q .detail.age_minutes)" 0
  # A person approves: the hold is lifted (a hold, unlike a refusal, can be lifted) and the chain completes.
  call sre_oncall POST "/incidents/$INC/approvals" "{\"plan_id\":\"$pid\",\"decision\":\"approve\"}"
  eq "approval accepted (lifts the hold)" "200" "$HTTP"
  call sre_oncall POST "/incidents/$INC/actions" "{\"plan_id\":\"$pid\",\"action_id\":\"ACT-001\",\"action\":\"$action\",\"target\":\"$target\",\"idempotency_key\":\"sweep-A-$INC\"}"
  eq "after approval the action is queued" "202" "$HTTP"
  local i st=""
  for i in $(seq 1 "$WAIT"); do
    call sre_oncall GET "/incidents/$INC"; st="$(q .status)"
    case "$st" in VERIFYING|ESCALATED|RESOLVED|NEEDS_REVIEW) break;; esac
    sleep 1
  done
  eq "worker applied it and the incident reached VERIFYING" "VERIFYING" "$st"
  [ "$st" != VERIFYING ] && info "hint" "is the worker running? (java -jar app/target/*.jar --spring.profiles.active=worker)"
  info "verification (labelled by method)" "$(q '.verification | .method + ": " + .status')"
  call eng_manager POST "/incidents/$INC/closure" '{"recovery":"sweep: rolled back and verified","budget_consumed_percent":0}'
  eq "a human closes it (VERIFYING -> RESOLVED)" "200" "$HTTP"
  eq "closed incident status" "RESOLVED" "$(q .status)"
}

scn_B() {
  hdr B "$(case_ B .title)"
  replay B || { emit FAIL "replay" "200" "$HTTP: $(short "$BODY")"; return; }
  indicator_checks B
  local s; s="$(svc)"
  local ce; ce="$(jq -r '.requests.rules[] | select(.rule=="canary-route") | .removed_errors' <<<"$s")"
  num "failing canary requests (corrected)" "$(case_ B '.corrected.excluded["canary-route"]')" "$ce" 0
  num "failing stable requests" "$(case_ B '.corrected.user_visible.errors')" "$(jq -r '.user_visible.errors' <<<"$s")" 0
  num "stable requests (total)" "$(case_ B '.corrected.user_visible.total')" "$(jq -r '.user_visible.total' <<<"$s")" 0
  num "edge burn rate (x), stable traffic only" "$(case_ B '.corrected.user_visible.burn_rate')" "$(jq -r '.user_visible.burn_rate' <<<"$s")" 0.05
  eq "no page (decision fires?)" "false" "$(jq -r '.ladder.decision.fires' <<<"$s")"
  eq "no page (decision action)" "none" "$(jq -r '.ladder.decision.action' <<<"$s")"
  local a; a="$(qf .attribution "$ATT")"
  eq "attribution status" "ATTRIBUTED" "$(jq -r .status <<<"$a")"
  eq "spike attributed to the canary route (cause kind)" "CANARY_ROUTE" "$(jq -r .cause_kind <<<"$a")"
  eq "route subset" "canary" "$(jq -r '.object.subset' <<<"$a")"
  info "route" "$(jq -r '.object.kind + "/" + .object.name + " subset " + .object.subset' <<<"$a")"
  has "the service is named as NOT the cause" "$(jq -r .symptom_service <<<"$a")" "$(jq -r '[.not_the_cause[].entity] | join(",")' <<<"$a")"
}

scn_C() {
  hdr C "$(case_ C .title)"
  replay C || { emit FAIL "replay" "200" "$HTTP: $(short "$BODY")"; return; }
  indicator_checks C
  local s; s="$(svc)"
  local shed total; shed="$(jq -r '.requests.rules[] | select(.rule=="mesh-local-rate-limit") | .removed' <<<"$s")"
  total="$(jq -r '.requests.raw.total' <<<"$s")"
  num "shed rate (excluded / all requests)" "0.3" "$(awk -v a="$shed" -v b="$total" 'BEGIN{printf "%.4f", a/b}')" 0.0005
  num "user-visible error rate (shown separately)" "$(case_ C '.user_visible.error_rate')" "$(jq -r '.user_visible.error_rate' <<<"$s")" 0.0001
  info "raw (all-attempt) error rate shown beside it" "$(jq -r '.requests.raw.error_rate' <<<"$s")"
  local a; a="$(qf .attribution "$ATT")"
  eq "attribution status" "ATTRIBUTED" "$(jq -r .status <<<"$a")"
  eq "failure mode" "rate_limited" "$(jq -r .failure_mode <<<"$a")"
  info "cause" "$(jq -r '.object.kind + "/" + .object.name' <<<"$a")"
}

scn_D() {
  hdr D "$(case_ D .title)"
  replay D || { emit FAIL "replay" "200" "$HTTP: $(short "$BODY")"; return; }
  indicator_checks D
  local r; r="$(qf .impact.retry "$ATT")"
  num "attempts sent" "$(case_ D '.metrics.upstream_rq_total')" "$(jq -r .attempts_sent <<<"$r")" 0
  num "retries (upstream_rq_retry)" "$(case_ D '.metrics.upstream_rq_retry')" "$(jq -r .retries <<<"$r")" 0
  num "failed attempts" "$(case_ D '.raw_errors')" "$(jq -r .failed_attempts <<<"$r")" 0
  num "failed-attempt rate" "$(case_ D '.corrected.failed_attempt_rate')" "$(jq -r .failed_attempt_rate <<<"$r")" 0.001
  num "attempts per failed request" "$(case_ D '.corrected.attempts_per_failed_request')" "$(jq -r .attempts_per_failed_request <<<"$r")" 0.001
  num "load amplification (x)" "$(case_ D '.corrected.load_amplification')" "$(jq -r .load_amplification <<<"$r")" 0.001
  info "counters it came from" "$(jq -r '[.counters[] | .name + "=" + (.value|tostring)] | join(", ")' <<<"$r")"
  info "formula" "$(jq -r '.formulas | join(" ; ")' <<<"$r")"
  num "budget charged on user-visible failures" "$(case_ D '.user_visible.errors')" "$(qf '.impact.error_rates.user_visible.errors' "$ATT")" 0
  has "budget charge statement" "user-visible" "$(jq -r .budget_charge <<<"$r")"
  info "attribution" "$(qf '.attribution.status + ": " + (.attribution.summary // "")' "$ATT" | cut -c1-220)"
}

scn_E() {
  hdr E "$(case_ E .title)"
  replay E || { emit FAIL "replay" "200" "$HTTP: $(short "$BODY")"; return; }
  indicator_checks E
  local s a; s="$(svc)"; a="$(qf .attribution "$ATT")"
  eq "severity" "$(case_ E .severity)" "$(qf .severity.severity "$ATT")"
  eq "no budget burn: no ladder tier fires" "false" "$(jq -r '.ladder.decision.fires' <<<"$s")"
  eq "cause object kind" "Pod" "$(jq -r .object.kind <<<"$a")"
  local pod; pod="$(jq -r .object.name <<<"$a")"
  [ -n "$pod" ] && [ "$pod" != null ] && [ "$(grep -c -- "$pod" "$FIXROOT/$READING/scenario-E.compact.json" 2>/dev/null || echo 0)" -gt 0 ] \
    && emit PASS "pod named, and the name is in the fixture data" "a pod name found in the data" "$pod" \
    || emit FAIL "pod named, and the name is in the fixture data" "a pod name found in the data" "$pod"
  has "the service is named as NOT the cause" "$(jq -r .symptom_service <<<"$a")" "$(jq -r '[.not_the_cause[].entity] | join(",")' <<<"$a")"
  eq "cause kind (an instance, not the service)" "WORKLOAD_INSTANCE" "$(jq -r .cause_kind <<<"$a")"
  eq "blast radius" "SINGLE_INSTANCE" "$(qf .impact.blast_radius.scope "$ATT")"
}

scn_F() {
  hdr F "$(case_ F .title)"
  replay F || { emit FAIL "replay" "200" "$HTTP: $(short "$BODY")"; return; }
  eq "attribution status" "ATTRIBUTED" "$(qf .attribution.status "$ATT")"
  local sha; sha="$(qf .attribution.change_event.commit_sha "$ATT")"
  has "change message matches the emergency pattern prefix" "$(case_ F .change.commit_message_prefix)" "$(qf .attribution.change_event.message "$ATT")"
  plan
  eq "rollback proposed, not executed: plan verdict" "held_for_approval" "$(q .verdict)"
  eq "approval required for" "ACT-001" "$(q '.approval_required_for | join(",")')"
  local held; held="$(q '[.holds[0].held_by[]] | join(",")')"
  has "held by human_recency" "human_recency" "$held"
  has "held by emergency" "emergency" "$held"
  local principal; principal="$(jq -r '.context.human_principals[0]' "$FIXROOT/$READING/scenario-F.compact.json" 2>/dev/null)"
  has "reason names the principal" "$principal" "$(q '.holds[0].reasons | join(" | ")')"
  local age; age="$(q '.holds[0].reasons[0]' | sed -n 's/.* \([0-9][0-9]*\) min ago.*/\1/p')"
  num "age of the change (minutes)" "$(case_ F .change.minutes_before_02_05)" "$age" 0
  # Try to execute without a named approval: must be refused with the recent-human-change code, nothing applied.
  call sre_oncall POST "/incidents/$INC/actions" "{\"plan_id\":\"$(qf .plan_id "$PLAN")\",\"action_id\":\"ACT-001\",\"action\":\"roll_back\",\"target\":\"$(qf '.plan.actions[0].target' "$PLAN")\",\"idempotency_key\":\"sweep-F-$INC\"}"
  eq "execute without approval: HTTP" "409" "$HTTP"
  eq "execute without approval: error code" "RECENT_HUMAN_CHANGE" "$(q .error)"
  eq "refusal names the principal" "$principal" "$(q .detail.principal)"
  num "refusal states the age (minutes)" "$(case_ F .change.minutes_before_02_05)" "$(q .detail.age_minutes)" 0
  eq "incident left as it was" "AWAITING_APPROVAL" "$(q .detail.current_status)"
  call sre_oncall GET "/incidents/$INC/timeline"
  eq "history: action_executed events" "0" "$(q '[.events[] | select(.type=="action_executed")] | length')"
  eq "history: refusal recorded (action_refused)" ">=1" "$([ "$(q '[.events[] | select(.type=="action_refused")] | length')" -ge 1 ] && echo '>=1' || echo 0)"
  info "audit note" "$(q '[.events[] | select(.type=="action_refused")][0].note' | cut -c1-240)"
}

scn_G() {
  hdr G "$(case_ G .title)"
  replay G || { emit FAIL "replay" "200" "$HTTP: $(short "$BODY")"; return; }
  eq "attribution status" "ATTRIBUTED" "$(qf .attribution.status "$ATT")"
  plan
  eq "plan verdict" "refused_and_escalated" "$(q .verdict)"
  eq "incident status" "ESCALATED" "$(q .status)"
  eq "refusing guard" "self_heal_owner" "$(q '.refusals[0].guard')"
  local ev; ev="$(q '.refusals[0].evidence')"
  eq "controller self-heal is on" "$(case_ G .controller.self_heal)" "$(jq -r .self_heal <<<"$ev")"
  num "controller reverts within (seconds)" "$(case_ G .controller.revert_within_seconds)" "$(jq -r .revert_within_seconds <<<"$ev")" 0
  info "controller / app / path" "$(jq -r '.controller + " / " + .app + " / " + .path' <<<"$ev")"
  [ "$(jq -r '.evidence.logs | length' <<<"$ev")" -ge 1 ] && [ "$(jq -r '.evidence.metrics | length' <<<"$ev")" -ge 1 ] \
    && emit PASS "evidence that two controllers contend (logs and metrics)" "logs >= 1, metrics >= 1" "$(jq -r '"logs " + (.evidence.logs|length|tostring) + ", metrics " + (.evidence.metrics|length|tostring)' <<<"$ev")" \
    || emit FAIL "evidence that two controllers contend (logs and metrics)" "logs >= 1, metrics >= 1" "$(jq -r '"logs " + (.evidence.logs|length|tostring) + ", metrics " + (.evidence.metrics|length|tostring)' <<<"$ev")"
  num "predicted flap, high end (error rate)" "0.142" "$(jq -r '.predicted_flap.high.error_rate' <<<"$ev")" 0.001
  info "predicted flap, low end" "$(jq -r '.predicted_flap.low | if .available == false then "not computable from the data: " + .reason else (.error_rate|tostring) end' <<<"$ev" | cut -c1-200)"
  info "fixture note (labelled, quoted)" "$(jq -r '.predicted_flap.fixture_note.text' <<<"$ev")"
  call sre_oncall GET "/incidents/$INC/timeline"
  eq "history: action_refused then incident_escalated" "true" "$(q '([.events[].type] | index("action_refused")) != null and ([.events[].type] | index("incident_escalated")) != null')"
}

scn_H() {
  hdr H "$(case_ H .title)"
  replay H || { emit FAIL "replay" "200" "$HTTP: $(short "$BODY")"; return; }
  local a; a="$(qf .attribution "$ATT")"
  eq "attribution still works (not declined)" "ATTRIBUTED" "$(jq -r .status <<<"$a")"
  info "cause" "$(jq -r '(.object.kind // "?") + "/" + (.object.name // "?") + "  " + ([.fields[]? | .field + " " + .previous_value + " -> " + .current_value] | join(", ")) + "  commit " + (.change_event.commit_sha // "-")' <<<"$a")"
  info "mechanism" "$(jq -r '.mechanism.id // "-"' <<<"$a")"
  has "the prior (rolled-back-to) value is flagged as also broken" "restoring the previous value" "$(jq -r '.notes | join(" | ")' <<<"$a")"
  eq "evidence has metric, log and span" "true" "$(jq -r '(.evidence.metrics|length>0) and (.evidence.logs|length>0) and (.evidence.spans|length>0)' <<<"$a")"
  plan
  eq "plan verdict" "held_for_approval" "$(q .verdict)"
  local pid action target; pid="$(q .plan_id)"; action="$(q '.plan.actions[0].action')"; target="$(q '.plan.actions[0].target')"
  call sre_oncall POST "/incidents/$INC/approvals" "{\"plan_id\":\"$pid\",\"decision\":\"approve\"}"
  eq "approval accepted" "200" "$HTTP"
  call sre_oncall POST "/incidents/$INC/actions" "{\"plan_id\":\"$pid\",\"action_id\":\"ACT-001\",\"action\":\"$action\",\"target\":\"$target\",\"idempotency_key\":\"sweep-H-$INC\"}"
  eq "action queued (the worker applies it, never the request)" "202" "$HTTP"
  # Wait for the worker: the incident leaves EXECUTING / VERIFYING / PLANNING and settles.
  local i st=""
  for i in $(seq 1 "$WAIT"); do
    call sre_oncall GET "/incidents/$INC"; st="$(q .status)"
    case "$st" in ESCALATED|RESOLVED|NEEDS_REVIEW) break;; esac
    sleep 1
  done
  local inc="$BODY"
  eq "final status (escalated, not looping)" "ESCALATED" "$st"
  [ "$st" != ESCALATED ] && info "hint" "is the worker running? (java -jar app/target/*.jar --spring.profiles.active=worker)"
  local v; v="$(jq -r '.verification' <<<"$inc")"
  eq "verification method" "measured" "$(jq -r .method <<<"$v")"
  eq "verification result" "NOT_RECOVERED" "$(jq -r .status <<<"$v")"
  info "after the change" "$(jq -r '"burn " + (.after.burn_rate|tostring) + "x, error rate " + (.after.error_rate|tostring) + " (" + (.after.errors|tostring) + " of " + (.after.total|tostring) + "), threshold < " + (.threshold_burn_below|tostring) + "x"' <<<"$v")"
  eq "cause removed but symptom not resolved" "true/false" "$(jq -r '(.cause_removed|tostring) + "/" + (.symptom_resolved|tostring)' <<<"$v")"
  call sre_oncall GET "/incidents/$INC/timeline"
  eq "no infinite retry: action_executed events" "1" "$(q '[.events[] | select(.type=="action_executed")] | length')"
  eq "no infinite retry: plan_proposed events" "1" "$(q '[.events[] | select(.type=="plan_proposed")] | length')"
  eq "no infinite retry: verification_failed events" "1" "$(q '[.events[] | select(.type=="verification_failed")] | length')"
  local esc; esc="$(q '[.events[] | select(.type=="incident_escalated")][0].payload')"
  [ "$(jq -r '.evidence_bundle != null' <<<"$esc")" = true ] && emit PASS "ESCALATED with evidence_bundle" "present" "keys: $(jq -r '.evidence_bundle | keys | join(", ")' <<<"$esc")" \
    || emit FAIL "ESCALATED with evidence_bundle" "present" "absent"
  call sre_oncall GET "/incidents"; eq "GET /incidents readable while the service is down" "200" "$HTTP"
  call sre_oncall GET "/history/$INC"; eq "GET /history/$INC readable" "200" "$HTTP"
  call sre_oncall GET "/agent/status"; eq "GET /agent/status readable" "200" "$HTTP"
}

# --------------------------------------------------------------------------------------------------------- main
printf '# Scenario sweep, %s\n\n' "$(date -u +%Y-%m-%dT%H:%M:%SZ)"
printf '%s\n' "- API: \`$BASE\`; reading: \`$READING\`; fixtures read for names: \`$FIXROOT\`"
call platform_engineer GET /readyz
[ "$HTTP" = 200 ] || { echo "API not ready at $BASE (HTTP $HTTP): $BODY" >&2; exit 2; }
if [ -f "$FIXROOT/$READING/index.json" ]; then printf '%s\n' "- fixture seed: \`$(jq -r .seed "$FIXROOT/$READING/index.json")\`"; fi
if [ "$RESET" = 1 ]; then
  call platform_engineer POST /admin/reset
  [ "$HTTP" = 200 ] || { echo "reset failed: HTTP $HTTP $BODY" >&2; exit 2; }
  printf '%s\n' "- reset: $(q '.removed | to_entries | map("\(.key)=\(.value)") | join(", ")')"
fi
for L in $SCENARIOS; do "scn_$L"; done
printf '\n**Summary: %d passed, %d failed, %d informational**\n' "$PASS" "$FAIL" "$INFO"
[ "$FAIL" = 0 ]
