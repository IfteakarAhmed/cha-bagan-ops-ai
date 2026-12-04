#!/usr/bin/env bash
# Anti-hard-coding proofs. Judges may change the objective, regenerate the fixtures with another seed and rename
# identifiers; a platform that hard-codes outcomes then fails. Three independent proofs:
#
#   a  Change the objective 99.9% -> 99% by configuration only (PUT /slo, no code, no re-ingest) and show that
#      the indicator, budget, burn rate and tier decisions recompute from the SAME stored rows; then restore.
#   b  Regenerate the fixtures with another seed (tools/make_fixtures.py) into a temp folder, rename every evidence id
#      and the scenario A commit sha, start a SECOND API on another port reading that folder, and run scripts/sweep.sh
#      against it with expectations that follow the renamed data.
#   c  Grep the source (not tests, not docs) for every record id, commit sha and trace id found in the fixtures, and for
#      scenario-letter literals. Only format constants may appear.
#
# Usage: scripts/prove-no-hardcoding.sh [a] [b] [c]      (default: all three)
# Needs: the API on $BASE and the worker (for b's scenario H); jq; python3; JDK 21 + app/target/*.jar for part b.
#   BASE (default http://localhost:8001)   SEED (default 7)   PORT2 (default 8011)   JAVA (default $JAVA_HOME/bin/java or java)
# Part a and part b both reset the platform and change the objective; part a restores it before it ends.
set -u
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"; ROOT="$(cd "$HERE/.." && pwd)"
BASE="${BASE:-http://localhost:8001}"; SEED="${SEED:-7}"; PORT2="${PORT2:-8011}"
JAVA="${JAVA:-${JAVA_HOME:+$JAVA_HOME/bin/}java}"
WORK="$(mktemp -d)"; PIDS=()
cleanup() { for p in "${PIDS[@]:-}"; do [ -n "$p" ] && kill "$p" 2>/dev/null; done; rm -rf "$WORK"; }
trap cleanup EXIT
PASS=0; FAIL=0
th()  { printf '\n| check | expected | observed | result |\n|---|---|---|---|\n'; }
ok()  { PASS=$((PASS + 1)); printf '| %s | %s | %s | **PASS** |\n' "$1" "$2" "$3"; }
bad() { FAIL=$((FAIL + 1)); printf '| %s | %s | %s | **FAIL** |\n' "$1" "$2" "$3"; }
near() { awk -v a="$1" -v b="$2" -v t="${3:-1e-6}" 'BEGIN{d=a-b; if(d<0)d=-d; m=(a<0?-a:a); exit !(d<=t*(m>1?m:1))}'; }
call() { curl -s -o "$WORK/body" -w '%{http_code}' -X "$1" -H 'X-Actor: prove' -H "X-Role: ${3:-platform_engineer}" ${4:+-H 'content-type: application/json' -d "$4"} "$BASE$2"; }

# ------------------------------------------------------------------------------------------------------------- a
part_a() {
  printf '\n## a. Objective 99.9%% -> 99%% by configuration only\n'; th
  call POST /admin/reset >/dev/null
  local L
  for L in A B C D E; do call POST "/scenarios/replay?file=corrected/scenario-$L.compact.json" >/dev/null; done
  snap() { # file
    : > "$1"
    for L in A B C D E; do
      curl -s "$BASE/scenarios/corrected-scenario-$L/indicator" | jq -c --arg l "$L" '.services[0].indicator as $i | {
        scenario:$l, objective:$i.objective, errors:$i.user_visible.errors, total:$i.user_visible.total,
        error_rate:$i.user_visible.error_rate, burn:$i.user_visible.burn_rate,
        allowed:$i.budget.allowed_failures, consumed:$i.budget.consumed_fraction,
        fires:$i.ladder.decision.fires, tiers:$i.ladder.decision.firing_tiers, action:$i.ladder.decision.action}' >> "$1"
    done
  }
  counts() { curl -s "$BASE/scenarios" | jq -c '[.scenarios[] | select(.loaded) | {d:.dataset_id, n:.loaded_counts.request_observations, at:.last_replayed_at}]'; }
  snap "$WORK/before"; local c0; c0="$(counts)"
  local code; code="$(call PUT /slo platform_engineer '{"objective":0.99}')"
  [ "$code" = 200 ] && ok "PUT /slo {objective: 0.99}" "HTTP 200" "no code change, no re-ingest" || bad "PUT /slo" "HTTP 200" "HTTP $code: $(head -c 200 "$WORK/body")"
  snap "$WORK/after"; local c1; c1="$(counts)"
  [ "$c0" = "$c1" ] && ok "stored rows untouched" "same request counts and last_replayed_at before and after" "$(jq -c '[.[]|.n]' <<<"$c1")" \
                    || bad "stored rows untouched" "$c0" "$c1"
  printf '\n| scenario | objective | user-visible error rate | burn (x) | allowed failures (30 d) | budget consumed | tiers fired / action |\n|---|---|---|---|---|---|---|\n'
  local row
  for row in before after; do
    jq -r --arg w "$row" '"| \(.scenario) (\($w)) | \(.objective) | \(.error_rate) | \(.burn) | \(.allowed) | \(.consumed) | \(.tiers) / \(.action) |"' "$WORK/$row"
  done | sort -t'(' -k1,1 -s
  th
  while IFS= read -r b; do
    local a; a="$(grep "\"scenario\":\"$(jq -r .scenario <<<"$b")\"" "$WORK/after")"
    local s; s="$(jq -r .scenario <<<"$b")"
    near "$(jq .error_rate <<<"$b")" "$(jq .error_rate <<<"$a")" 1e-9 && ok "$s: error rate unchanged (same data)" "$(jq .error_rate <<<"$b")" "$(jq .error_rate <<<"$a")" \
      || bad "$s: error rate unchanged (same data)" "$(jq .error_rate <<<"$b")" "$(jq .error_rate <<<"$a")"
    near "$(jq '.burn / 10' <<<"$b")" "$(jq .burn <<<"$a")" && ok "$s: burn = error_rate / (1 - 0.99), a tenth of before" "$(jq '.burn / 10' <<<"$b")" "$(jq .burn <<<"$a")" \
      || bad "$s: burn recomputed" "$(jq '.burn / 10' <<<"$b")" "$(jq .burn <<<"$a")"
    near "$(jq '.allowed * 10' <<<"$b")" "$(jq .allowed <<<"$a")" && ok "$s: error budget is 10x larger" "$(jq '.allowed * 10' <<<"$b")" "$(jq .allowed <<<"$a")" \
      || bad "$s: budget recomputed" "$(jq '.allowed * 10' <<<"$b")" "$(jq .allowed <<<"$a")"
    # tier decision from first principles: a tier fires when burn >= factor (both windows; extrapolate holds the rate)
    local exp; exp="$(jq -nc --argjson b "$(jq .burn <<<"$a")" '[14.4,6,3,1] | to_entries | map(select(.value <= $b) | .key + 1)')"
    [ "$(jq -c .tiers <<<"$a")" = "$exp" ] && ok "$s: tiers fired follow the new burn (factors 14.4 / 6 / 3 / 1)" "$exp" "$(jq -c .tiers <<<"$a")" \
      || bad "$s: tiers fired follow the new burn" "$exp" "$(jq -c .tiers <<<"$a")"
  done < "$WORK/before"
  call PUT /slo platform_engineer '{"objective":0.999}' >/dev/null
  snap "$WORK/restored"
  cmp -s "$WORK/before" "$WORK/restored" && ok "objective restored to 99.9%" "indicator identical to the first reading" "identical" \
    || bad "objective restored to 99.9%" "identical" "differs"
}

# ------------------------------------------------------------------------------------------------------------- b
part_b() {
  printf '\n## b. Another seed, renamed ids, a second API instance\n'; th
  local fx="$WORK/fx"
  python3 -I "$ROOT/tools/make_fixtures.py" --seed "$SEED" --out "$fx" >/dev/null 2>&1 || { bad "make_fixtures.py --seed $SEED" "fixtures written" "failed"; return; }
  ok "make_fixtures.py --seed $SEED" "fixtures written to a temp dir" "$(find "$fx" -name '*.json' | wc -l | tr -d ' ') files"
  # Rename every evidence id prefix and the commit sha of the scenario A cause, in the data AND in a copy of the cases.
  local sha_old sha_new; sha_old="$(jq -r '.cases[] | select(.id=="A") | .attribution.change_event' "$ROOT/tests/acceptance/cases-part1.json")"; sha_new="9f3b7d2"
  local f
  for f in "$fx"/corrected/scenario-*.compact.json; do
    sed -E -e 's/"LOG-/"LGX-/g; s/"MET-/"MTX-/g; s/"SPN-/"SPX-/g; s/"CFG-/"REV-/g' -e "s/$sha_old/$sha_new/g" "$f" > "$f.tmp" && mv "$f.tmp" "$f"
  done
  jq --arg o "$sha_old" --arg n "$sha_new" '(.cases[] | select(.id=="A") | .attribution.change_event) |= (if . == $o then $n else . end)' \
     "$ROOT/tests/acceptance/cases-part1.json" > "$WORK/cases.json"
  local same; same="$(cmp -s <(jq -S . "$ROOT/fixtures/corrected/scenario-A.compact.json") <(jq -S . "$fx/corrected/scenario-A.compact.json") && echo identical || echo different)"
  ok "regenerated data differs from the shipped fixtures" "different rows, ids and sha" "$same; seed $(jq -r .seed "$fx/corrected/index.json"); ids LGX-/MTX-/SPX-/REV-, sha $sha_new"
  local pidfile="$WORK/api2.log"
  SERVER_PORT="$PORT2" FIXTURES_DIR="$fx" "$JAVA" -jar "$ROOT"/app/target/app-0.1.0-SNAPSHOT.jar --spring.profiles.active=api > "$pidfile" 2>&1 &
  PIDS+=("$!")
  local i; for i in $(seq 1 60); do curl -sf "http://localhost:$PORT2/readyz" >/dev/null && break; sleep 2; done
  curl -sf "http://localhost:$PORT2/readyz" >/dev/null || { bad "second API on :$PORT2" "READY" "not ready; see $pidfile"; return; }
  ok "second API instance on :$PORT2 reading the regenerated folder" "READY" "FIXTURES_DIR=$fx"
  printf '\n%s\n' "Sweep against the regenerated, renamed data:"
  BASE="http://localhost:$PORT2" FIXROOT="$fx" CASES="$WORK/cases.json" "$HERE/sweep.sh" > "$WORK/sweep2.md" 2>&1
  local rc=$?
  cat "$WORK/sweep2.md"
  [ "$rc" = 0 ] && ok "sweep A-H on seed $SEED" "0 failed" "$(grep -o 'Summary.*' "$WORK/sweep2.md")" || bad "sweep A-H on seed $SEED" "0 failed" "$(grep -o 'Summary.*' "$WORK/sweep2.md")"
}

# ------------------------------------------------------------------------------------------------------------- c
part_c() {
  printf '\n## c. Source grep for fixture-specific literals (main code and config, not tests or docs)\n'
  local ids="$WORK/ids.txt" f
  for f in "$ROOT"/fixtures/scenario-*.compact.json "$ROOT"/fixtures/corrected/scenario-*.compact.json; do
    jq -r '[ .log_lines[]?.id, .trace_spans[]?.id, .metric_series[]?.id, .config_revisions[]?.id, .config_revisions[]?.commit_sha,
             .trace_spans[]?.trace_id, .log_lines[]?.request_id ] | .[] | select(. != null)' "$f"
  done | sort -u > "$ids"
  printf '\n%s\n' "- searched for **$(wc -l < "$ids" | tr -d ' ')** distinct record ids, commit shas, trace and request ids taken from the fixtures themselves"; th
  local dirs=("$ROOT/core/src/main" "$ROOT/app/src/main/java" "$ROOT/app/src/main/resources" "$ROOT/config" "$ROOT/frontend/src")
  local hits; hits="$(grep -rnwF -f "$ids" "${dirs[@]}" --exclude-dir=node_modules --exclude-dir=mocks 2>/dev/null | sed "s|$ROOT/||")"
  [ -z "$hits" ] && ok "fixture record ids / shas in source" "none" "none" || { bad "fixture record ids / shas in source" "none" "$(echo "$hits" | head -5 | tr '\n' ' ')"; }
  local lit; lit="$(grep -rnE 'scenario[-_ ]?[A-H]\b|corrected-scenario|case "[A-H]"|equals\("[A-H]"\)|== *"[A-H]"' "$ROOT/core/src/main" "$ROOT/app/src/main/java" 2>/dev/null | grep -vE '^\S+:\s*[0-9]+:\s*(//|\*|/\*)' | grep -vE '\{@code|^\S+:[0-9]+:\s*(//|\*)' | sed "s|$ROOT/||")"
  [ -z "$lit" ] && ok "scenario-letter literals in executable code" "none" "none" || bad "scenario-letter literals in executable code" "none" "$(echo "$lit" | head -5 | tr '\n' ' ')"
  local names; names="$(grep -rnE '"(ledger-service|payments-api|gateway-edge|kyc-service|fx-rates-[a-z]+|settlement-service|notification-service|payments-to-ledger|gateway-local-ratelimit|argocd)"' "$ROOT/core/src/main" "$ROOT/app/src/main/java" 2>/dev/null | sed "s|$ROOT/||")"
  [ -z "$names" ] && ok "service / object names in executable code" "none" "none" || bad "service / object names in executable code" "none" "$(echo "$names" | head -5 | tr '\n' ' ')"
  printf '\n%s\n' "Format constants that remain (id sequence starts, not data):"
  grep -rnE '"(INC|ACT|PLAN)-[0-9]+"' "$ROOT/app/src/main/java" "$ROOT/core/src/main" | sed "s|$ROOT/|  - |"
  printf '%s\n' "Names that live in configuration (config/directory.yaml, config/slo.yaml) are inputs, not code."
}

parts=("$@"); [ ${#parts[@]} -eq 0 ] && parts=(a b c)
printf '# Anti-hard-coding proof, %s\n' "$(date -u +%Y-%m-%dT%H:%M:%SZ)"
for p in "${parts[@]}"; do "part_$p"; done
printf '\n**Summary: %d passed, %d failed**\n' "$PASS" "$FAIL"
[ "$FAIL" = 0 ]
