#!/usr/bin/env bash
# The conversations end to end on a running install: one version of an airlock that keeps conversations
# (spec.conversations.keep) and lists a memory handler, asked by two people the airlock admits. Each step is one
# assertion: the second question of a conversation recalls the first; another conversation and another person do
# not; memory survives the airlock's pods being replaced; no question is in the backend's database in clear; the audit
# line names its conversation; the admin's erasure removes one person's conversations and nobody else's.
# The counts come from the version's airlock pods' log lines `conversation_opened airlock=<space>/<airlock>
# questions=<n>` written since the step began, never from text. Every question carries a marker made for the run.
# One line per step; the first FAIL prints the step's output with the pods and their logs, and exits 1.
#
# The install: the chart with the AIsolate UI (headless=false), so its backend's database is the Deployment db; the
# kube context may exec into it, read the airlock pods' logs and restart the version's airlock Deployment. Every
# question, token and erasure goes through the two hosts as a client's would; the identity providers are the ones
# each host names (/.well-known/oauth-protected-resource), each issuing tokens to a password grant of the client
# given. A run leaves the first person's conversations in that airlock erased and new ones made; it can run again.
# A host the machine cannot resolve is reached through curl's own config, which the run reads: for a port-forward to
# the ingress controller, `connect-to = "::127.0.0.1:<port>"` in <dir>/.curlrc with CURL_HOME=<dir>.
# Needs bash 3.2 or newer, curl, jq and kubectl.
#
#   --api-host <url>             the backend's host, scheme included (https://api.aisolate.example.com)
#   --airlock-host <url>         the release host, discovery and the airlocks (https://aisolate.example.com)
#   --context <ctx>              the kube context of the install
#   --namespace <ns>             its namespace
#   --space <id>, --airlock <id>, --version <name>
#                                the version asked; its airlock keeps conversations
#   --first <user>, --second <user>
#                                two people the airlock admits, at the users' identity provider
#   --admin <user>               an admin (aisolate-admin) at the operators' identity provider
#   --users-client <id>          the client the two people sign in with; default aisolate-chat
#   --operators-client <id>      the client the admin signs in with; default aisolate-ui
# The passwords come from the environment, never the command line: E2E_FIRST_PASSWORD, E2E_SECOND_PASSWORD and
# E2E_ADMIN_PASSWORD.
set -euo pipefail

usage() {
  echo "usage: $0 --api-host <url> --airlock-host <url> --context <ctx> --namespace <ns> --space <id>" \
    "--airlock <id> --version <name> --first <user> --second <user> --admin <user>" \
    "[--users-client <id>] [--operators-client <id>]; passwords in E2E_FIRST_PASSWORD, E2E_SECOND_PASSWORD," \
    "E2E_ADMIN_PASSWORD" >&2
  exit 2
}
api="" release="" ctx="" ns="" space="" airlock="" version="" first="" second="" admin=""
users_client=aisolate-chat operators_client=aisolate-ui
while [ $# -gt 0 ]; do
  case $1 in
    --api-host) api=${2:?$1 needs a value}; shift 2 ;;
    --airlock-host) release=${2:?$1 needs a value}; shift 2 ;;
    --context) ctx=${2:?$1 needs a value}; shift 2 ;;
    --namespace) ns=${2:?$1 needs a value}; shift 2 ;;
    --space) space=${2:?$1 needs a value}; shift 2 ;;
    --airlock) airlock=${2:?$1 needs a value}; shift 2 ;;
    --version) version=${2:?$1 needs a value}; shift 2 ;;
    --first) first=${2:?$1 needs a value}; shift 2 ;;
    --second) second=${2:?$1 needs a value}; shift 2 ;;
    --admin) admin=${2:?$1 needs a value}; shift 2 ;;
    --users-client) users_client=${2:?$1 needs a value}; shift 2 ;;
    --operators-client) operators_client=${2:?$1 needs a value}; shift 2 ;;
    *) usage ;;
  esac
done
for value in "$api" "$release" "$ctx" "$ns" "$space" "$airlock" "$version" "$first" "$second" "$admin"; do
  [ -n "$value" ] || usage
done
for variable in E2E_FIRST_PASSWORD E2E_SECOND_PASSWORD E2E_ADMIN_PASSWORD; do
  [ -n "${!variable:-}" ] || { echo "$0 needs $variable" >&2; exit 2; }
done
for tool in curl jq kubectl od; do command -v "$tool" >/dev/null || { echo "$0 needs $tool" >&2; exit 2; }; done
api=${api%/} release=${release%/}

umask 077   # the tokens' header files
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
random() { od -An -N"$1" -tx1 /dev/urandom | tr -d ' \n'; }
run=$(random 6)
c1=e2e-c1-$run c2=e2e-c2-$run
marker=e2e-marker-$run-$(random 8)
question="What is my notice period? $marker"
selector=aisolate.dev/role=airlock,aisolate.dev/space=$space
selector=$selector,aisolate.dev/airlock=$airlock,aisolate.dev/version=$version
opened="conversation_opened airlock=$space/$airlock questions="

k() { kubectl --context "$ctx" -n "$ns" "$@"; }
# No request waits more than a minute; curl's own config applies (no -q).
http() { curl -sS --max-time 60 "$@"; }
# The backend's database, as its owner over the pod's socket; the values in psql variables, quoted by psql.
sql() { k exec -i deployment/db -c postgres -- psql -X -q -U aisolate -d aisolate -v ON_ERROR_STOP=1 -At "$@"; }
pods() {
  k get pods -l "$selector" -o json | jq -r '.items[] | select(.metadata.deletionTimestamp == null) | .metadata.name'
}

# <who>: a fresh token (they last minutes, a run longer), its header in a file, so no token is on a command line.
auth() {
  local user password url client
  case $1 in
    first) user=$first password=$E2E_FIRST_PASSWORD url=$(cat "$tmp/users-token-url") client=$users_client ;;
    second) user=$second password=$E2E_SECOND_PASSWORD url=$(cat "$tmp/users-token-url") client=$users_client ;;
    admin) user=$admin password=$E2E_ADMIN_PASSWORD url=$(cat "$tmp/operators-token-url") client=$operators_client ;;
  esac
  # Explicit: under a || or in $(...) errexit is off, and a failed grant would hand on an empty header.
  if ! printf '%s' "$password" | http -f "$url" -d grant_type=password --data-urlencode "client_id=$client" \
    --data-urlencode "username=$user" --data-urlencode password@- -d scope=openid \
    | jq -er '"Authorization: Bearer " + .access_token' >"$tmp/auth-$1"; then
    echo "no token for $user from $url" >&2
    return 1
  fi
  echo "$tmp/auth-$1"
}
subject() {
  sed 's/^Authorization: Bearer //' "$tmp/auth-$1" \
    | jq -Rer 'split(".")[1] | gsub("-"; "+") | gsub("_"; "/") | . + ("=" * ((4 - length % 4) % 4)) | @base64d
      | fromjson | .sub'
}

diagnose() {
  local pod
  set +e
  echo "--- the version's airlock pods at the failure"
  k get pods -l "$selector" -o wide
  for pod in $(pods); do
    echo "--- logs $pod (the audit lines left out: the API has them)"
    k logs "$pod" --all-containers --tail=80 | grep -v '^{"ts"'
  done
  echo "--- logs deployment/backend"
  k logs deployment/backend --tail=60
}

# <title> <function>: one PASS or FAIL line. The function runs in a subshell with errexit, which a `||` around it
# would switch off; its output is shown only when it fails. A step may leave a note, printed under its PASS line.
step() {
  local title=$1 start=$SECONDS rc
  shift
  set +e
  ( set -e; "$@" ) >"$tmp/step.log" 2>&1
  rc=$?
  set -e
  if [ "$rc" = 0 ]; then
    echo "PASS $title ($((SECONDS - start))s)"
    if [ -f "$tmp/note" ]; then echo "  note: $(cat "$tmp/note")"; rm -f "$tmp/note"; fi
    return 0
  fi
  echo "FAIL $title ($((SECONDS - start))s)"
  cat "$tmp/step.log"
  diagnose
  exit 1
}

# The ingress routes to a pod seconds after it is ready: a request without a token gets 401 once it does.
wait_route() {
  local code=""
  for _ in $(seq 1 40); do
    code=$(http -o /dev/null -w '%{http_code}' -X POST "$(cat "$tmp/endpoint")" -H 'Content-Type: application/json' \
      -d '{}') || true
    [ "$code" = 401 ] && return 0
    sleep 3
  done
  echo "the endpoint without a token answers $code, not 401"
  return 1
}

# The tokens, the endpoint discovery lists for each person, the airlock's setting by the backend's own row, its pods,
# and what the first person already keeps there: the erasure of step 8 counts that too.
prepare() {
  local issuer who endpoint keep
  for who in users:"$release" operators:"$api"; do
    issuer=$(http -f "${who#*:}/.well-known/oauth-protected-resource" | jq -er '.authorization_servers[0]')
    http -f "${issuer%/}/.well-known/openid-configuration" | jq -er .token_endpoint >"$tmp/${who%%:*}-token-url"
  done
  for who in first second admin; do auth "$who" >/dev/null || return 1; done
  subject first >"$tmp/sub1"
  subject second >"$tmp/sub2"
  [ "$(cat "$tmp/sub1")" != "$(cat "$tmp/sub2")" ] || { echo "$first and $second are one person"; return 1; }
  for who in first second; do
    endpoint=$(http -f "$release/v1/airlocks" -H @"$(auth "$who")" | jq -r --arg s "$space" --arg a "$airlock" \
      --arg v "$version" '.[] | select(.space == $s and .id == $a) | .versions[] | select(.version == $v) | .endpoint')
    [ -n "$endpoint" ] || { echo "discovery lists no $space/$airlock/$version for $who"; return 1; }
    echo "$endpoint" >"$tmp/endpoint"
  done
  keep=$(http -f "$api/v1/spaces/$space/airlocks/$airlock" -H @"$(auth admin)" | jq -c .conversations)
  [ "$(jq -r .keep <<<"$keep")" = true ] || { echo "$space/$airlock keeps no conversations: $keep"; return 1; }
  [ -n "$(pods)" ] || { echo "no airlock pod for $selector"; return 1; }
  sql -v sp="$space" -v al="$airlock" -v sub="$(cat "$tmp/sub1")" >"$tmp/baseline" <<'EOF'
SELECT count(DISTINCT c.id) || ' ' || count(e.conversation) FROM conversations c
  LEFT JOIN conversation_exchanges e ON e.conversation = c.id
  WHERE c.space = :'sp' AND c.airlock = :'al' AND c.subject = :'sub';
EOF
  wait_route
}

opened_lines() { k logs "$1" --all-containers 2>/dev/null | grep -F "$opened" || true; }
# How many open lines each of the version's pods has logged so far: what a step's lines come after.
snapshot() {
  local pod
  : >"$tmp/snapshot"
  for pod in $(pods); do echo "$pod $(opened_lines "$pod" | wc -l | tr -d ' ')" >>"$tmp/snapshot"; done
}
# The open lines logged since the snapshot; a pod that came since, or restarted, counts from its start.
opened_since() {
  local pod seen lines count
  for pod in $(pods); do
    seen=$(awk -v p="$pod" '$1 == p { print $2 }' "$tmp/snapshot")
    lines=$(opened_lines "$pod")
    count=$(printf '%s' "$lines" | grep -c . || true)
    [ -n "$seen" ] && [ "$seen" -le "$count" ] || seen=0
    [ "$count" -gt "$seen" ] && printf '%s\n' "$lines" | tail -n "$((count - seen))"
  done
  return 0
}
# <n>: exactly one open since the snapshot, which recalled n questions.
expect_opened() {
  local lines=""
  for _ in $(seq 1 20); do
    lines=$(opened_since)
    [ -n "$lines" ] && break
    sleep 1
  done
  echo "opened since the step began: ${lines:-nothing}"
  [ -n "$lines" ] && [ "$(printf '%s\n' "$lines" | wc -l | tr -d ' ')" = 1 ] || return 1
  [ "$(printf '%s\n' "$lines" | sed -n 's/.*questions=\([0-9]*\).*/\1/p')" = "$1" ]
}

# <who> <conversation>: the run's question, as a script asks, the whole exchange as JSON; 200 or the step fails.
ask() {
  local code
  code=$(jq -nc --arg m "$question" --arg c "$2" '{message: $m, conversation: $c}' \
    | http -o "$tmp/answer.json" -w '%{http_code}' "$(cat "$tmp/endpoint")" -H @"$(auth "$1")" \
      -H 'Content-Type: application/json' -H 'Accept: application/json' --data-binary @-)
  echo "$1 asks naming $2: $code $(jq -c '{dont_know, trace_id}' "$tmp/answer.json" 2>/dev/null || true)"
  [ "$code" = 200 ]
}

step_first() { snapshot; ask first "$c1"; expect_opened 0; }
step_again() { snapshot; ask first "$c1"; jq -r '.trace_id // ""' "$tmp/answer.json" >"$tmp/trace"; expect_opened 1; }
step_other_conversation() { snapshot; ask first "$c2"; expect_opened 0; }
step_other_person() { snapshot; ask second "$c1"; expect_opened 0; }

# Replaced, not merely restarted in place: none of the pods before is among those after.
step_restart() {
  local deployment before after uid
  deployment=$(k get deployment -l "$selector" -o jsonpath='{.items[0].metadata.name}')
  [ -n "$deployment" ] || { echo "no Deployment for $selector"; return 1; }
  snapshot
  before=$(k get pods -l "$selector" -o jsonpath='{range .items[*]}{.metadata.uid}{"\n"}{end}')
  k rollout restart "deployment/$deployment"
  k rollout status "deployment/$deployment" --timeout=600s
  after=$(k get pods -l "$selector" -o json \
    | jq -r '.items[] | select(.metadata.deletionTimestamp == null) | .metadata.uid')
  echo "pods before: $(echo "$before" | tr '\n' ' ')after: $(echo "$after" | tr '\n' ' ')"
  [ -n "$after" ] || { echo "no pod after the restart"; return 1; }
  for uid in $before; do
    if printf '%s\n' "$after" | grep -qx "$uid"; then echo "pod $uid was not replaced"; return 1; fi
  done
  wait_route
  ask first "$c1"
  expect_opened 2
}

# The three conversations by their ids; then a dump of what holds questions, sealed. With sealed audit lines a
# question can be nowhere else, so the dump is the whole database; with clear ones the trail holds the text by
# design, and the dump is the conversation tables and the key directory alone.
step_database() {
  local rows text=""
  rows=$(sql -v sp="$space" -v al="$airlock" -v s1="$(cat "$tmp/sub1")" -v s2="$(cat "$tmp/sub2")" -v c1="$c1" \
    -v c2="$c2" <<'EOF'
SELECT CASE subject WHEN :'s1' THEN 'first' ELSE 'second' END || ' ' || conversation_id FROM conversations
  WHERE space = :'sp' AND airlock = :'al' AND subject IN (:'s1', :'s2') AND conversation_id IN (:'c1', :'c2')
  ORDER BY 1;
EOF
  )
  echo "conversations: $(echo "$rows" | tr '\n' ',')"
  [ "$rows" = "$(printf 'first %s\nfirst %s\nsecond %s' "$c1" "$c2" "$c1")" ]
  for _ in $(seq 1 30); do
    text=$(sql -v sp="$space" -v al="$airlock" -v t="$(cat "$tmp/trace")" <<'EOF'
SELECT coalesce(body::jsonb ->> 'text', 'clear') FROM audit_events
  WHERE space = :'sp' AND airlock = :'al' AND trace_id = :'t';
EOF
    )
    [ -n "$text" ] && break
    sleep 2
  done
  echo "the audit line of step 2: ${text:-not stored}"
  case $text in
    sealed)
      k exec deployment/db -c postgres -- pg_dump -U aisolate -d aisolate --data-only >"$tmp/dump.sql"
      echo "audit lines sealed: the dump is the whole database" >"$tmp/note" ;;
    clear)
      k exec deployment/db -c postgres -- pg_dump -U aisolate -d aisolate --data-only -t conversations \
        -t conversation_exchanges -t conversation_events -t person_keys >"$tmp/dump.sql"
      echo "audit lines in clear: the dump is conversations, conversation_exchanges, conversation_events and" \
        "person_keys alone" >"$tmp/note" ;;
    *) return 1 ;;
  esac
  echo "dump: $(wc -c <"$tmp/dump.sql" | tr -d ' ') bytes," \
    "$(grep -cF "$marker" "$tmp/dump.sql" || true) lines holding the marker"
  grep -qF "$c1" "$tmp/dump.sql" || { echo "the dump holds no conversation of the run"; return 1; }
  ! grep -qF "$marker" "$tmp/dump.sql"
}

# The list answers summaries; the line itself, with its conversation, is one event's.
step_audit() {
  local trace id=""
  trace=$(cat "$tmp/trace")
  echo "step 2's trace: ${trace:-none}"
  echo "$trace" | grep -Eqx '[0-9a-f]{32}'
  for _ in $(seq 1 30); do
    id=$(http -f -G "$api/v1/audit/events" -H @"$(auth admin)" --data-urlencode "space=$space" \
      --data-urlencode "airlock=$airlock" --data-urlencode "version=$version" --data-urlencode "trace_id=$trace" \
      | jq -r '.events[0].id // empty')
    [ -n "$id" ] && break
    sleep 2
  done
  [ -n "$id" ] || { echo "no audit line with that trace"; return 1; }
  http -f "$api/v1/audit/events/$id" -H @"$(auth admin)" >"$tmp/event.json"
  echo "audit line $id: $(jq -c '.event | {trace_id, conversation, text, outcome}' "$tmp/event.json")"
  [ "$(jq -r .event.trace_id "$tmp/event.json")" = "$trace" ]
  [ "$(jq -r .event.conversation "$tmp/event.json")" = "$c1" ]
}

step_erase() {
  local code kept want
  want=$(awk '{ print $1 + 2 " " $2 + 4 }' "$tmp/baseline")
  code=$(http -o "$tmp/erased.json" -w '%{http_code}' -X DELETE -G "$api/v1/conversations" -H @"$(auth admin)" \
    --data-urlencode "subject=$(cat "$tmp/sub1")" --data-urlencode "space=$space" --data-urlencode "airlock=$airlock")
  echo "erasure: $code $(cat "$tmp/erased.json"); before the run $first kept $(cat "$tmp/baseline") there"
  [ "$code" = 200 ]
  [ "$(jq -r '"\(.conversations) \(.exchanges)"' "$tmp/erased.json")" = "$want" ]
  snapshot
  ask first "$c1"
  expect_opened 0
  kept=$(sql -v sp="$space" -v al="$airlock" -v s2="$(cat "$tmp/sub2")" -v c1="$c1" <<'EOF'
SELECT count(e.conversation) FROM conversations c JOIN conversation_exchanges e ON e.conversation = c.id
  WHERE c.space = :'sp' AND c.airlock = :'al' AND c.subject = :'s2' AND c.conversation_id = :'c1';
EOF
  )
  echo "$second's conversation: $kept exchange(s)"
  [ "$kept" = 1 ]
}

# As step(): in an if or under a ||, the subshell's errexit would be ignored.
set +e
( set -e; prepare ) >"$tmp/step.log" 2>&1
rc=$?
set -e
if [ "$rc" != 0 ]; then
  echo "FAIL preparation: the hosts' identity providers, the three people's tokens, discovery, the airlock's setting"
  cat "$tmp/step.log"
  diagnose
  exit 1
fi
erased=$(awk '{ print $1 + 2 " conversations and " $2 + 4 " exchanges" }' "$tmp/baseline")
echo "run $run: $space/$airlock/$version at $(cat "$tmp/endpoint"), conversations $c1 and $c2"
step "1. $first asks naming C1: 200, opened with questions=0" step_first
step "2. $first asks again naming C1: questions=1" step_again
step "3. $first asks naming C2: questions=0" step_other_conversation
step "4. $second asks naming C1: questions=0" step_other_person
step "5. the airlock's pods replaced (rollout restart); $first asks naming C1: questions=2" step_restart
step "6. the database keeps the 3 conversations, and a data-only dump holds no question's marker" step_database
step "7. the audit line of step 2 names conversation C1" step_audit
step "8. the admin erases $first's: $erased go; C1 opens with questions=0; $second's stays" step_erase
echo "done: 8 steps passed (${SECONDS}s)"
