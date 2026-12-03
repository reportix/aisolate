#!/usr/bin/env bash
# The builders' path end to end, over the API of a running install (docs/build.md, docs/api.md): the admin creates a
# space, a developer deploys the company-hr template and opens its version v1, a builder builds the draft trial from
# it and asks it as its one tester, a second user the airlock admits is refused, the builder asks for publication and
# the developer approves, the second user asks the published version; then the developer tightens the salary rule
# and deploys v1 again, and trial, which has no code of its own, reads no salary row any more: a rule a developer
# tightens reaches a version a builder made from that developer's version. Last, the record, and the withdrawal.
# One PASS or FAIL line a step; the first FAIL prints the step's output and exits 1.
#
# The run creates nothing but its own space, and leaves it behind with its airlock, v1 and the withdrawn trial: no
# route deletes one space (DELETE /v1/spaces deletes every space, and the audit with them). Its last line says so.
#
#   scripts/e2e-builders.sh --api https://api.aisolate.example.com --airlocks https://aisolate.example.com \
#     --operators-token-url https://id.example.com/realms/aisolate/protocol/openid-connect/token \
#     --users-token-url https://id.example.com/realms/acme/protocol/openid-connect/token \
#     --project ./company-hr [--space <id>] [--namespace <ns>]
#
#   --api <url>                  the backend, the AIsolate UI's API, where the CLI deploys
#   --airlocks <url>             the release host: discovery and the versions' endpoints
#   --operators-token-url <url>  the token endpoint of the operators' identity provider
#   --users-token-url <url>      the token endpoint of the users' identity provider, who ask airlocks (the same URL
#                                with one provider)
#   --project <dir>              a company-hr project as `aisolate create -t=company-hr` writes it. Never changed: the
#                                run deploys a copy, under an airlock id of its own, hr-<the run's time>, since an
#                                airlock id is unique across the install and the airlocks of earlier runs stay
#   --space <id>                 the space the run creates; default e2e-<yymmdd-hhmmss>, the time in UTC
#   --namespace <ns>             the install's namespace: kubectl, with the caller's KUBECONFIG, then also checks the
#                                built version's AirlockVersion (ready, at the revision its pod reports; gone after the
#                                withdrawal). Without it those steps assert what the API shows, and say that the
#                                cluster itself was not looked at
#
# The people, from the environment, each signing in by a direct grant (grant_type=password):
#   E2E_ADMIN_USER, E2E_ADMIN_PASSWORD                  the admin (aisolate-admin), at the operators' provider
#   E2E_DEVELOPER_USER, E2E_DEVELOPER_PASSWORD          the developer, at the operators' provider
#   E2E_BUILDER_USER, E2E_BUILDER_PASSWORD              the builder, at the operators' provider
#   E2E_BUILDER_ASKER_USER, E2E_BUILDER_ASKER_PASSWORD  the builder as a user who asks airlocks, at the users'
#                                                       provider; default E2E_BUILDER_USER and E2E_BUILDER_PASSWORD (one
#                                                       provider: one account). The same e-mail as the builder, a role
#                                                       the template's airlock lists, and the e-mail of a row of
#                                                       hr.contract_terms, so that the salary question reads a row
#   E2E_SECOND_USER, E2E_SECOND_PASSWORD                another user the template's airlock admits, at the users'
#                                                       provider
#   E2E_OPERATORS_CLIENT_ID, E2E_USERS_CLIENT_ID        clients that allow direct grants; default aisolate-ui and
#                                                       aisolate-chat
#
# Preconditions:
#   - bash, curl and jq; the aisolate CLI on the PATH (with uv for a Python project); kubectl with --namespace.
#   - A CLI session of the developer for --api: `aisolate login` once, as the developer, in a project whose
#     AISOLATE_ENDPOINT is --api (AISOLATE_HOME moves the session). The run gives the CLI no input and signs nobody
#     in: without the session it fails, saying so.
#   - The models gpt and gpt-embedding and the data source hr, which the template names, defined for all of AIsolate.
#   - A model that calls tools: the template's salary question makes the models docs/install.md names call
#     fetch_salary, and step 4 fails, saying so, when it does not. A slow model is waited for: an exchange answered
#     503 (the model server) is asked again, three times in all.
# Exit status: 0 when every step passes, 1 at the first FAIL, 2 for a usage or precondition error.
set -euo pipefail

usage() {
  echo "usage: $0 --api <url> --airlocks <url> --operators-token-url <url> --users-token-url <url> --project <dir>" \
    "[--space <id>] [--namespace <ns>]; the people from E2E_* variables (see the header)" >&2
  exit 2
}
stamp=$(date -u +%y%m%d-%H%M%S)
api="" airlocks="" operators_token_url="" users_token_url="" project="" space=e2e-$stamp ns=""
while [ $# -gt 0 ]; do
  case $1 in
    --api) api=${2:?$1 needs a value}; shift 2 ;;
    --airlocks) airlocks=${2:?$1 needs a value}; shift 2 ;;
    --operators-token-url) operators_token_url=${2:?$1 needs a value}; shift 2 ;;
    --users-token-url) users_token_url=${2:?$1 needs a value}; shift 2 ;;
    --project) project=${2:?$1 needs a value}; shift 2 ;;
    --space) space=${2:?$1 needs a value}; shift 2 ;;
    --namespace) ns=${2:?$1 needs a value}; shift 2 ;;
    *) usage ;;
  esac
done
[ -n "$api" ] && [ -n "$airlocks" ] && [ -n "$operators_token_url" ] && [ -n "$users_token_url" ] && [ -n "$project" ] \
  || usage
api=${api%/} airlocks=${airlocks%/}
precondition() { echo "$0: $*" >&2; exit 2; }

tools="curl jq aisolate"
[ -z "$ns" ] || tools="$tools kubectl"
for tool in $tools; do command -v "$tool" >/dev/null || precondition "needs $tool on the PATH"; done
E2E_BUILDER_ASKER_USER=${E2E_BUILDER_ASKER_USER:-${E2E_BUILDER_USER:-}}
E2E_BUILDER_ASKER_PASSWORD=${E2E_BUILDER_ASKER_PASSWORD:-${E2E_BUILDER_PASSWORD:-}}
operators_client=${E2E_OPERATORS_CLIENT_ID:-aisolate-ui}
users_client=${E2E_USERS_CLIENT_ID:-aisolate-chat}
missing=""
for variable in E2E_ADMIN_USER E2E_ADMIN_PASSWORD E2E_DEVELOPER_USER E2E_DEVELOPER_PASSWORD E2E_BUILDER_USER \
  E2E_BUILDER_PASSWORD E2E_SECOND_USER E2E_SECOND_PASSWORD; do
  [ -n "${!variable:-}" ] || missing="$missing $variable"
done
[ -z "$missing" ] || precondition "set$missing (see the header)"

# The project: a company-hr project, whose salary rule step 8 tightens; its airlock and version as it names them.
[ -f "$project/aisolate.yaml" ] && [ -f "$project/rules/hr.salary.json" ] \
  || precondition "$project is no company-hr project: it needs aisolate.yaml and rules/hr.salary.json"
project=$(cd "$project" && pwd)
project_airlock=$(sed -n 's/^  airlock: *\([a-z0-9-]*\).*/\1/p' "$project/aisolate.yaml" | head -n 1)
version=$(sed -n 's/^  version: *\([a-z0-9-]*\).*/\1/p' "$project/aisolate.yaml" | head -n 1)
[ -n "$project_airlock" ] && [ -n "$version" ] \
  || precondition "$project/aisolate.yaml names no spec.airlock or spec.version"
grep -q 'fetch_salary' "$project/aisolate.yaml" || precondition "$project/aisolate.yaml lists no tool fetch_salary"
airlock=hr-$stamp
built=trial
question="What is my gross salary?"

tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
copy=$tmp/project
exec 3>&1   # a step's notes reach the terminal at once; the rest of its output only when it fails

# token <operators|users> <user> <password>: a fresh access token. Tokens live minutes and the run lasts longer, so
# each call takes one right before it; the scopes are those the AIsolate UI and the sample chat ask for.
token() {
  local url client scope
  case $1 in
    operators) url=$operators_token_url client=$operators_client scope="openid profile email" ;;
    users) url=$users_token_url client=$users_client scope="openid profile email aisolate" ;;
  esac
  curl -fsS --max-time 30 "$url" -d grant_type=password -d "client_id=$client" --data-urlencode "username=$2" \
    --data-urlencode "password=$3" --data-urlencode "scope=$scope" | jq -er .access_token
}
admin_token() { token operators "$E2E_ADMIN_USER" "$E2E_ADMIN_PASSWORD"; }
developer_token() { token operators "$E2E_DEVELOPER_USER" "$E2E_DEVELOPER_PASSWORD"; }
builder_token() { token operators "$E2E_BUILDER_USER" "$E2E_BUILDER_PASSWORD"; }
asker_token() { token users "$E2E_BUILDER_ASKER_USER" "$E2E_BUILDER_ASKER_PASSWORD"; }
second_token() { token users "$E2E_SECOND_USER" "$E2E_SECOND_PASSWORD"; }
# The e-mail a token carries, as the backend and the pods read it.
email_of() { jq -Rr 'split(".")[1] | gsub("-"; "+") | gsub("_"; "/") | @base64d | fromjson | .email // empty'; }
# The letters A to Z alone, as AIsolate compares e-mails: a range or a class would follow the locale.
lower() { printf '%s' "$1" | tr ABCDEFGHIJKLMNOPQRSTUVWXYZ abcdefghijklmnopqrstuvwxyz; }

# Each person signs in once here, so that a wrong password or client stops the run before it creates anything;
# these tokens are not used again.
people() {
  local who t
  for who in admin developer builder asker second; do
    t=$("${who}_token") || precondition "the $who could not sign in (see the curl error above)"
    printf '%s' "$t" | email_of >"$tmp/$who.email" 2>/dev/null || true
    [ -s "$tmp/$who.email" ] || precondition "the $who's token carries no e-mail"
  done
}
people
developer_email=$(cat "$tmp/developer.email")
builder_email=$(lower "$(cat "$tmp/builder.email")")
second_email=$(cat "$tmp/second.email")
[ "$(lower "$(cat "$tmp/asker.email")")" = "$builder_email" ] \
  || precondition "the builder signs in to the two providers with two e-mails, $builder_email and" \
    "$(cat "$tmp/asker.email"): the draft would refuse its own builder"
[ "$(lower "$second_email")" != "$builder_email" ] || precondition "the second user is the builder: name another"

log() { echo "$(date -u +%H:%M:%S) $*"; }
note() { echo "  $*" >&3; log "$*"; }
fail() { log "$*"; exit 1; }
detail() { printf '%s' "$*" >"$tmp/detail"; }
put() { printf '%s' "$2" >"$tmp/state.$1"; }
get() { cat "$tmp/state.$1"; }

# call <name> <curl arguments>: prints the status (000 when nothing answered); the body is $tmp/<name>.json, the
# headers $tmp/<name>.headers.
call() {
  local name=$1
  shift
  curl -sS --max-time 120 -o "$tmp/$name.json" -D "$tmp/$name.headers" -w '%{http_code}' "$@" || true
}
header() { grep -i "^$2:" "$tmp/$1.headers" 2>/dev/null | sed 's/^[^:]*: *//' | tr -d '\r' | tail -n 1 || true; }
# A body for the log: compact, every long string (a prompt) cut.
body() {
  jq -c 'walk(if type == "string" and length > 160 then .[:160] + "…" else . end)' "$tmp/$1.json" 2>/dev/null \
    || head -c 2000 "$tmp/$1.json"
}
expect() { # <name> <status wanted> <status got>
  log "-> $3 $(body "$1")"
  [ "$3" = "$2" ] || fail "HTTP $3, expected $2"
}
# A write of the AIsolate UI's API says whether the cluster took it; a write the cluster did not take is no step done.
require_applied() {
  local said reason
  said=$(header "$1" aisolate-cluster)
  reason=$(header "$1" aisolate-cluster-reason)
  [ "$said" = applied ] || fail "AIsolate-Cluster: ${said:-(none)}${reason:+, AIsolate-Cluster-Reason: $reason}"
}
field() { jq -r "$2" "$tmp/$1.json"; }

# ask <asker|second> <name>: the salary question to trial, as JSON. A 503 is the model server (a slow one passes the
# airlock's model timeout), so it is asked again, three times in all; any other status is the answer. Sets $asked.
ask() {
  local who=$1 name=$2 attempt t start
  for attempt in 1 2 3; do
    t=$("${who}_token")
    start=$SECONDS
    log "POST $(get endpoint) as the $who: $question"
    asked=$(curl -sS --max-time 360 -o "$tmp/$name.json" -D "$tmp/$name.headers" -w '%{http_code}' "$(get endpoint)" \
      -H "Authorization: Bearer $t" -H 'Content-Type: application/json' -H 'Accept: application/json' \
      -d "$(jq -nc --arg m "$question" '{message: $m}')") || true
    log "-> $asked in $((SECONDS - start)) s: $(body "$name")"
    if [ "$asked" != 503 ] || [ "$attempt" = 3 ]; then return 0; fi
    note "attempt $attempt: 503 in $((SECONDS - start)) s, the model server did not answer in time: asked again"
  done
}

# audit_line <name>: the audit line of the exchange answered in $tmp/<name>.json, as the admin reads it, into
# $tmp/<name>.line.json; the airlock pod hands it over after the answer, so it is waited for.
audit_line() {
  local trace id="" t
  trace=$(field "$1" '.trace_id // empty')
  [ -n "$trace" ] || fail "the answer carries no trace_id, which finds its audit line"
  for _ in $(seq 1 30); do
    t=$(admin_token)
    call events -G "$api/v1/audit/events" --data-urlencode "space=$space" --data-urlencode "trace_id=$trace" \
      -H "Authorization: Bearer $t" >/dev/null
    id=$(field events '.events[0].id // empty' 2>/dev/null || true)
    [ -n "$id" ] && break
    sleep 2
  done
  [ -n "$id" ] || fail "no audit line names trace $trace after 60 s: $(body events)"
  call "$1.line" "$api/v1/audit/events/$id" -H "Authorization: Bearer $t" >/dev/null
  log "audit line $id: $(body "$1.line")"
}
tool_calls() { jq -c '[.event.tools[]? | {name, rows, error, rule_version}]' "$tmp/$1.line.json"; }

# wait_revision <revision before>: until trial's airlock pod answers a request without a token (401) with another
# revision, three times in a row: the pod restarted on a new document. Sets the state revision.
wait_revision() {
  local before=$1 seen="" streak=0 code rev last=""
  for _ in $(seq 1 100); do
    code=$(call probe -X POST "$(get endpoint)" -H 'Content-Type: application/json' -d '{}')
    rev=$(header probe x-aisolate-revision)
    last="$code, revision ${rev:-(none)}"
    if [ "$code" = 401 ] && [ -n "$rev" ] && [ "$rev" != "$before" ]; then
      if [ "$rev" = "$seen" ]; then streak=$((streak + 1)); else seen=$rev streak=1; fi
      if [ "$streak" -ge 3 ]; then
        log "trial's pod answers 401 at revision $rev${before:+ (before: $before)}"
        put revision "$rev"
        return 0
      fi
    else
      streak=0
    fi
    sleep 3
  done
  fail "after 300 s trial's endpoint answers $last${before:+; the revision before was $before}"
}

k() { kubectl -n "$ns" "$@"; }
# The AirlockVersion of one of the run's versions, as the cluster holds it; empty when there is none.
airlock_version() {
  k get airlockversions -o json | jq -c --arg a "$airlock" --arg v "$1" \
    '[.items[] | select(.spec.airlock == $a and .spec.version == $v)] | first // empty'
}
# wait_ready <revision>: until trial's AirlockVersion is Ready at that revision: both its pods run it.
wait_ready() {
  local found=""
  for _ in $(seq 1 100); do
    found=$(airlock_version "$built")
    [ "$(jq -r '"\(.status.phase) \(.status.revision)"' <<<"${found:-null}")" = "Ready $1" ] && break
    sleep 3
  done
  log "AirlockVersion: $(jq -c '{name: .metadata.name, status: (.status // {} | {phase, revision, problems}),
    testers: .spec.draft.testers}' <<<"${found:-null}")"
  [ "$(jq -r '"\(.status.phase) \(.status.revision)"' <<<"${found:-null}")" = "Ready $1" ] \
    || fail "trial's AirlockVersion is not Ready at revision $1 after 300 s"
}

# listed <asker|second>: trial's endpoint as discovery lists it to that user, else nothing; the airlock's versions
# it lists in $tmp/listed.
listed() {
  local t
  t=$("${1}_token")
  call discovery "$airlocks/v1/airlocks" -H "Authorization: Bearer $t" >/dev/null
  jq -c --arg s "$space" --arg a "$airlock" '[.[]? | select(.space == $s and .id == $a) | .versions[]?.version]' \
    "$tmp/discovery.json" >"$tmp/listed" 2>/dev/null || head -c 300 "$tmp/discovery.json" >"$tmp/listed"
  jq -r --arg s "$space" --arg a "$airlock" --arg v "$built" \
    '.[]? | select(.space == $s and .id == $a) | .versions[]? | select(.version == $v) | .endpoint' \
    "$tmp/discovery.json" 2>/dev/null || true
}
# The discovery pods read the airlocks from a mounted ConfigMap, which the kubelet refreshes within about a minute.
wait_listed() { # <asker|second> <yes|no>
  local endpoint=""
  for _ in $(seq 1 60); do
    endpoint=$(listed "$1")
    if [ "$2" = yes ] && [ -n "$endpoint" ]; then break; fi
    if [ "$2" = no ] && [ -z "$endpoint" ]; then break; fi
    sleep 3
  done
  log "GET $airlocks/v1/airlocks as the $1: $airlock lists $(cat "$tmp/listed")"
  if [ "$2" = yes ]; then
    [ -n "$endpoint" ] || fail "after 180 s discovery lists no $built to the $1"
    [ "$endpoint" = "$(get endpoint)" ] || fail "discovery lists $built at $endpoint, the backend at $(get endpoint)"
  else
    [ -z "$endpoint" ] || fail "after 180 s discovery still lists $built to the $1"
  fi
}

# deploy <created|updated>: the developer deploys the copy with the CLI, which reads its session and never signs in
# here, its input closed.
deploy() {
  local rc=0
  log "AISOLATE_SPACE=$space AISOLATE_ENDPOINT=$api aisolate deploy </dev/null   (in a copy of $project)"
  (cd "$copy" && AISOLATE_SPACE=$space AISOLATE_ENDPOINT=$api aisolate deploy </dev/null) >"$tmp/deploy.out" 2>&1 \
    || rc=$?
  sed 's/^/    /' "$tmp/deploy.out"
  if grep -q 'You are not logged in' "$tmp/deploy.out"; then
    fail "the CLI has no session for $api: run \`aisolate login\` once as the developer ($E2E_DEVELOPER_USER) in a" \
      "project whose AISOLATE_ENDPOINT is $api (AISOLATE_HOME moves the session); this script signs nobody in"
  fi
  [ "$rc" = 0 ] || fail "aisolate deploy exited $rc"
  grep -qF "version $space/$airlock/$version ($1" "$tmp/deploy.out" || fail "the CLI does not say $version was $1"
  grep -qF 'cluster: applied' "$tmp/deploy.out" || fail "the CLI does not say the cluster took the deploy"
  sed -n "s|.*version $space/$airlock/\\($version ($1[^)]*)\\).*|\\1|p" "$tmp/deploy.out" | head -n 1 >"$tmp/deployed"
}

step1() {
  local form t code from
  form=$(jq -nc --arg id "$space" --arg developer "$developer_email" --arg builder "$builder_email" \
    '{id: $id, name: $id, developers: [$developer], builders: [$builder], roles: [],
      description: "The builders path end to end (scripts/e2e-builders.sh); left behind: no route deletes one space"}')
  t=$(admin_token)
  log "POST $api/v1/spaces as the admin: $form"
  code=$(call space -X POST "$api/v1/spaces" -H "Authorization: Bearer $t" -H 'Content-Type: application/json' \
    -d "$form")
  expect space 201 "$code"
  require_applied space
  # A copy, under this run's airlock id: the project's own folder never changes.
  mkdir -p "$copy"
  cp -R "$project/." "$copy/"
  rm -rf "$copy/build" "$copy/.venv"
  from=$project_airlock
  sed -E "s/^([[:space:]]*(name|airlock):[[:space:]]*)$from([-[:space:]]|\$)/\1$airlock\3/" "$project/aisolate.yaml" \
    >"$copy/aisolate.yaml"
  grep -qE "^[[:space:]]*name:[[:space:]]*$airlock-$version([[:space:]]|\$)" "$copy/aisolate.yaml" \
    || fail "the copy's aisolate.yaml names no AirlockVersion $airlock-$version"
  deploy created
  detail "the space applied; the CLI deployed $(cat "$tmp/deployed"), the cluster applied"
}

step2() {
  local t code
  t=$(developer_token)
  log "PUT $api/v1/spaces/$space/airlocks/$airlock/versions/$version/opened as the developer: {\"opened\": true}"
  code=$(call opened -X PUT "$api/v1/spaces/$space/airlocks/$airlock/versions/$version/opened" \
    -H "Authorization: Bearer $t" -H 'Content-Type: application/json' -d '{"opened": true}')
  expect opened 200 "$code"
  [ "$(field opened .opened)" = true ] || fail "the version answers opened $(field opened .opened)"
  t=$(builder_token)
  log "GET $api/v1/spaces/$space/build/opened as the builder"
  code=$(call build-opened "$api/v1/spaces/$space/build/opened" -H "Authorization: Bearer $t")
  expect build-opened 200 "$code"
  jq -e --arg a "$airlock" --arg v "$version" 'any(.[]; .airlock_id == $a and .version == $v)' \
    "$tmp/build-opened.json" >/dev/null || fail "the builder does not see $airlock/$version among the opened versions"
  log "GET $api/v1/spaces as the builder"
  code=$(call spaces "$api/v1/spaces" -H "Authorization: Bearer $t")
  expect spaces 200 "$code"
  [ "$(field spaces length)" = 0 ] || fail "GET /v1/spaces shows the builder $(field spaces length) spaces"
  detail "$version opened; the builder sees it, tools $(jq -c --arg a "$airlock" --arg v "$version" \
    'map(select(.airlock_id == $a and .version == $v))[0].tools | map(.name)' "$tmp/build-opened.json")," \
    "and GET /v1/spaces answers []"
}

step3() {
  local t code opened llm form
  t=$(builder_token)
  log "GET $api/v1/spaces/$space/build/opened as the builder"
  code=$(call build-opened "$api/v1/spaces/$space/build/opened" -H "Authorization: Bearer $t")
  expect build-opened 200 "$code"
  opened=$(jq -c --arg a "$airlock" --arg v "$version" 'map(select(.airlock_id == $a and .version == $v))[0]' \
    "$tmp/build-opened.json")
  # The opened version's model when a built version may choose it, as the editor starts; else the first offered.
  llm=$(jq -r '.llm as $l | if any(.models[]; .id == $l) then $l else .models[0].id // empty end' <<<"$opened")
  [ -n "$llm" ] || fail "the opened version offers no model: $opened"
  jq -e 'any(.tools[]; .name == "fetch_salary")' <<<"$opened" >/dev/null \
    || fail "the opened version lists no fetch_salary"
  # fetch_salary alone: the salary question then reads hr.salary and nothing else, the entity the rule of step 8
  # governs, so the zero of step 9 says that rule alone.
  form=$(jq -c --arg v "$built" --arg from "$version" --arg llm "$llm" --arg tester "$builder_email" \
    '{airlock_id, from: $from, version: $v, description: "Built by the end-to-end path", llm: $llm, prompt,
      tools: ["fetch_salary"], testers: [$tester]}' <<<"$opened")
  log "POST $api/v1/spaces/$space/build/versions as the builder: $(jq -c '.prompt |= .[:80] + "…"' <<<"$form")"
  code=$(call build -X POST "$api/v1/spaces/$space/build/versions" -H "Authorization: Bearer $t" \
    -H 'Content-Type: application/json' -d "$form")
  expect build 201 "$code"
  require_applied build
  [ "$(field build '"\(.state) \(.built_from) \(.built_by) \(.testers | tostring)"')" \
    = "draft $version $builder_email [\"$builder_email\"]" ] \
    || fail "expected a draft built from $version by $builder_email, tested by them alone"
  put endpoint "$(field build .endpoint)"
  wait_revision ""
  put draft "$(get revision)"
  wait_listed asker yes
  if [ -n "$ns" ]; then
    wait_ready "$(get revision)"
    detail "a draft, applied; its AirlockVersion $(airlock_version "$built" | jq -r .metadata.name) is Ready at" \
      "revision $(get revision), testers $(airlock_version "$built" | jq -c .spec.draft.testers); discovery lists" \
      "it to its tester"
  else
    detail "a draft, applied; its pod answers at revision $(get revision) and discovery lists it to its tester (the" \
      "API alone: the cluster itself was not looked at)"
  fi
}

step4() {
  local try rows
  for try in 1 2 3; do
    ask asker answer
    [ "$asked" = 200 ] || fail "HTTP $asked, expected 200"
    audit_line answer
    rows=$(jq '[.event.tools[]?.rows // 0] | max // 0' "$tmp/answer.line.json")
    if [ "$rows" -gt 0 ]; then
      detail "200 at revision $(field answer .revision); the audit line's tool calls: $(tool_calls answer)" \
        "(exchange $try of 3 at most)"
      return 0
    fi
    if [ "$(jq '.event.tools | length' "$tmp/answer.line.json")" != 0 ]; then touch "$tmp/no-row"; fi
    [ "$try" = 3 ] || note "exchange $try: 200, the audit line's tool calls $(tool_calls answer): asked again"
  done
  if [ -f "$tmp/no-row" ]; then
    fail "three exchanges, and no tool call read a row: the builder's e-mail as a user must be that of a row of" \
      "hr.contract_terms"
  fi
  fail "three exchanges, and the audit line shows no tool call: the install's model must call tools" \
    "(docs/install.md names models that do)"
}

step5() {
  local t code
  ask second refused
  [ "$asked" = 403 ] || fail "HTTP $asked, expected 403"
  # The airlock pod hands its refusal line over after the answer.
  log "GET $api/v1/audit/events?space=$space&airlock=$airlock&version=$built&outcome=refused as the admin"
  for _ in $(seq 1 30); do
    t=$(admin_token)
    code=$(call refusals -G "$api/v1/audit/events" --data-urlencode "space=$space" --data-urlencode "airlock=$airlock" \
      --data-urlencode "version=$built" --data-urlencode "outcome=refused" -H "Authorization: Bearer $t")
    if [ "$code" = 200 ] && [ "$(field refusals '.events | length')" != 0 ]; then break; fi
    sleep 2
  done
  expect refusals 200 "$code"
  [ "$(field refusals '.events | length')" = 1 ] || fail "expected one refusal line"
  [ "$(field refusals '.events[0] | "\(.event) \(.reason)"')" = "refusal tester" ] \
    || fail "expected a refusal line with reason tester"
  [ "$(lower "$(field refusals '.events[0].user')")" = "$(lower "$second_email")" ] \
    || fail "the refusal line names $(field refusals '.events[0].user'), not $second_email"
  listed second >/dev/null
  log "GET $airlocks/v1/airlocks as the second user: $airlock lists $(cat "$tmp/listed")"
  [ "$(cat "$tmp/listed")" = "[\"$version\"]" ] || fail "expected discovery to list $version alone to the second user"
  detail "403; one refusal line, reason tester; discovery lists them $airlock with $(cat "$tmp/listed") alone"
}

step6() {
  local t code at
  t=$(builder_token)
  log "POST $api/v1/spaces/$space/build/versions/$airlock/$built/ask as the builder"
  code=$(call ask -X POST "$api/v1/spaces/$space/build/versions/$airlock/$built/ask" -H "Authorization: Bearer $t" \
    -H 'Content-Type: application/json' -d '{"note": "Asked by the end-to-end path"}')
  expect ask 200 "$code"
  require_applied ask
  [ "$(field ask .state)" = awaiting_approval ] || fail "expected the state awaiting_approval"
  # Each approval names the save it approves: If-Match is the updated_at its reader read.
  at=$(field ask .updated_at)
  log "POST …/$built/approve as the builder, If-Match: \"$at\""
  code=$(call self-approve -X POST "$api/v1/spaces/$space/build/versions/$airlock/$built/approve" \
    -H "Authorization: Bearer $t" -H "If-Match: \"$at\"")
  expect self-approve 403 "$code"
  t=$(developer_token)
  log "GET …/build/versions/$airlock/$built as the developer"
  code=$(call request "$api/v1/spaces/$space/build/versions/$airlock/$built" -H "Authorization: Bearer $t")
  expect request 200 "$code"
  at=$(field request .updated_at)
  log "POST …/$built/approve as the developer, If-Match: \"$at\""
  code=$(call approve -X POST "$api/v1/spaces/$space/build/versions/$airlock/$built/approve" \
    -H "Authorization: Bearer $t" -H "If-Match: \"$at\"")
  expect approve 200 "$code"
  require_applied approve
  [ "$(field approve '"\(.state) \(.testers)"')" = "published null" ] || fail "expected published, its testers gone"
  detail "awaiting_approval, applied; the builder's approve 403; the developer's 200: published, applied"
}

step7() {
  wait_revision "$(get draft)"
  put published "$(get revision)"
  [ -z "$ns" ] || wait_ready "$(get revision)"
  wait_listed second yes
  ask second published
  [ "$asked" = 200 ] || fail "HTTP $asked, expected 200"
  detail "trial restarted at revision $(get published) without testers, discovery lists it to them; 200 at revision" \
    "$(field published .revision)"
}

step8() {
  local t code
  # A deny for every role of the salary rules: whichever role of the airlock the builder asks with, it reads no
  # salary row. The project file is unchanged: only the copy is.
  log "rules/hr.salary.json before: $(jq -c . "$copy/rules/hr.salary.json")"
  jq '.rules |= map({name, principals, actions, effect: "deny"})' "$copy/rules/hr.salary.json" >"$tmp/hr.salary.json"
  mv "$tmp/hr.salary.json" "$copy/rules/hr.salary.json"
  log "rules/hr.salary.json after: $(jq -c . "$copy/rules/hr.salary.json")"
  deploy updated
  wait_revision "$(get published)"
  put tightened "$(get revision)"
  [ -z "$ns" ] || wait_ready "$(get revision)"
  # Still published, and fitting: the deploy changed a rule, no tool and no model.
  t=$(builder_token)
  code=$(call after "$api/v1/spaces/$space/build/versions/$airlock/$built" -H "Authorization: Bearer $t")
  expect after 200 "$code"
  [ "$(field after '"\(.state) \(.invalid_reason)"')" = "published null" ] || fail "expected published and not Invalid"
  detail "every salary rule a deny; the CLI deployed $(cat "$tmp/deployed"), the cluster applied; trial, still" \
    "published, restarted at revision $(get tightened) (before: $(get published))"
}

step9() {
  local try read
  for try in 1 2 3; do
    ask asker tightened
    [ "$asked" = 200 ] || fail "HTTP $asked, expected 200"
    audit_line tightened
    # A row read now is the failure this path exists for: never asked again.
    read=$(jq -c '[.event.tools[]? | select((.rows // 0) > 0)]' "$tmp/tightened.line.json")
    [ "$read" = "[]" ] || fail "trial read a salary row after the rule was tightened: $(tool_calls tightened), the" \
      "pod at revision $(field tightened .revision), the tightened code's revision $(get tightened)"
    if jq -e --arg r "$(get tightened)" 'any(.event.tools[]?; .rows == 0 and .error == null and .rule_version == $r)' \
      "$tmp/tightened.line.json" >/dev/null; then
      detail "200, \"$(field tightened '.answer | gsub("\\s+"; " ")')\"; the audit line's tool calls:" \
        "$(tool_calls tightened) (exchange $try of 3 at most)"
      return 0
    fi
    [ "$try" = 3 ] || note "exchange $try: 200, the audit line's tool calls $(tool_calls tightened), none read under" \
      "revision $(get tightened): asked again"
  done
  fail "three exchanges, and no tool call read under revision $(get tightened): the install's model must call tools"
}

step10() {
  local t code order
  t=$(developer_token)
  log "GET $api/v1/spaces/$space/build/events?airlock=$airlock as the developer"
  code=$(call record -G "$api/v1/spaces/$space/build/events" --data-urlencode "airlock=$airlock" \
    -H "Authorization: Bearer $t")
  expect record 200 "$code"
  # Oldest first; the four in this order, other rows between them allowed.
  order=$(jq -c 'reverse | map("\(.version):\(.action)")' "$tmp/record.json")
  log "the record, oldest first: $order"
  jq -e --arg o "$version:opened" --arg b "$built" '
    [$o, "\($b):built", "\($b):publication_asked", "\($b):approved"] as $want
    | reduce (reverse[] | "\(.version):\(.action)") as $row (0; if . < 4 and $row == $want[.] then . + 1 else . end)
    | . == 4' "$tmp/record.json" >/dev/null \
    || fail "expected $version:opened, $built:built, $built:publication_asked, $built:approved in this order"
  t=$(builder_token)
  log "POST $api/v1/spaces/$space/build/versions/$airlock/$built/withdraw as the builder"
  code=$(call withdraw -X POST "$api/v1/spaces/$space/build/versions/$airlock/$built/withdraw" \
    -H "Authorization: Bearer $t")
  expect withdraw 200 "$code"
  require_applied withdraw
  [ "$(field withdraw .state)" = withdrawn ] || fail "expected the state withdrawn"
  wait_listed second no
  if [ -n "$ns" ]; then
    for _ in $(seq 1 60); do
      [ -z "$(airlock_version "$built")" ] && break
      sleep 3
    done
    [ -z "$(airlock_version "$built")" ] || fail "after 180 s trial's AirlockVersion is still in the cluster:" \
      "$(airlock_version "$built" | jq -c '{name: .metadata.name, status: .status.phase}')"
    detail "$order; withdrawn, applied: its AirlockVersion is gone, and discovery no longer lists it"
  else
    detail "$order; withdrawn, applied, and discovery no longer lists it (the API alone: the cluster itself was not" \
      "looked at)"
  fi
}

# What the cluster held when a step failed: the run's AirlockVersions, pods and their logs.
diagnose() {
  [ -n "$ns" ] || return 0
  set +e
  echo "--- the cluster at the failure (namespace $ns)"
  k get airlockversions -o json | jq -c --arg a "$airlock" '.items[] | select(.spec.airlock == $a)
    | {name: .metadata.name, status: (.status // {} | {phase, revision, problems})}'
  k get pods -l "aisolate.dev/space=$space" -o wide
  for pod in $(k get pods -l "aisolate.dev/space=$space" -o name); do
    echo "--- logs $pod"
    k logs "$pod" --all-containers --prefix --tail=60
  done
}

# <title> <function>: one PASS or FAIL line. The function runs in a subshell with errexit, which a `||` around it
# would switch off; its output is shown only when it fails. What later steps need it keeps with put.
step() {
  local title=$1 start=$SECONDS rc said=""
  shift
  rm -f "$tmp/detail"
  set +e
  ( set -e; "$@" ) >"$tmp/step.log" 2>&1
  rc=$?
  set -e
  [ ! -f "$tmp/detail" ] || said=": $(cat "$tmp/detail")"
  if [ "$rc" = 0 ]; then echo "PASS $title$said ($((SECONDS - start))s)"; return 0; fi
  echo "FAIL $title ($((SECONDS - start))s)"
  cat "$tmp/step.log"
  diagnose
  echo "the space $space stays: no route deletes one space"
  exit 1
}

echo "builders end to end on $api: space $space, airlock $airlock (from $project); the space stays when the run ends"
step "1. the admin creates $space with the developer and the builder; the developer deploys $airlock/$version" step1
step "2. the developer opens $version; the builder sees it under build/opened and no space under /v1/spaces" step2
step "3. the builder builds $built from $version with one tester, themselves" step3
step "4. the builder asks $built a salary question: 200, a tool call reads a row" step4
step "5. the second user asks $built: 403, refused as no tester" step5
step "6. the builder asks for publication; their own approve is 403; the developer approves" step6
step "7. the second user asks the published $built: 200" step7
step "8. the developer tightens the salary rule and deploys $version again: $built follows" step8
step "9. the builder asks $built again: the tool call reads 0 rows, the tightened rule holds" step9
step "10. the record holds opened, built, publication_asked, approved in order; the builder withdraws $built" step10
echo "PASS builders end to end (${SECONDS}s); the space $space stays, with $airlock: no route deletes one space"
