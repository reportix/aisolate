#!/usr/bin/env bash
# WARNING: a run changes the install it is given. It asks questions as the two people; the version answers nothing
# while its pods are replaced (step 5); as the first person it deletes one of their conversations (step 14); it
# ERASES every conversation the first person has in that airlock (step 15), then deletes, as them, all of theirs there
# (step 16); the run's audit lines, the erasure's record and the second person's conversation stay behind. Step 6
# copies the whole database, every person's sealed rows and the ciphertext of their keys included, to a temporary
# file on the machine running the script, owner-only, removed when the step ends and at any exit. Run it on a test
# install.
#
# The conversations end to end on a running install: one version of an airlock that keeps conversations
# (spec.conversations.keep) and lists a memory handler, asked by two people the airlock admits. Each step is one
# assertion: the second question of a conversation recalls the first; another conversation and another person do
# not; memory survives the airlock's pods being replaced; no question and no answer is in the backend's database in
# clear, in any form a column could hold it; the audit line names its conversation; discovery says the airlock keeps
# conversations; a person lists, reads and deletes their own conversations and nobody else's; a person the airlock
# does not admit is refused; the admin's counts are numbers alone; the admin's erasure removes one person's
# conversations and nobody else's. One line per step; the first FAIL prints the step's output with the pods and their
# logs, and exits 1.
#
# The history steps (8 to 14 and 16): step 8 asks discovery on the release host as the first person; steps 9 to 12,
# 14 and 16 ask as a client does, each person with their own token, at the version's path beside its chat endpoint
# (the endpoint discovery lists, /chat replaced by /conversations); step 13 asks the backend's host for the admin's
# counts. They read statuses, Cache-Control, which every answer of the version's path, a refusal too, must hold
# no-store, and of the list and of a read the run's two conversations' ids, exchange counts and positions; a title, a
# question and an answer are compared inside the script and never printed, and the admin's counts are printed as
# their five numbers alone. They leave behind what
# the steps before them leave, less what they delete: the first person's C2 (step 14), and every conversation of the
# first person's in that airlock (step 16), which records no erasure; the second person's C1, with its two
# exchanges, stays; the outsider is only refused, and has nothing there.
#
# The counts come from the version's airlock pods' log lines `conversation_opened airlock=<space>/<airlock>
# questions=<n>` written since the step began, never from text. That line names no person and no conversation, so the
# version must be otherwise idle while the script runs. A step fails when its window holds a `conversation not opened
# for <space>/<airlock>` line, when its open is in another pod than the exchange's audit line (where the pods print
# their audit lines), or when a pod's log rotated or its container restarted during the step. Every question carries
# a marker made for the run.
#
# The install: the chart with the AIsolate UI (headless=false), so its backend's database is the Deployment db; the
# kube context may exec into it, read the airlock pods' logs and restart the version's airlock Deployment. Every
# question, token and erasure goes through the two hosts as a client's would; the identity providers are the ones
# each host names (/.well-known/oauth-protected-resource), each issuing tokens to a password grant of the client
# given. A run leaves the first person no conversation there; one that fails before step 16 leaves theirs, which the
# next run counts as it starts, so it can run again. Needs bash 3.2 or newer, curl, jq, kubectl, od and base64.
#
#   --api-host <url>             the backend's host, scheme included (https://api.aisolate.example.com)
#   --airlock-host <url>         the release host, discovery and the airlocks (https://aisolate.example.com)
#   --connect-to <addr>:<port>   every host through this address, for example a port-forward to the ingress
#                                controller (127.0.0.1:8080); left out, each host as it resolves
#   --context <ctx>              the kube context of the install
#   --namespace <ns>             its namespace
#   --space <id>, --airlock <id>, --version <name>
#                                the version asked; its airlock keeps conversations
#   --first <user>, --second <user>
#                                two people the airlock admits, at the users' identity provider
#   --outsider <user>            a person at the users' identity provider the airlock does not admit
#   --admin <user>               an admin (aisolate-admin) at the operators' identity provider
#   --users-client <id>          the client the three people sign in with; default aisolate-chat
#   --operators-client <id>      the client the admin signs in with; default aisolate-ui
# The passwords come from the environment, never the command line: E2E_FIRST_PASSWORD, E2E_SECOND_PASSWORD,
# E2E_OUTSIDER_PASSWORD and E2E_ADMIN_PASSWORD.
set -euo pipefail

usage() {
  echo "usage: $0 --api-host <url> --airlock-host <url> [--connect-to <addr>:<port>] --context <ctx>" \
    "--namespace <ns> --space <id> --airlock <id> --version <name> --first <user> --second <user>" \
    "--outsider <user> --admin <user> [--users-client <id>] [--operators-client <id>]; passwords in" \
    "E2E_FIRST_PASSWORD, E2E_SECOND_PASSWORD, E2E_OUTSIDER_PASSWORD, E2E_ADMIN_PASSWORD" >&2
  echo "WARNING: it erases and deletes the first person's conversations in that airlock, replaces the version's pods" \
    "and copies the whole database to a temporary file here: run it on a test install" >&2
  exit 2
}
api="" release="" connect="" ctx="" ns="" space="" airlock="" version="" first="" second="" outsider="" admin=""
users_client=aisolate-chat operators_client=aisolate-ui
while [ $# -gt 0 ]; do
  case $1 in
    --api-host) api=${2:?$1 needs a value}; shift 2 ;;
    --airlock-host) release=${2:?$1 needs a value}; shift 2 ;;
    --connect-to) connect=${2:?$1 needs a value}; shift 2 ;;
    --context) ctx=${2:?$1 needs a value}; shift 2 ;;
    --namespace) ns=${2:?$1 needs a value}; shift 2 ;;
    --space) space=${2:?$1 needs a value}; shift 2 ;;
    --airlock) airlock=${2:?$1 needs a value}; shift 2 ;;
    --version) version=${2:?$1 needs a value}; shift 2 ;;
    --first) first=${2:?$1 needs a value}; shift 2 ;;
    --second) second=${2:?$1 needs a value}; shift 2 ;;
    --outsider) outsider=${2:?$1 needs a value}; shift 2 ;;
    --admin) admin=${2:?$1 needs a value}; shift 2 ;;
    --users-client) users_client=${2:?$1 needs a value}; shift 2 ;;
    --operators-client) operators_client=${2:?$1 needs a value}; shift 2 ;;
    *) usage ;;
  esac
done
for value in "$api" "$release" "$ctx" "$ns" "$space" "$airlock" "$version" "$first" "$second" "$outsider" \
  "$admin"; do
  [ -n "$value" ] || usage
done
for variable in E2E_FIRST_PASSWORD E2E_SECOND_PASSWORD E2E_OUTSIDER_PASSWORD E2E_ADMIN_PASSWORD; do
  [ -n "${!variable:-}" ] || { echo "$0 needs $variable" >&2; exit 2; }
done
for tool in curl jq kubectl od base64; do
  command -v "$tool" >/dev/null || { echo "$0 needs $tool" >&2; exit 2; }
done
api=${api%/} release=${release%/}

umask 077   # the tokens' header files and the copy of the database: owner-only
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
trap 'exit 130' INT TERM HUP   # an interrupted run still runs the EXIT trap, so the copy goes
random() { od -An -N"$1" -tx1 /dev/urandom | tr -d ' \n'; }
run=$(random 6)
c1=e2e-c1-$run c2=e2e-c2-$run
marker=e2e-marker-$run-$(random 8)
question="What is my notice period? $marker"
selector=aisolate.dev/role=airlock,aisolate.dev/space=$space
selector=$selector,aisolate.dev/airlock=$airlock,aisolate.dev/version=$version
opened="conversation_opened airlock=$space/$airlock questions="
not_opened="conversation not opened for $space/$airlock"

k() { kubectl --context "$ctx" -n "$ns" "$@"; }
# No request waits more than a minute; no curlrc is read; every host through --connect-to when it is given.
http() { curl -q -sS --max-time 60 ${connect:+--connect-to "::$connect"} "$@"; }
# The backend's database, as its owner over the pod's socket; the values in psql variables, quoted by psql. The SQL
# comes as a here-string: no heredoc sits inside a command substitution.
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
    outsider)
      user=$outsider password=$E2E_OUTSIDER_PASSWORD url=$(cat "$tmp/users-token-url") client=$users_client ;;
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
# would switch off; its output is shown only when it fails. A step may leave a note of what it checked.
step() {
  local title=$1 start=$SECONDS rc
  shift
  set +e
  ( set -e; "$@" ) >"$tmp/step.log" 2>&1
  rc=$?
  set -e
  if [ "$rc" = 0 ]; then
    echo "PASS $title ($((SECONDS - start))s)"
    if [ -f "$tmp/note" ]; then echo "  checked: $(cat "$tmp/note")"; rm -f "$tmp/note"; fi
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

# The tokens, the endpoint discovery lists for each person and the history path beside it, the airlock's setting by
# the backend's own row, its pods, and what the first person already keeps there and the erasures recorded for them:
# steps 15 and 16 count beyond those.
prepare() {
  local issuer who endpoint keep
  for who in users:"$release" operators:"$api"; do
    issuer=$(http -f "${who#*:}/.well-known/oauth-protected-resource" | jq -er '.authorization_servers[0]')
    http -f "${issuer%/}/.well-known/openid-configuration" | jq -er .token_endpoint >"$tmp/${who%%:*}-token-url"
  done
  for who in first second outsider admin; do auth "$who" >/dev/null || return 1; done
  subject first >"$tmp/sub1"
  subject second >"$tmp/sub2"
  subject outsider >"$tmp/sub3"
  [ "$(cat "$tmp/sub1")" != "$(cat "$tmp/sub2")" ] || { echo "$first and $second are one person"; return 1; }
  for who in sub1 sub2; do
    [ "$(cat "$tmp/sub3")" != "$(cat "$tmp/$who")" ] || { echo "$outsider is $first or $second"; return 1; }
  done
  for who in first second; do
    endpoint=$(http -f "$release/v1/airlocks" -H @"$(auth "$who")" | jq -r --arg s "$space" --arg a "$airlock" \
      --arg v "$version" '.[] | select(.space == $s and .id == $a) | .versions[] | select(.version == $v) | .endpoint')
    [ -n "$endpoint" ] || { echo "discovery lists no $space/$airlock/$version for $who"; return 1; }
    echo "$endpoint" >"$tmp/endpoint"
  done
  case $endpoint in
    */chat) echo "${endpoint%/chat}/conversations" >"$tmp/history" ;;
    *) echo "the endpoint $endpoint is no chat endpoint: no history path beside it"; return 1 ;;
  esac
  keep=$(http -f "$api/v1/spaces/$space/airlocks/$airlock" -H @"$(auth admin)" | jq -c .conversations)
  [ "$(jq -r .keep <<<"$keep")" = true ] || { echo "$space/$airlock keeps no conversations: $keep"; return 1; }
  [ -n "$(pods)" ] || { echo "no airlock pod for $selector"; return 1; }
  sql -v sp="$space" -v al="$airlock" -v sub="$(cat "$tmp/sub1")" >"$tmp/baseline" <<<"
    SELECT count(DISTINCT c.id) || ' ' || count(e.conversation) FROM conversations c
      LEFT JOIN conversation_exchanges e ON e.conversation = c.id
      WHERE c.space = :'sp' AND c.airlock = :'al' AND c.subject = :'sub';
    SELECT count(*) FROM conversation_events
      WHERE subject = :'sub' AND space = :'sp' AND airlock = :'al' AND action = 'erased';"
  wait_route
}

# A pod's whole log. Its errors fail the step: a missing pods/log permission is no "nothing logged".
pod_log() { k logs "$1" --all-containers; }
# How many lines each of the version's pods has logged so far: a step's window is what comes after.
snapshot() {
  local list pod
  list=$(pods) || return 1
  : >"$tmp/snapshot"
  for pod in $list; do
    pod_log "$pod" >"$tmp/log" || return 1
    echo "$pod $(wc -l <"$tmp/log" | tr -d ' ')" >>"$tmp/snapshot"
  done
}
# The lines each pod logged since the snapshot, as "<pod> <line>", in $tmp/window. A pod that came since counts from
# its start; a pod whose log is shorter than at the snapshot (rotated, or its container restarted) fails the step.
window() {
  local list pod seen count
  list=$(pods) || return 1
  : >"$tmp/window"
  for pod in $list; do
    pod_log "$pod" >"$tmp/log" || return 1
    count=$(wc -l <"$tmp/log" | tr -d ' ')
    seen=$(awk -v p="$pod" '$1 == p { print $2 }' "$tmp/snapshot")
    seen=${seen:-0}
    if [ "$count" -lt "$seen" ]; then
      echo "the log of $pod is shorter than at the step's start: it rotated or its container restarted"
      return 1
    fi
    tail -n "+$((seen + 1))" "$tmp/log" | sed "s/^/$pod /" >>"$tmp/window"
  done
}
# <n>: in the window, exactly one open of this airlock, which recalled n questions, and no failed open; when the pods
# print their audit lines, the open is in the pod that wrote the line of the exchange just answered.
expect_opened() {
  local trace pod audited
  trace=$(jq -r '.trace_id // ""' "$tmp/answer.json")
  for _ in $(seq 1 20); do
    window || return 1
    grep -F "$opened" "$tmp/window" >"$tmp/opened" || true
    [ -s "$tmp/opened" ] && break
    sleep 1
  done
  for _ in $(seq 1 10); do
    grep -F "\"trace_id\":\"$trace\"" "$tmp/window" | grep -F ' {"ts"' | cut -d' ' -f1 | sort -u >"$tmp/audited" \
      || true
    [ -s "$tmp/audited" ] && break
    sleep 1
    window || return 1
  done
  if grep -F "$not_opened" "$tmp/window"; then echo "a failed open in the step's window"; return 1; fi
  echo "opened since the step began: $(cat "$tmp/opened")"
  [ -s "$tmp/opened" ] && [ "$(wc -l <"$tmp/opened" | tr -d ' ')" = 1 ] || { echo "not exactly one open"; return 1; }
  pod=$(cut -d' ' -f1 "$tmp/opened")
  if [ -s "$tmp/audited" ]; then
    audited=$(tr '\n' ' ' <"$tmp/audited")
    [ "$audited" = "$pod " ] || { echo "the open is in $pod, the audit line of $trace in $audited"; return 1; }
    echo "the open and the audit line of $trace are both in $pod"
  else
    echo "no pod printed an audit line of ${trace:-the exchange}: the open is not tied to the request"
  fi
  [ "$(sed -n 's/.*questions=\([0-9]*\).*/\1/p' "$tmp/opened")" = "$1" ]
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

# Step 1's answer is kept aside: step 6 searches the database for it, step 10 reads it back.
step_first() { snapshot; ask first "$c1"; cp "$tmp/answer.json" "$tmp/answer1.json"; expect_opened 0; }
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
  [ -n "$before" ] || { echo "no pod of the version before the restart"; return 1; }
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

# The marker as a stored question could hold it: as text, as the lowercase hex of its UTF-8 bytes (how pg_dump prints
# a bytea), and as base64 and base64url at each of the three offsets it can start at within base64's groups of three
# bytes, less the characters at either end that a neighbouring byte also decides. One form a line, none empty.
forms() {
  local k b64 start end
  printf '%s\n' "$marker"
  printf '%s' "$marker" | od -An -v -tx1 | tr -d ' \n'
  echo
  for k in 0 1 2; do
    b64=$(printf '%.*s%s' "$k" "xx" "$marker" | base64 | tr -d '\n')
    start=$(((8 * k + 5) / 6)) end=$(((8 * k + 8 * ${#marker}) / 6))
    printf '%s\n' "${b64:$start:$((end - start))}" | sed 'p;y|+/|-_|'
  done
}
# <file>: the numbers of its lines that hold any form of the marker; never the lines themselves.
find_marker() { grep -nF -f "$tmp/forms" "$1" | cut -d: -f1 || true; }
# Before the search is trusted: the marker in clear, in hex and in base64 at each offset is found, and another
# marker of the same shape is not.
self_test() {
  local k found
  {
    printf 'before %s after\n' "$marker"
    printf '\\\\x%s\n' "$(printf '<<%s>>' "$marker" | od -An -v -tx1 | tr -d ' \n')"
    for k in 0 1 2; do printf '%.*s%s?' "$k" "Q:" "$marker" | base64 | tr -d '\n'; echo; done
    printf 'e2e-marker-%s-%s\n' "$(random 6)" "$(random 8)"
  } >"$tmp/sample"
  found=$(find_marker "$tmp/sample" | tr '\n' ' ')
  echo "the search's self-test: sample lines 1 to 5 hold the marker, 6 another; found in $found"
  [ "$found" = "1 2 3 4 5 " ]
}

# <document>: the first and the last byte of its answer's text, counted from 1: what lies within the quotes of the
# first "answer":"…" it holds, its escapes included. Nothing when there is none, or the text is empty. Neither JSON
# writer of the pods puts "answer":" anywhere else first: the answer is a document's first key, and a quote within a
# string is escaped.
answer_span() {
  LC_ALL=C awk '{ doc = doc (NR > 1 ? "\n" : "") $0 }
    END {
      s = index(doc, "\"answer\":\"")
      if (s == 0) exit
      s += 10
      for (i = s; i <= length(doc); i++) {
        c = substr(doc, i, 1)
        if (c == "\\") i++
        else if (c == "\"") { if (i > s) print s, i - 1; exit }
      }
    }' "$1"
}
# <document>: every run of 40 bytes of an answer document that holds a byte of its answer's text, one a line, three
# ways: as the document holds it, as COPY prints it in a text column (each backslash doubled), and as the lowercase hex
# pg_dump prints a bytea in. The document, not the text alone: it is what the backend keeps, byte for byte (H3), so a
# copy kept unsealed holds these runs whatever the answer is, however short, however many its lines, whatever its
# writer escaped. Runs that hold none of the answer are left out: the document's trace id and revision are rightly in
# clear in the audit line's body. A run of 40 characters holds one of 40 bytes, so finding none of these finds none of
# those.
runs() {
  local first last
  read -r first last <<<"$(answer_span "$1")"
  [ -n "$last" ] || return 0
  LC_ALL=C awk -v first="$first" -v last="$last" '{ doc = doc (NR > 1 ? "\n" : "") $0 }
    END {
      for (w = (first > 40 ? first - 39 : 1); w <= last && w + 39 <= length(doc); w++) {
        run = substr(doc, w, 40)
        if (index(run, "\n")) continue
        print run
        if (!index(run, "\\")) continue
        copied = ""
        for (k = 1; k <= 40; k++) { c = substr(run, k, 1); copied = copied c (c == "\\" ? c : "") }
        print copied
      }
    }' "$1"
  # byte w of the document is the hex's characters 2w - 1 and 2w
  od -An -v -tx1 "$1" | tr -d ' \n' | LC_ALL=C awk -v first="$first" -v last="$last" '{
    for (w = (first > 40 ? first - 39 : 1); w <= last && 2 * w + 78 <= length($0); w++) print substr($0, 2 * w - 1, 80)
  }'
}
# <runs> <file>: the numbers of the file's lines that hold any of the runs, byte for byte; never the lines themselves.
find_runs() { LC_ALL=C grep -nF -f "$1" "$2" | cut -d: -f1 || true; }
# <document>: two lines of a dump that keeps it unsealed, a text column's as COPY prints it, then a bytea's in hex.
planted() {
  printf '1\t%s\n' "$(LC_ALL=C sed 's/\\/\\\\/g' "$1")"
  printf '2\t\\\\x%s\n' "$(od -An -v -tx1 "$1" | tr -d ' \n')"
}
# Before that search is trusted: step 1's document planted as a dump would hold it unsealed is found, in a text column
# and in a bytea, while 39 bytes of a run and another line are not. Then the same for two answers made here, whatever
# step 1's was: one of short lines, which no run of its text alone covers, and a bare "I don't know"; beside each, the
# line an audit body holds of the same document, its trace id and revision, which must not be found.
runs_self_test() {
  local found trace made text
  {
    planted "$tmp/answer1.json"
    head -n 1 "$tmp/runs" | cut -b 1-39
    printf 'e2e-answer-%s\n' "$(random 8)"
  } >"$tmp/sample"
  found=$(find_runs "$tmp/runs" "$tmp/sample" | tr '\n' ' ')
  echo "the answer's search self-test, step 1's: sample lines 1 and 2 hold the document, 3 and 4 not; found in $found"
  [ "$found" = "1 2 " ]
  trace=$(random 16)
  for made in "short lines" "I don't know"; do
    text="I don't know"
    [ "$made" = "short lines" ] && text=$'Your notice period:\n- three months\n- per the staff handbook\n- in writing'
    jq -nc --arg a "$text" --arg t "$trace" \
      '{answer: $a, dont_know: false, segments: [], revision: "r1", trace_id: $t}' >"$tmp/made.json"
    runs "$tmp/made.json" >"$tmp/made.runs"
    { planted "$tmp/made.json"; printf '3\t{"ts":"x","trace_id":"%s","revision":"r1"}\n' "$trace"; } >"$tmp/sample"
    found=$(find_runs "$tmp/made.runs" "$tmp/sample" | tr '\n' ' ')
    echo "a made answer, $made: sample lines 1 and 2 hold it, 3 its trace id; found in $found"
    [ "$found" = "1 2 " ]
  done
}
# <dump> <line numbers>: each with the table the dump copies there, so that a hit can be placed once the copy is
# gone; never the line itself.
placed() {
  awk -v hits=" $2 " '/^COPY / { table = $2 } index(hits, " " NR " ") { print NR " in " table }' "$1" | tr '\n' ' '
}

# The three conversations by their ids; then the marker searched for wherever a question could be stored. In SQL:
# every bytea column the catalogue lists, the run's own exchanges first. In a data-only dump of the whole database, as
# text, hex and base64, after two controls that the dump holds what the search covers: the run's conversation id and
# the hex of one of its stored questions. In the same dump, every run of 40 bytes of step 1's answer document that
# holds a byte of its answer, as text, as COPY prints it and as hex, after a self-test of that search and a control
# that the dump holds the hex of that answer as it is stored. The audit line of step 2 must be sealed: a clear line
# holds its question in clear, by design of the clear format, so it fails the step.
step_database() {
  local rows mode exchanges columns column stored answer hits bytes
  trap 'rm -f "$tmp/dump.sql"' EXIT   # this step's subshell: the copy of the database goes however it ends
  rows=$(sql -v sp="$space" -v al="$airlock" -v s1="$(cat "$tmp/sub1")" -v s2="$(cat "$tmp/sub2")" -v c1="$c1" \
    -v c2="$c2" <<<"
    SELECT CASE subject WHEN :'s1' THEN 'first' ELSE 'second' END || ' ' || conversation_id FROM conversations
      WHERE space = :'sp' AND airlock = :'al' AND subject IN (:'s1', :'s2') AND conversation_id IN (:'c1', :'c2')
      ORDER BY 1;")
  echo "conversations: $(echo "$rows" | tr '\n' ',')"
  [ "$rows" = "$(printf 'first %s\nfirst %s\nsecond %s' "$c1" "$c2" "$c1")" ]
  for _ in $(seq 1 30); do
    mode=$(sql -v sp="$space" -v al="$airlock" -v t="$(cat "$tmp/trace")" <<<"
      SELECT text_mode FROM audit_events WHERE space = :'sp' AND airlock = :'al' AND trace_id = :'t';")
    [ -n "$mode" ] && break
    sleep 2
  done
  echo "the audit line of step 2: ${mode:-not stored}"
  [ "$mode" = sealed ] || { echo "the audit line is not sealed: a clear line holds the question in clear"; return 1; }

  exchanges=$(sql -v sp="$space" -v al="$airlock" -v s1="$(cat "$tmp/sub1")" -v s2="$(cat "$tmp/sub2")" \
    -v c1="$c1" -v c2="$c2" -v m="$marker" <<<"
    SELECT count(*) || ' ' || count(*) FILTER (WHERE position(convert_to(:'m', 'UTF8') IN e.question) > 0)
      FROM conversation_exchanges e JOIN conversations c ON c.id = e.conversation
      WHERE c.space = :'sp' AND c.airlock = :'al' AND c.subject IN (:'s1', :'s2')
        AND c.conversation_id IN (:'c1', :'c2');")
  echo "the run's exchanges, and those whose question holds the marker's bytes: $exchanges"
  [ "$exchanges" = "5 0" ]
  columns=$(sql -v m="$marker" <<<"
    SELECT format('SELECT %L || '' '' || count(*) FROM %I.%I WHERE position(convert_to(%L, ''UTF8'') IN %I) > 0',
        table_schema || '.' || table_name || '.' || column_name, table_schema, table_name, :'m', column_name)
      FROM information_schema.columns
      WHERE data_type = 'bytea' AND table_schema NOT IN ('pg_catalog', 'information_schema')
      ORDER BY 1 \\gexec")
  echo "bytea columns, rows holding the marker's bytes: $(echo "$columns" | tr '\n' ',')"
  for column in question answer; do
    echo "$columns" | grep -q "\\.conversation_exchanges\\.$column 0\$" \
      || { echo "the catalogue lists no conversation_exchanges.$column"; return 1; }
  done
  if echo "$columns" | grep -qv ' 0$'; then echo "a bytea column holds the marker's bytes"; return 1; fi

  forms | grep -v '^$' >"$tmp/forms"
  self_test
  stored=$(sql -v sp="$space" -v al="$airlock" -v s1="$(cat "$tmp/sub1")" -v c1="$c1" <<<"
    SELECT encode(e.question, 'hex') FROM conversation_exchanges e JOIN conversations c ON c.id = e.conversation
      WHERE c.space = :'sp' AND c.airlock = :'al' AND c.subject = :'s1' AND c.conversation_id = :'c1'
      ORDER BY e.position LIMIT 1;")
  [ -n "$stored" ] || { echo "no stored question of the run"; return 1; }
  answer=$(sql -v sp="$space" -v al="$airlock" -v s1="$(cat "$tmp/sub1")" -v c1="$c1" <<<"
    SELECT encode(e.answer, 'hex') FROM conversation_exchanges e JOIN conversations c ON c.id = e.conversation
      WHERE c.space = :'sp' AND c.airlock = :'al' AND c.subject = :'s1' AND c.conversation_id = :'c1'
        AND e.position = 1;")
  [ -n "$answer" ] || { echo "step 1's answer is not kept"; return 1; }
  runs "$tmp/answer1.json" >"$tmp/runs"
  [ -s "$tmp/runs" ] || { echo "step 1's answer document holds no answer text to search for"; return 1; }
  runs_self_test
  k exec deployment/db -c postgres -- pg_dump -U aisolate -d aisolate --data-only >"$tmp/dump.sql"
  bytes=$(wc -c <"$tmp/dump.sql" | tr -d ' ')
  grep -qF "$c1" "$tmp/dump.sql" || { echo "the dump ($bytes bytes) holds no conversation of the run"; return 1; }
  grep -qF "$stored" "$tmp/dump.sql" || { echo "the dump ($bytes bytes) holds no stored question's hex"; return 1; }
  grep -qF "$answer" "$tmp/dump.sql" || { echo "the dump ($bytes bytes) holds no stored answer's hex"; return 1; }
  echo "controls: the dump holds $c1, and the hex of one of the run's stored questions and of step 1's stored answer"
  hits=$(find_marker "$tmp/dump.sql" | tr '\n' ' ')
  if [ -n "$hits" ]; then
    echo "dump: $bytes bytes; lines holding a form of the marker: $(placed "$tmp/dump.sql" "$hits")"
    return 1
  fi
  echo "dump: $bytes bytes; no line holds a form of the marker"
  hits=$(find_runs "$tmp/runs" "$tmp/dump.sql" | tr '\n' ' ')
  if [ -n "$hits" ]; then
    echo "lines holding a run of 40 bytes of step 1's answer document: $(placed "$tmp/dump.sql" "$hits")"
    return 1
  fi
  echo "no line holds any of the $(wc -l <"$tmp/runs" | tr -d ' ') runs of step 1's answer document"
  echo "$(echo "$columns" | wc -l | tr -d ' ') bytea columns by SQL; a dump of the whole database ($bytes bytes)" \
    "as text, hex and base64, whose controls held; no marker; no run of 40 bytes of step 1's answer document that" \
    "holds its answer, as text, as COPY prints it or as hex; step 2's audit line sealed" >"$tmp/note"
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

# <who> <method> <C1|C2|all> <status>: a history request as a client makes it, with that person's own token, at the
# version's path beside its chat endpoint, of the run's C1 or C2, or of all the person's conversations there. Its body
# in $tmp/history.json, never printed; a refusal's detail is the pod's own words. The status must be the one given,
# and every answer, a refusal too, must hold no-store in its Cache-Control.
hist() {
  local url code
  url=$(cat "$tmp/history")
  case $3 in
    C1) url=$url/$c1 ;;
    C2) url=$url/$c2 ;;
  esac
  code=$(http -o "$tmp/history.json" -D "$tmp/history.head" -w '%{http_code}' -X "$2" "$url" -H @"$(auth "$1")")
  echo "$1: $2 $3: $code"
  if [ "$code" != "$4" ]; then
    echo "not $4: $(jq -r '.detail? // empty' "$tmp/history.json" 2>/dev/null || true)"
    return 1
  fi
  tr -d '\r' <"$tmp/history.head" | grep -qi '^cache-control:.*no-store' \
    || { echo "its Cache-Control holds no no-store"; return 1; }
}
# The list in $tmp/history.json, as "C1 <exchanges>" for each of the run's conversations it holds, newest first: the
# ids of any other conversation are left out.
listed() {
  jq -r --arg c1 "$c1" --arg c2 "$c2" '[.conversations[] | select(.id == $c1 or .id == $c2)
    | (if .id == $c1 then "C1" else "C2" end) + " " + (.exchanges | tostring)] | join(", ")' "$tmp/history.json"
}

step_discovery() {
  local keeps
  keeps=$(http -f "$release/v1/airlocks" -H @"$(auth first)" \
    | jq -r --arg s "$space" --arg a "$airlock" \
      '[.[] | select(.space == $s and .id == $a) | .conversations | tostring] | join(",")')
  echo "discovery's conversations for $space/$airlock: ${keeps:-not listed}"
  [ "$keeps" = true ]
}

# The run's two first: nothing the first person kept before the run had an exchange since step 1.
step_list() {
  local first_two
  hist first GET all 200
  first_two=$(jq -r --arg c1 "$c1" --arg c2 "$c2" '[.conversations[:2][]
    | (if .id == $c1 then "C1" elif .id == $c2 then "C2" else "another" end) + " " + (.exchanges | tostring)]
    | join(", ")' "$tmp/history.json")
  echo "the list's first two: $first_two"
  [ "$first_two" = "C1 3, C2 1" ]
  jq -e --arg q "$question" '.conversations[0].title == ($q | .[:80])' "$tmp/history.json" >/dev/null \
    || { echo "C1's title is not step 1's question cut to 80 characters"; return 1; }
}

step_read() {
  local positions
  hist first GET C1 200
  positions=$(jq -c '[.exchanges[].position]' "$tmp/history.json")
  echo "C1: positions $positions; unreadable $(jq -c '[.exchanges[].unreadable]' "$tmp/history.json");" \
    "exchange 1's answer $(jq -r '.exchanges[0].answer | type' "$tmp/history.json")"
  [ "$positions" = "[1,2,3]" ]
  jq -e --arg c1 "$c1" --arg q "$question" \
    '.id == $c1 and all(.exchanges[]; .unreadable == false and .question == $q)' "$tmp/history.json" >/dev/null \
    || { echo "not C1, or an exchange unreadable or not the run's question"; return 1; }
  [ "$(jq -S '.exchanges[0].answer' "$tmp/history.json")" = "$(jq -S . "$tmp/answer1.json")" ] \
    || { echo "exchange 1's answer is not step 1's JSON answer"; return 1; }
}

# Of the run's conversations, the second person has their own C1 alone: the ones they kept from earlier runs are
# theirs too, and are left out. The first person's C2 is no conversation of theirs, to read or to delete.
step_others() {
  local theirs
  hist second GET all 200
  theirs=$(listed)
  echo "of the run's, $second's list holds: ${theirs:-none}"
  [ "$theirs" = "C1 1" ]
  hist second GET C2 404
  hist second DELETE C2 404
  hist first GET C2 200
  [ "$(jq -c '[.exchanges[].position]' "$tmp/history.json")" = "[1]" ] || { echo "$first's C2 changed"; return 1; }
}

# Admission comes before the id is looked at: a read and a delete are refused as the list is.
step_outsider() {
  hist outsider GET all 403
  hist outsider GET C1 403
  hist outsider DELETE C1 403
  hist outsider DELETE all 403
}

# Numbers alone: the body is searched for the marker in every form and for the run's ids before any of it is printed,
# and then only its five numbers are.
step_counts() {
  local code
  code=$(http -o "$tmp/stats.json" -w '%{http_code}' "$api/v1/spaces/$space/airlocks/$airlock/conversations/stats" \
    -H @"$(auth admin)")
  echo "the counts: $code"
  [ "$code" = 200 ]
  { forms | grep -v '^$'; printf '%s\n' "$c1" "$c2"; } >"$tmp/named"
  if grep -qF -f "$tmp/named" "$tmp/stats.json"; then
    echo "the counts' body holds the marker or a conversation's id"
    return 1
  fi
  echo "the counts: $(jq -c '{retention_days, conversations, people, exchanges, oldest}' "$tmp/stats.json")"
  jq -e '.conversations >= 3 and .people >= 2 and .exchanges >= 5 and .oldest != null' "$tmp/stats.json" >/dev/null
}

step_delete() {
  hist first DELETE C2 204
  hist first GET all 200
  echo "of the run's, $first's list holds: $(listed)"
  [ "$(listed)" = "C1 3" ]
  hist first GET C2 404
}

# The erasure: its counts, beyond what the first person kept before the run C1 alone with its 3 exchanges, since they
# deleted C2 at step 14; nothing of the first person's left there; its record; then the first person's C1 starts
# afresh while the second person's still opens with its question.
step_erase() {
  local code want after
  want=$(head -n 1 "$tmp/baseline" | awk '{ print $1 + 1 " " $2 + 3 }')
  code=$(http -o "$tmp/erased.json" -w '%{http_code}' -X DELETE -G "$api/v1/conversations" -H @"$(auth admin)" \
    --data-urlencode "subject=$(cat "$tmp/sub1")" --data-urlencode "space=$space" --data-urlencode "airlock=$airlock")
  echo "erasure: $code $(cat "$tmp/erased.json"); before the run $first kept $(head -n 1 "$tmp/baseline") there"
  [ "$code" = 200 ]
  [ "$(jq -r '"\(.conversations) \(.exchanges)"' "$tmp/erased.json")" = "$want" ]
  after=$(sql -v sp="$space" -v al="$airlock" -v sub="$(cat "$tmp/sub1")" <<<"
    SELECT count(*) FROM conversations WHERE space = :'sp' AND airlock = :'al' AND subject = :'sub';
    SELECT count(*) FROM conversation_events
      WHERE subject = :'sub' AND space = :'sp' AND airlock = :'al' AND action = 'erased';
    SELECT conversations || ' ' || exchanges FROM conversation_events
      WHERE subject = :'sub' AND space = :'sp' AND airlock = :'al' AND action = 'erased' ORDER BY id DESC LIMIT 1;")
  echo "after it: $first's conversations there, the erasures recorded for them, the newest one's counts:" \
    "$(echo "$after" | tr '\n' ',')"
  [ "$after" = "$(printf '0\n%s\n%s' "$(($(sed -n 2p "$tmp/baseline") + 1))" "$want")" ]
  snapshot
  ask first "$c1"
  expect_opened 0
  snapshot
  ask second "$c1"
  expect_opened 1
}

# The person's own delete of all theirs there: none left, by the list and by the database, and no erasure recorded
# beyond step 15's, since those records are an admin's alone.
step_delete_all() {
  local after
  hist first DELETE all 204
  hist first GET all 200
  echo "$first's list: $(jq -c '{conversations: (.conversations | length), next_cursor}' "$tmp/history.json")"
  jq -e '.conversations == [] and .next_cursor == null' "$tmp/history.json" >/dev/null
  after=$(sql -v sp="$space" -v al="$airlock" -v sub="$(cat "$tmp/sub1")" <<<"
    SELECT count(*) FROM conversations WHERE space = :'sp' AND airlock = :'al' AND subject = :'sub';
    SELECT count(*) FROM conversation_events
      WHERE subject = :'sub' AND space = :'sp' AND airlock = :'al' AND action = 'erased';")
  echo "after it: $first's conversations there, the erasures recorded for them: $(echo "$after" | tr '\n' ',')"
  [ "$after" = "$(printf '0\n%s' "$(($(sed -n 2p "$tmp/baseline") + 1))")" ]
}

# As step(): in an if or under a ||, the subshell's errexit would be ignored.
set +e
( set -e; prepare ) >"$tmp/step.log" 2>&1
rc=$?
set -e
if [ "$rc" != 0 ]; then
  echo "FAIL preparation: the hosts' identity providers, the four people's tokens, discovery, the airlock's setting"
  cat "$tmp/step.log"
  diagnose
  exit 1
fi
erased=$(head -n 1 "$tmp/baseline" | awk '{ print $1 + 1 " conversations and " $2 + 3 " exchanges" }')
echo "run $run: $space/$airlock/$version at $(cat "$tmp/endpoint"), conversations $c1 and $c2"
step "1. $first asks naming C1: 200, opened with questions=0" step_first
step "2. $first asks again naming C1: questions=1" step_again
step "3. $first asks naming C2: questions=0" step_other_conversation
step "4. $second asks naming C1: questions=0" step_other_person
step "5. the airlock's pods replaced (rollout restart); $first asks naming C1: questions=2" step_restart
title="6. the database keeps the 3 conversations, and holds no question's marker in any form"
step "$title, nor a run of 40 characters of step 1's answer" step_database
step "7. the audit line of step 2 names conversation C1" step_audit
step "8. discovery lists $space/$airlock to $first with conversations true" step_discovery
title="9. $first lists C1 first with 3 exchanges, then C2 with 1; C1's title is step 1's question;"
step "$title no-store" step_list
step "10. $first reads C1: positions 1 to 3, exchange 1's answer step 1's JSON answer" step_read
step "11. $second lists C1 alone; their read and delete of C2 are 404; $first still has C2" step_others
step "12. $outsider, whom the airlock does not admit: list, read and delete are 403" step_outsider
step "13. the admin's counts: at least 3 conversations, 2 people and 5 exchanges, an oldest; no marker" step_counts
step "14. $first deletes C2: 204; their list lacks it, reading it is 404" step_delete
title="15. the admin erases $first's: $erased go, none left, the erasure recorded;"
step "$title C1 opens with questions=0 for $first, questions=1 for $second" step_erase
step "16. $first deletes all of theirs there: 204; their list is empty, no erasure recorded" step_delete_all
echo "done: 16 steps passed (${SECONDS}s)"
