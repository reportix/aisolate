#!/usr/bin/env bash
# WARNING: a run changes the install it is given. The person asks one question, which stays behind as their audit line
# (and in their default conversation when the airlock keeps conversations); the auditor's opening of that person's
# text and the developer's stay behind too, one closed and one expired, with their events on the record of openings.
# Step 2 copies the whole database, every person's sealed rows and the ciphertext of their keys included, to a
# temporary file on the machine running the script, owner-only, removed when the step ends and at any exit. Run it on a
# test install.
#
# Sealed audit text end to end on a running install (docs/audit.md, docs/api.md): nothing of a question is stored in
# clear, and its text is served only within a live opening. Each step is one assertion:
#   1. the install seals: GET /v1/audit/text answers sealed;
#   2. the person asks; their line (the version's newest whose user is theirs, after the ask began) is sealed with a
#      key_id and holds no question; the backend's database, copied whole, and the version's airlock pods' stdout hold
#      the question's marker in no form. Each search is trusted once it finds what it must: the copy holds the line's
#      hash and its question's ciphertext; one pod's stdout holds that ciphertext, and no container of the pods
#      restarted, and no pod came or went, between the ask and the search, since a container's stdout goes with it
#      (--no-stdout leaves the pods' stdout out, and says so);
#   3. the auditor requests an opening of that key over the line's day, today, for the airlock; the approver, another
#      person, approves it, open for an hour;
#   4. read within it, the line's opened.question holds the marker; the opening's record holds requested, approved,
#      key_unwrapped and read; the record of openings verifies;
#   5. the developer requests one for the space; the approver approves it; read within it, the line's opened.question
#      holds the marker; the developer's own list (view=mine) holds the request, and every opening's (view=all) is 403;
#   6. the auditor closes theirs; a read within it is 409 "the opening is closed", and its answer holds no marker;
#   7. the developer's is waited for until its expires_at and 90 seconds (the job that records an expiry runs once a
#      minute): it is expired, a read within it is 409 "the opening is expired" without the marker, and its record
#      holds expired, looked for during three more minutes: that job alone writes it, a read does not.
# One line per step; the first FAIL prints the step's output with the version's pods and their logs, and exits 1.
#
# The question carries a marker made for the run. The output never shows the question, its answer, a token or a
# password: where the marker is searched for, it says whether, or which line numbers hold it; a FAIL shows the pods'
# and the backend's last log lines as they are.
#
# The install: the chart with the AIsolate UI (headless: false), so it has a backend that seals (platform.audit.text
# sealed, the default) and whose database is the Deployment db; platform.audit.openings.hours: 1, since step 7 waits
# for an opening to expire, so a run lasts a little over an hour (step 3 fails at once on another value rather than
# wait hours); platform.audit.openings.approvals: 2, the default, so a request waits for an approver other than its
# requester; a model that answers. The kube context may exec into the db and read the airlock pods' logs. Four
# people: the person, whom the airlock admits, at the users' identity provider; at the operators', the auditor
# (aisolate-auditor), the approver (aisolate-audit-approver) and a developer of the space who holds none of the
# admin's, the auditor's or the approver's roles: the admin requests nothing, an auditor requests as an auditor, and
# each of the three reads every opening. Every question, token and call goes through the two hosts as a client's
# would; the identity providers are the ones each host names (/.well-known/oauth-protected-resource), each issuing
# tokens to a password grant of the client given. Needs bash 3.2 or newer, curl, jq, kubectl, od and base64.
#
#   --api-host <url>             the backend's host, scheme included (https://api.aisolate.example.com)
#   --airlock-host <url>         the release host, discovery and the airlocks (https://aisolate.example.com)
#   --connect-to <addr>:<port>   every host through this address, for example a port-forward to the ingress
#                                controller (127.0.0.1:8080); left out, each host as it resolves
#   --context <ctx>              the kube context of the install
#   --namespace <ns>             its namespace
#   --space <id>, --airlock <id>, --version <name>
#                                the version asked
#   --person <user>              a person the airlock admits, at the users' identity provider
#   --auditor <user>             an auditor (aisolate-auditor), at the operators' identity provider
#   --approver <user>            an approver (aisolate-audit-approver), at the operators' identity provider
#   --developer <user>           a developer of the space, at the operators' identity provider
#   --users-client <id>          the client the person signs in with; default aisolate-chat
#   --operators-client <id>      the client the other three sign in with; default aisolate-ui
#   --no-stdout                  for an install with platform.audit.stdout: false, whose pods print no audit line:
#                                step 2 searches no pod's stdout, as it says, since one that prints no line holds no
#                                ciphertext to trust the search by
# The passwords come from the environment, never the command line: E2E_PERSON_PASSWORD, E2E_AUDITOR_PASSWORD,
# E2E_APPROVER_PASSWORD and E2E_DEVELOPER_PASSWORD.
set -euo pipefail

usage() {
  echo "usage: $0 --api-host <url> --airlock-host <url> [--connect-to <addr>:<port>] --context <ctx>" \
    "--namespace <ns> --space <id> --airlock <id> --version <name> --person <user> --auditor <user>" \
    "--approver <user> --developer <user> [--users-client <id>] [--operators-client <id>] [--no-stdout];" \
    "passwords in E2E_PERSON_PASSWORD, E2E_AUDITOR_PASSWORD, E2E_APPROVER_PASSWORD, E2E_DEVELOPER_PASSWORD" >&2
  echo "WARNING: it leaves an audit line and two openings behind and copies the whole database to a temporary file" \
    "here; it lasts a little over an hour, on an install with platform.audit.openings.hours: 1: run it on a test" \
    "install" >&2
  exit 2
}
api="" release="" connect="" ctx="" ns="" space="" airlock="" version=""
person="" auditor="" approver="" developer=""
users_client=aisolate-chat operators_client=aisolate-ui stdout=true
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
    --person) person=${2:?$1 needs a value}; shift 2 ;;
    --auditor) auditor=${2:?$1 needs a value}; shift 2 ;;
    --approver) approver=${2:?$1 needs a value}; shift 2 ;;
    --developer) developer=${2:?$1 needs a value}; shift 2 ;;
    --users-client) users_client=${2:?$1 needs a value}; shift 2 ;;
    --operators-client) operators_client=${2:?$1 needs a value}; shift 2 ;;
    --no-stdout) stdout=false; shift ;;
    *) usage ;;
  esac
done
for value in "$api" "$release" "$ctx" "$ns" "$space" "$airlock" "$version" "$person" "$auditor" "$approver" \
  "$developer"; do
  [ -n "$value" ] || usage
done
for variable in E2E_PERSON_PASSWORD E2E_AUDITOR_PASSWORD E2E_APPROVER_PASSWORD E2E_DEVELOPER_PASSWORD; do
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
# A step's output goes to its log, shown only when it fails; step 7's wait of an hour says how it goes here instead.
exec 3>&1
random() { od -An -N"$1" -tx1 /dev/urandom | tr -d ' \n'; }
run=$(random 6)
marker=e2e-audit-$(random 12)
question="What can you help me with? $marker"
# The reason is kept in clear on the opening and its record: it names the run, never the marker.
reason="scripts/e2e-audit.sh, run $run"
selector=aisolate.dev/role=airlock,aisolate.dev/space=$space
selector=$selector,aisolate.dev/airlock=$airlock,aisolate.dev/version=$version

k() { kubectl --context "$ctx" -n "$ns" "$@"; }
# No request waits more than a minute, unless it says otherwise (curl takes the last --max-time); no curlrc is read;
# every host through --connect-to when it is given.
http() { curl -q -sS --max-time 60 ${connect:+--connect-to "::$connect"} "$@"; }
pods() {
  k get pods -l "$selector" -o json | jq -r '.items[] | select(.metadata.deletionTimestamp == null) | .metadata.name'
}
# The version's pods, one a line, sorted, each with its containers' restarts: "<pod> <container>=<restarts>,...". Taken
# before the ask and after the search: a restart between them takes the stdout of the ask with the container.
restarts() {
  k get pods -l "$selector" -o json | jq -r '.items[] | select(.metadata.deletionTimestamp == null)
    | .metadata.name + " " + ([.status.containerStatuses[]? | .name + "=" + (.restartCount | tostring)] | sort
      | join(","))' | sort
}

# <who>: a fresh token (they last minutes, a run more than an hour), its header in a file, so no token is on a
# command line.
auth() {
  local user password url client
  case $1 in
    person) user=$person password=$E2E_PERSON_PASSWORD url=$(cat "$tmp/users-token-url") client=$users_client ;;
    auditor) user=$auditor password=$E2E_AUDITOR_PASSWORD url=$(cat "$tmp/operators-token-url") \
      client=$operators_client ;;
    approver) user=$approver password=$E2E_APPROVER_PASSWORD url=$(cat "$tmp/operators-token-url") \
      client=$operators_client ;;
    developer) user=$developer password=$E2E_DEVELOPER_PASSWORD url=$(cat "$tmp/operators-token-url") \
      client=$operators_client ;;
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
# <who>: the claims of the token auth last fetched for them.
claims() {
  sed 's/^Authorization: Bearer //' "$tmp/auth-$1" \
    | jq -Rer 'split(".")[1] | gsub("-"; "+") | gsub("_"; "/") | . + ("=" * ((4 - length % 4) % 4)) | @base64d
      | fromjson'
}

# <who> <method> <path> [<JSON body>]: a call to the backend as that person, its answer in $tmp/answer.json, its status
# on stdout. Without -f: what several steps assert is a refusal's status and its detail.
backend() {
  if [ $# -gt 3 ]; then
    printf '%s' "$4" | http -o "$tmp/answer.json" -w '%{http_code}' -X "$2" "$api$3" -H @"$(auth "$1")" \
      -H 'Content-Type: application/json' --data-binary @-
  else
    http -o "$tmp/answer.json" -w '%{http_code}' -X "$2" "$api$3" -H @"$(auth "$1")"
  fi
}
# What an answer says besides any text: an opening's fields, a refusal's detail. A read within an opening carries the
# line's text in opened, which this leaves out; an answer that is no JSON (a proxy's page) is shown cut short.
said() {
  jq -c '{id, state, requester_role, from, to, space, airlock, decided_at, expires_at, ended_at, status, detail,
      errors} | with_entries(select(.value != null))' "$tmp/answer.json" 2>/dev/null \
    || head -c 300 "$tmp/answer.json"
}
# <who> <opening>: the line of step 2 read within the opening, as GET /v1/audit/events/{id}?opening= serves it.
read_within() { backend "$1" GET "/v1/audit/events/$(cat "$tmp/line-id")?opening=$2"; }
# The line read within an opening: opened, its question holding the marker. Says whether, never the question.
expect_opened() {
  local holds
  holds=$(jq --arg m "$marker" '(.opened.question // "") | contains($m)' "$tmp/answer.json")
  echo "opened.status $(jq -r '.opened.status // "absent"' "$tmp/answer.json"); opened.question holds the marker:" \
    "$holds"
  [ "$(jq -r '.opened.status // ""' "$tmp/answer.json")" = opened ] && [ "$holds" = true ]
}
# <status> <detail>: a read refused 409 with that detail, whose answer holds the marker in no form.
expect_refused() {
  local code=$1 hits
  echo "the read within it: $code $(said)"
  [ "$code" = 409 ]
  [ "$(jq -r .detail "$tmp/answer.json")" = "$2" ]
  hits=$(find_marker "$tmp/answer.json" | tr '\n' ' ')
  echo "lines of its answer holding a form of the marker: ${hits:-none}"
  [ -z "$hits" ]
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

# The tokens; the four are four people, the three at the operators' provider told apart by sub, since an approver
# never decides their own request; the person's user as their lines name it (the token's email, else its sub); the
# endpoint discovery lists for them; the developer a developer of the space, and not as the admin; the version's pods.
prepare() {
  local issuer who endpoint subs role
  for who in users:"$release" operators:"$api"; do
    issuer=$(http -f "${who#*:}/.well-known/oauth-protected-resource" | jq -er '.authorization_servers[0]')
    http -f "${issuer%/}/.well-known/openid-configuration" | jq -er .token_endpoint >"$tmp/${who%%:*}-token-url"
  done
  for who in person auditor approver developer; do auth "$who" >/dev/null || return 1; done
  subs=$(for who in auditor approver developer; do claims "$who" | jq -er .sub; done | sort -u | wc -l | tr -d ' ')
  [ "$subs" = 3 ] || { echo "$auditor, $approver and $developer are not three people"; return 1; }
  claims person | jq -er '.email // .sub' >"$tmp/user"
  endpoint=$(http -f "$release/v1/airlocks" -H @"$(auth person)" | jq -r --arg s "$space" --arg a "$airlock" \
    --arg v "$version" '.[] | select(.space == $s and .id == $a) | .versions[] | select(.version == $v) | .endpoint')
  [ -n "$endpoint" ] || { echo "discovery lists no $space/$airlock/$version for $person"; return 1; }
  echo "$endpoint" >"$tmp/endpoint"
  role=$(http -f "$api/v1/spaces/$space" -H @"$(auth developer)" | jq -r .caller_role) \
    || { echo "$developer may not open $space: not a developer of it"; return 1; }
  [ "$role" = developer ] || { echo "$developer is $role in $space, not a developer"; return 1; }
  [ -n "$(pods)" ] || { echo "no airlock pod for $selector"; return 1; }
}

step_text() {
  local code
  code=$(backend auditor GET /v1/audit/text)
  echo "GET /v1/audit/text: $code $(head -c 300 "$tmp/answer.json")"
  [ "$code" = 200 ]
  [ "$(jq -r .text "$tmp/answer.json")" = sealed ]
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
    printf 'e2e-audit-%s\n' "$(random 12)"
  } >"$tmp/sample"
  found=$(find_marker "$tmp/sample" | tr '\n' ' ')
  echo "the search's self-test: sample lines 1 to 5 hold the marker, 6 another; found in $found"
  [ "$found" = "1 2 3 4 5 " ]
}

# The person's newest line of the version, as the auditor lists it, in $tmp/line.json; its id on stdout, 0 for none.
# Explicit: called in $(...), where errexit is off, and a failed list would read as no line.
newest_line() {
  http -f -G "$api/v1/audit/events" -H @"$(auth auditor)" --data-urlencode "space=$space" \
    --data-urlencode "airlock=$airlock" --data-urlencode "version=$version" --data-urlencode "user=$(cat "$tmp/user")" \
    --data-urlencode limit=1 >"$tmp/line.json" || return 1
  jq -er '.events[0].id // 0' "$tmp/line.json"
}

# The run's question, as a script asks, the whole exchange as JSON. A 503 is asked again, three times in all: a
# person's first exchange on a sealing install makes their audit key, and the pod answers 503 "audit unavailable",
# writing no line, while it cannot be had; a model server may fail once. 200 or the step fails. The answer's text is
# not shown: a model may repeat the question.
ask() {
  local attempt code=""
  for attempt in 1 2 3; do
    code=$(jq -nc --arg m "$question" '{message: $m}' \
      | http --max-time 360 -o "$tmp/asked.json" -w '%{http_code}' "$(cat "$tmp/endpoint")" -H @"$(auth person)" \
        -H 'Content-Type: application/json' -H 'Accept: application/json' --data-binary @-) || true
    echo "$person asks, attempt $attempt: $code $(jq -c '{dont_know, trace_id, detail}' "$tmp/asked.json" 2>/dev/null \
      || true)"
    [ "$code" = 503 ] || break
    sleep 5
  done
  [ "$code" = 200 ]
}

# The line is told by its id, which the backend gives in the order it receives lines, above the newest before the ask:
# no clock of this machine is compared with the install's. When the answer names its trace, the line must name it too.
# Then the line, the database and the pods' stdout, each searched for the marker; the copy of the database is trusted
# once it holds two things of this very line: its hash and its question's ciphertext; the pods' stdout once one of them
# holds that ciphertext, and none restarted or came or went since the ask.
step_ask() {
  local before id trace line_user hits pod list printed="" bytes searched="" unsearched=""
  trap 'rm -f "$tmp/dump.sql"' EXIT   # this step's subshell: the copy of the database goes however it ends
  forms | grep -v '^$' >"$tmp/forms"
  self_test
  if [ "$stdout" = true ]; then restarts >"$tmp/restarts-before"; fi
  before=$(newest_line)
  echo "the person's newest line of the version before the ask: $before (0: none)"
  ask
  trace=$(jq -r '.trace_id // ""' "$tmp/asked.json")
  # An attempt the model server failed leaves a line too: with a trace, the line waited for is the answer's.
  id=0
  for _ in $(seq 1 45); do
    id=$(newest_line)
    if [ "$id" -gt "$before" ]; then
      [ -z "$trace" ] || [ "$(jq -r '.events[0].trace_id' "$tmp/line.json")" = "$trace" ] && break
    fi
    sleep 2
  done
  [ "$id" -gt "$before" ] || { echo "no line of $person's in $space/$airlock/$version after 90 s"; return 1; }
  jq -c '.events[0] | {id, ts, trace_id, outcome, text, key_id, opened}' "$tmp/line.json"
  line_user=$(jq -r '.events[0].user' "$tmp/line.json")
  [ "$(printf '%s' "$line_user" | tr '[:upper:]' '[:lower:]')" = \
    "$(tr '[:upper:]' '[:lower:]' <"$tmp/user")" ] || { echo "the line names another user"; return 1; }
  if [ -n "$trace" ]; then
    [ "$(jq -r '.events[0].trace_id' "$tmp/line.json")" = "$trace" ] \
      || { echo "the line's trace is not the answer's, $trace"; return 1; }
  fi
  [ "$(jq -r '.events[0].text' "$tmp/line.json")" = sealed ] || { echo "the line is not sealed"; return 1; }
  jq -r '.events[0].key_id' "$tmp/line.json" | grep -Eqx 'pk_[0-9a-f]{16}' || { echo "no key_id"; return 1; }
  jq -e '.events[0] | has("opened") | not' "$tmp/line.json" >/dev/null || { echo "opened, no opening named"; return 1; }
  echo "$id" >"$tmp/line-id"
  jq -r '.events[0].key_id' "$tmp/line.json" >"$tmp/key-id"
  # The line's own day in UTC, today when it was asked: the openings cover it whatever the clock says by step 3.
  jq -r '.events[0].ts[0:10]' "$tmp/line.json" >"$tmp/day"
  printf '%s' "$line_user" >"$tmp/line-user"

  [ "$(backend auditor GET "/v1/audit/events/$id")" = 200 ] || { echo "GET the line: $(said)"; return 1; }
  cp "$tmp/answer.json" "$tmp/event.json"
  echo "the line as stored: $(jq -c '.event | {text, question: has("question"), answer: has("answer"),
    grounding: has("grounding"), sealed_key_id: .sealed.key_id, sealed_parts: (.sealed.parts // {} | keys)}' \
    "$tmp/event.json")"
  jq -e --arg key "$(cat "$tmp/key-id")" '.event.text == "sealed" and .event.sealed.key_id == $key
    and (.event | has("question") or has("answer") or has("grounding") | not) and (has("opened") | not)
    and (.event.sealed.parts.question.c | type == "string" and length > 0)' "$tmp/event.json" >/dev/null
  hits=$(find_marker "$tmp/event.json" | tr '\n' ' ')
  echo "the line as served, lines holding a form of the marker: ${hits:-none}"
  [ -z "$hits" ]
  jq -r .hash "$tmp/event.json" >"$tmp/hash"
  # A hash read as null would be found in any dump, and the dump's control below would hold without checking anything.
  grep -Eqx '[0-9a-f]{64}' "$tmp/hash" \
    || { echo "the line as served has no hash: $(head -c 80 "$tmp/hash")"; return 1; }
  jq -r .event.sealed.parts.question.c "$tmp/event.json" >"$tmp/cipher"

  if [ "$stdout" = true ]; then
    list=$(cut -d' ' -f1 "$tmp/restarts-before")
    [ -n "$list" ] || { echo "no airlock pod for $selector at the ask"; return 1; }
    for pod in $list; do
      k logs "$pod" --all-containers >"$tmp/log" || { echo "no stdout of $pod, a pod of the ask"; return 1; }
      hits=$(find_marker "$tmp/log" | tr '\n' ' ')
      echo "stdout of $pod ($(wc -l <"$tmp/log" | tr -d ' ') lines), lines holding a form of the marker: ${hits:-none}"
      [ -z "$hits" ]
      if grep -qF "$(cat "$tmp/cipher")" "$tmp/log"; then printed="$printed $pod"; fi
    done
    restarts >"$tmp/restarts-after"
    if [ "$(cat "$tmp/restarts-before")" != "$(cat "$tmp/restarts-after")" ]; then
      echo "the version's pods and their containers' restarts at the ask:"
      cat "$tmp/restarts-before"
      echo "and after the search:"
      cat "$tmp/restarts-after"
      echo "a container restarted, or a pod came or went: the stdout of the ask may be gone, never searched"
      return 1
    fi
    echo "control: pods whose stdout holds the line's ciphertext:${printed:- none}"
    [ -n "$printed" ] || { echo "no pod's stdout holds the line, so the search is not trusted (an install with" \
      "platform.audit.stdout: false takes --no-stdout)"; return 1; }
    searched="and the stdout of $(echo "$list" | wc -w | tr -d ' ') pods, whose control held, "
  else
    echo "the pods' stdout: not searched (--no-stdout)"
    unsearched="; the pods' stdout not searched (--no-stdout)"
  fi

  k exec deployment/db -c postgres -- pg_dump -U aisolate -d aisolate --data-only >"$tmp/dump.sql"
  bytes=$(wc -c <"$tmp/dump.sql" | tr -d ' ')
  grep -qF "$(cat "$tmp/hash")" "$tmp/dump.sql" \
    || { echo "the dump ($bytes bytes) holds no hash of the line"; return 1; }
  grep -qF "$(cat "$tmp/cipher")" "$tmp/dump.sql" \
    || { echo "the dump ($bytes bytes) holds no ciphertext of the line's question"; return 1; }
  echo "controls: the dump holds the line's hash and its question's ciphertext"
  hits=$(find_marker "$tmp/dump.sql" | tr '\n' ' ')
  echo "dump: $bytes bytes; lines holding a form of the marker: ${hits:-none}"
  [ -z "$hits" ]
  echo "line $id sealed with $(cat "$tmp/key-id"), no question; a dump of the whole database ($bytes bytes), whose" \
    "controls held, ${searched}as text, hex and base64: no marker$unsearched" >"$tmp/note"
}

# <who>: a request for the line's key over the line's day, as that person; the auditor names the airlock, a developer
# the space alone. 201, waiting for an approver; its id in $tmp/<who>-opening.
request() {
  local body code
  if [ "$1" = auditor ]; then
    body=$(jq -nc --arg k "$(cat "$tmp/key-id")" --arg d "$(cat "$tmp/day")" --arg s "$space" --arg a "$airlock" \
      --arg r "$reason" '{key_id: $k, from: $d, to: $d, space: $s, airlock: $a, reason: $r}')
  else
    body=$(jq -nc --arg k "$(cat "$tmp/key-id")" --arg d "$(cat "$tmp/day")" --arg s "$space" --arg r "$reason" \
      '{key_id: $k, from: $d, to: $d, space: $s, reason: $r}')
  fi
  code=$(backend "$1" POST /v1/audit/openings "$body")
  echo "the $1's request: $code $(said)"
  [ "$code" = 201 ]
  jq -r .id "$tmp/answer.json" >"$tmp/$1-opening"
  [ "$(jq -r .state "$tmp/answer.json")" = requested ] \
    || { echo "approved as it was made: the install needs platform.audit.openings.approvals: 2"; return 1; }
  [ "$(jq -r .requester_role "$tmp/answer.json")" = "$1" ]
  [ "$(jq -r .key_id "$tmp/answer.json")" = "$(cat "$tmp/key-id")" ]
  [ "$(jq -r .user "$tmp/answer.json")" = "$(cat "$tmp/line-user")" ]
}
# <who>: the approver approves that person's request: 200, approved, open for an hour. An install that opens for
# longer would make step 7 wait hours before it fails, so it fails here. When it expires is kept twice: as the backend
# says it, and by this machine's clock, as the instant the approval was answered plus how long it is open, so the wait
# compares no clock of this machine with the install's.
approve() {
  local code open
  code=$(backend approver POST "/v1/audit/openings/$(cat "$tmp/$1-opening")/approve" '{}')
  echo "the approver approves it: $code $(said)"
  [ "$code" = 200 ]
  [ "$(jq -r .state "$tmp/answer.json")" = approved ]
  open=$(jq -r '[.expires_at, .decided_at] | map(sub("\\.[0-9]+"; "") | fromdateiso8601) | .[0] - .[1]' \
    "$tmp/answer.json")
  [ "$open" = 3600 ] || { echo "open for $open s: the install needs platform.audit.openings.hours: 1"; return 1; }
  jq -r .expires_at "$tmp/answer.json" >"$tmp/$1-expires"
  echo $(($(date +%s) + open)) >"$tmp/$1-expires-here"
}

step_auditor_opening() {
  request auditor
  approve auditor
}

# The record, newest first, is one page: an opening of one read holds a handful of events. The read names the line.
step_auditor_reads() {
  local code opening
  opening=$(cat "$tmp/auditor-opening")
  code=$(read_within auditor "$opening")
  echo "the auditor reads line $(cat "$tmp/line-id") within opening $opening: $code"
  [ "$code" = 200 ]
  expect_opened
  code=$(backend auditor GET "/v1/audit/openings/events?opening=$opening")
  echo "its record: $code $(jq -c '[.events[].event.event]' "$tmp/answer.json" 2>/dev/null || said)"
  [ "$code" = 200 ]
  jq -e '[.events[].event.event] as $e
    | all(("requested", "approved", "key_unwrapped", "read"); . as $k | any($e[]; . == $k))' "$tmp/answer.json" \
    >/dev/null
  echo "its read event: $(jq -c '[.events[].event | select(.event == "read")][0] | {lines, first_id, last_id}' \
    "$tmp/answer.json")"
  jq -e --argjson id "$(cat "$tmp/line-id")" '[.events[].event | select(.event == "read")][0]
    | .lines == 1 and .first_id == $id and .last_id == $id' "$tmp/answer.json" >/dev/null
  code=$(backend auditor GET /v1/audit/openings/verify)
  echo "the record of openings verified: $code $(jq -c '{status, events, broken}' "$tmp/answer.json" 2>/dev/null \
    || said)"
  [ "$code" = 200 ]
  [ "$(jq -r .status "$tmp/answer.json")" = ok ]
}

step_developer() {
  local code opening
  request developer
  approve developer
  opening=$(cat "$tmp/developer-opening")
  code=$(read_within developer "$opening")
  echo "the developer reads line $(cat "$tmp/line-id") within opening $opening: $code"
  [ "$code" = 200 ]
  expect_opened
  code=$(backend developer GET "/v1/audit/openings?view=mine")
  echo "their view=mine: $code, ids $(jq -c '[.openings[] | {id, mine}]' "$tmp/answer.json" 2>/dev/null || said)"
  [ "$code" = 200 ]
  jq -e --argjson id "$opening" 'any(.openings[]; .id == $id and .mine == true)' "$tmp/answer.json" >/dev/null
  code=$(backend developer GET "/v1/audit/openings?view=all")
  echo "their view=all: $code $(said)"
  [ "$code" = 403 ]
  [ "$(jq -r .detail "$tmp/answer.json")" = forbidden ]
}

step_close() {
  local code opening
  opening=$(cat "$tmp/auditor-opening")
  code=$(backend auditor POST "/v1/audit/openings/$opening/close" '{}')
  echo "the auditor closes opening $opening: $code $(said)"
  [ "$code" = 200 ]
  [ "$(jq -r .state "$tmp/answer.json")" = closed ]
  expect_refused "$(read_within auditor "$opening")" "the opening is closed"
}

# Waited for until its expires_at and 90 seconds, the job's minute and some, by this machine's clock as approve() kept
# it. A progress line every five minutes, so the hour is seen going.
step_expire() {
  local code opening deadline now left look
  opening=$(cat "$tmp/developer-opening")
  deadline=$(($(cat "$tmp/developer-expires-here") + 90))
  while now=$(date +%s); [ "$now" -lt "$deadline" ]; do
    left=$((deadline - now))
    echo "  waiting for opening $opening to expire, at $(cat "$tmp/developer-expires"), and 90 s: $((left / 60)) min" \
      "$((left % 60)) s to go" >&3
    sleep $((left < 300 ? left : 300))
  done
  echo "waited until $(date -u +%Y-%m-%dT%H:%M:%SZ) by this machine's clock; the backend says it expires at" \
    "$(cat "$tmp/developer-expires")"
  code=$(backend developer GET "/v1/audit/openings/$opening")
  echo "the developer's opening: $code $(said)"
  [ "$code" = 200 ]
  [ "$(jq -r .state "$tmp/answer.json")" = expired ]
  expect_refused "$(read_within developer "$opening")" "the opening is expired"
  # The job of the minute writes expired, and a read does not: one late or failed once is looked for three more
  # minutes, every 15 s, before the event is missing.
  for look in $(seq 1 13); do
    [ "$look" = 1 ] || sleep 15
    code=$(backend developer GET "/v1/audit/openings/events?opening=$opening")
    echo "its record, look $look: $code $(jq -c '[.events[].event.event]' "$tmp/answer.json" 2>/dev/null || said)"
    [ "$code" = 200 ]
    if jq -e 'any(.events[]; .event.event == "expired")' "$tmp/answer.json" >/dev/null; then return 0; fi
  done
  echo "its record holds no expired 3 minutes on"
  return 1
}

# As step(): in an if or under a ||, the subshell's errexit would be ignored.
set +e
( set -e; prepare ) >"$tmp/step.log" 2>&1
rc=$?
set -e
if [ "$rc" != 0 ]; then
  echo "FAIL preparation: the hosts' identity providers, the four people's tokens, discovery, the developer's space"
  cat "$tmp/step.log"
  diagnose
  exit 1
fi
echo "run $run: $space/$airlock/$version at $(cat "$tmp/endpoint"); step 7 waits about an hour for an opening to expire"
step "1. the install seals its audit text: GET /v1/audit/text is sealed" step_text
title="2. $person asks: their line is sealed, with a key_id and no question;"
if [ "$stdout" = true ]; then
  step "$title the database and the version's pods' stdout hold no marker" step_ask
else
  step "$title the database holds no marker; the pods' stdout not searched (--no-stdout)" step_ask
fi
step "3. $auditor requests an opening of that key for $space/$airlock, today; $approver approves it" \
  step_auditor_opening
title="4. within it the line's opened.question holds the marker;"
step "$title its record holds requested, approved, key_unwrapped and read; the record verifies" step_auditor_reads
title="5. $developer requests one for $space; $approver approves; they read the marker;"
step "$title view=mine holds it, view=all is 403" step_developer
step "6. $auditor closes theirs: a read within it is 409 the opening is closed, without the marker" step_close
title="7. past the developer's expires_at and 90 s: expired; a read is 409 the opening is expired, without the marker;"
step "$title its record holds expired" step_expire
echo "done: 7 steps passed (${SECONDS}s)"
