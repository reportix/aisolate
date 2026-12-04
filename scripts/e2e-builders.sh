#!/usr/bin/env bash
# The builders' path end to end, over the API of a running install (docs/build.md, docs/api.md): the admin creates a
# space, a developer deploys the company-hr template and opens its version v1, a builder builds the draft trial from
# it and asks it as its one tester, a second user the airlock admits is refused, the builder asks for publication and
# the developer approves, the second user asks the published version; then the developer tightens the salary rule
# and deploys v1 again, and trial, which has no code of its own, reads no salary row any more: a rule a developer
# tightens reaches a version a builder made from that developer's version. Last, the record, and the withdrawal.
# One PASS or FAIL line a step; the first FAIL prints the step's output and exits 1.
#
# Step 9 proves the rule by one call seen twice. The audit line seals a tool call's arguments, so the builder asks
# those two exchanges as a stream, whose tool_call frames give the person who asked each call's arguments and whose
# evidence frames give what the tool server answered; each is paired with its audit line call by call (name, rows,
# rule_version, sql_hash, error), the one line of the builder's that trial's audit gained since the ask. At the end of
# step 7, at the published revision, the fetch_salary call that read a row by a statement is kept with its
# arguments; step 9 passes only on that same call, same arguments, at the tightened revision, reading 0 rows without
# a statement, the tool server naming hr.salary as what it read. That name tells a deny of the rules from the tool
# server's own refusal, which names nothing; it does not tell a deny from an hr.salary with no rule set, or from a
# role no rule matches, which give the same zero (step 8 changes the rule file alone). Any row read after step 8's
# deploy, in any audit line of trial, fails the step at once.
#
# The run creates nothing but its own space, and leaves it behind with its airlock, v1 and its pod pair running, and
# the withdrawn trial: nothing in the product deletes one space or one version (DELETE /v1/spaces deletes every
# space, and the audit with them). Its last line says so.
#
#   scripts/e2e-builders.sh --api https://api.aisolate.example.com --airlocks https://aisolate.example.com \
#     --operators-token-url https://id.example.com/realms/aisolate/protocol/openid-connect/token \
#     --users-token-url https://id.example.com/realms/acme/protocol/openid-connect/token \
#     --project ./company-hr [--space <id>] [--namespace <ns>]
#
#   --api <url>                  the backend: the API the AIsolate UI calls, where the CLI deploys
#   --airlocks <url>             the release host: discovery and the versions' endpoints
#   --operators-token-url <url>  the token endpoint of the operators' identity provider
#   --users-token-url <url>      the token endpoint of the users' identity provider, who ask airlocks (the same URL
#                                with one provider)
#   --project <dir>              a company-hr project as `aisolate create -t=company-hr` writes it (run with the
#                                Python one; the Java template's aisolate.yaml and rules read the same). Its
#                                aisolate.yaml must name its AirlockVersion <airlock>-<version>, two-space indented as
#                                written: another file is refused, not misread. Never changed: the run deploys a
#                                copy, under an airlock id of its own, hr-<the run's time>, since an airlock id is
#                                unique across the install and the airlocks of earlier runs stay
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
# The passwords and the tokens reach curl from files in the run's temporary directory, readable by the caller alone,
# never on a command line, where other users of the machine would see them.
#
# Preconditions:
#   - bash, curl and jq; the aisolate CLI on the PATH (with uv for a Python project); kubectl with --namespace.
#   - A CLI session of the developer for --api: `aisolate login` once, as the developer, in a project whose
#     AISOLATE_ENDPOINT is --api (AISOLATE_HOME moves the session). The run gives the CLI no input and signs nobody
#     in: without the session it fails, saying so.
#   - The models gpt and gpt-embedding and the data source hr, which the template names, defined for all of AIsolate.
#   - A model that calls tools: the template's salary question makes the models docs/install.md names call
#     fetch_salary, and step 4 fails, saying so, when it does not. A slow model is waited for: an exchange the model
#     server could not finish (a 503, or an error frame in a stream) is asked again, three times in all.
#   - An install that seals audit lines makes each asker's audit key at their first exchange, so many a minute per
#     airlock: a 503 "audit unavailable" (no key to be had, and no audit line written) is asked again too, within the
#     same three. The script reads no sealed text: what it compares stays readable, or the stream gives it the asker.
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
# The file as the template writes it, or nothing: a file indented otherwise would be misread, not refused.
if [ -z "$project_airlock" ] || [ -z "$version" ] \
  || ! grep -qE "^  name: *$project_airlock-$version([[:space:]]|\$)" "$project/aisolate.yaml"; then
  precondition "$project/aisolate.yaml does not read as the company-hr template writes it: no AirlockVersion" \
    "<airlock>-<version> with its spec.airlock and spec.version at two spaces"
fi
grep -q 'fetch_salary' "$project/aisolate.yaml" || precondition "$project/aisolate.yaml lists no tool fetch_salary"
salary_entity=$(jq -r '.entity // empty' "$project/rules/hr.salary.json")
[ "$salary_entity" = hr.salary ] || precondition "$project/rules/hr.salary.json governs no entity hr.salary"
airlock=hr-$stamp
built=trial
question="What is my gross salary?"

tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
copy=$tmp/project
exec 3>&1   # a step's notes reach the terminal at once; the rest of its output only when it fails

# The passwords, in files only their owner reads (the directory mktemp made is the owner's alone too), and out of
# every later command's environment. printf is the shell's own: no process sees them as arguments.
(
  umask 077
  printf '%s' "$E2E_ADMIN_PASSWORD" >"$tmp/password.admin"
  printf '%s' "$E2E_DEVELOPER_PASSWORD" >"$tmp/password.developer"
  printf '%s' "$E2E_BUILDER_PASSWORD" >"$tmp/password.builder"
  printf '%s' "$E2E_BUILDER_ASKER_PASSWORD" >"$tmp/password.asker"
  printf '%s' "$E2E_SECOND_PASSWORD" >"$tmp/password.second"
)
unset E2E_ADMIN_PASSWORD E2E_DEVELOPER_PASSWORD E2E_BUILDER_PASSWORD E2E_BUILDER_ASKER_PASSWORD E2E_SECOND_PASSWORD

user_of() {
  case $1 in
    admin) echo "$E2E_ADMIN_USER" ;;
    developer) echo "$E2E_DEVELOPER_USER" ;;
    builder) echo "$E2E_BUILDER_USER" ;;
    asker) echo "$E2E_BUILDER_ASKER_USER" ;;
    second) echo "$E2E_SECOND_USER" ;;
  esac
}
# token <admin|developer|builder|asker|second>: a fresh access token on standard output. Tokens live minutes and the
# run lasts longer, so each call takes one right before it; the scopes are those the AIsolate UI and the sample chat
# ask for.
token() {
  local url=$operators_token_url client=$operators_client scope="openid profile email"
  case $1 in asker | second) url=$users_token_url client=$users_client scope="openid profile email aisolate" ;; esac
  curl -fsS --max-time 30 "$url" -d grant_type=password -d "client_id=$client" \
    --data-urlencode "username=$(user_of "$1")" --data-urlencode "password@$tmp/password.$1" \
    --data-urlencode "scope=$scope" | jq -er .access_token
}
# bearer <who>: a fresh token as a header file for curl's -H @<file>; prints the file's path.
bearer() {
  local t
  t=$(token "$1") || return 1
  (umask 077 && printf 'Authorization: Bearer %s\n' "$t" >"$tmp/bearer.$1")
  printf '%s' "$tmp/bearer.$1"
}
# The e-mail a token carries, as the backend and the pods read it.
email_of() { jq -Rr 'split(".")[1] | gsub("-"; "+") | gsub("_"; "/") | @base64d | fromjson | .email // empty'; }
# The letters A to Z alone, as AIsolate compares e-mails: a range or a class would follow the locale.
lower() { printf '%s' "$1" | tr ABCDEFGHIJKLMNOPQRSTUVWXYZ abcdefghijklmnopqrstuvwxyz; }

# Each person signs in once here, so that a wrong password or client stops the run before it creates anything;
# these tokens are not used again.
people() {
  local who t
  for who in admin developer builder asker second; do
    t=$(token "$who") || precondition "the $who could not sign in (see the curl error above)"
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
second_lower=$(lower "$second_email")
[ "$second_lower" != "$builder_email" ] || precondition "the second user is the builder: name another"

log() { echo "$(date -u +%H:%M:%S) $*"; }
note() { echo "  $*" >&3; log "$*"; }
fail() { log "$*"; exit 1; }
detail() { printf '%s' "$*" >"$tmp/detail"; }
put() { printf '%s' "$2" >"$tmp/state.$1"; }
get() { cat "$tmp/state.$1"; }

# call <name> <curl arguments>: prints the status (000 when nothing answered); the body is $tmp/<name>.json, the
# headers $tmp/<name>.headers. A caller that concludes anything from the body checks the status first.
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

# ask <asker|second> <name> <json|stream> [<run before a retry>]: the salary question to trial. As JSON the answer
# names its trace, which finds its audit line; as a stream ($tmp/<name>.stream, its frames as a list in
# $tmp/<name>.json) the person who asked sees every tool call with its arguments and its evidence, which the sealed
# audit line no longer shows, and the state <name>.mark, taken before each attempt, finds its line. Two failures are
# asked again, three times in all, after the function the fourth argument names: the model server's (a 503 in JSON,
# an error frame in the stream), which leaves its audit line, and the pod's 503 "audit unavailable" (the asker's audit
# key could not be had), which leaves none. Sets $asked (the status) and $failed ("" for an answer, model, audit, or
# what else went wrong), and counts in the state asks every exchange that left a line.
ask() {
  local who=$1 name=$2 mode=$3 attempt h start accept=application/json lines
  [ "$mode" = json ] || accept=text/event-stream
  for attempt in 1 2 3; do
    h=$(bearer "$who")
    [ "$mode" = json ] || mark "$name.mark"
    start=$SECONDS
    log "POST $(get endpoint) as the $who, $mode: $question"
    asked=$(curl -sS --max-time 360 -o "$tmp/$name.stream" -D "$tmp/$name.headers" -w '%{http_code}' \
      "$(get endpoint)" -H @"$h" -H 'Content-Type: application/json' -H "Accept: $accept" \
      -d "$(jq -nc --arg m "$question" '{message: $m}')") || true
    if [ "$mode" = stream ] && [ "$asked" = 200 ]; then
      sed -n 's/^data: //p' "$tmp/$name.stream" | jq -s . >"$tmp/$name.json"
    else
      cp "$tmp/$name.stream" "$tmp/$name.json"
    fi
    failed=$(failure "$name" "$mode")
    log "-> $asked in $((SECONDS - start)) s${failed:+ ($failed)}: $(body "$name")"
    # A line is written by an airlock pod (it names its revision) for an exchange or a refusal it ran, never for its
    # "audit unavailable", a 400, a 401 or a 404.
    lines=no
    if [ -n "$(header "$name" x-aisolate-revision)" ] && [ "$failed" != audit ]; then
      case $asked in 200 | 403 | 500 | 503) lines=yes ;; esac
    fi
    [ "$lines" = no ] || put asks $(($(get asks 2>/dev/null || echo 0) + 1))
    if { [ "$failed" != model ] && [ "$failed" != audit ]; } || [ "$attempt" = 3 ]; then return 0; fi
    # The next attempt's mark must lie above this attempt's line, or that line would pass for the next one's.
    if [ "$mode" = stream ] && [ "$lines" = yes ]; then ingested "$name"; fi
    [ -z "${4:-}" ] || "$4"
    if [ "$failed" = model ]; then
      note "attempt $attempt: the model server could not finish ($asked in $((SECONDS - start)) s, $(body "$name")):" \
        "asked again"
    else
      note "attempt $attempt: 503 audit unavailable, the asker's audit key not to be had, no audit line: asked again"
    fi
  done
}
# ingested <name>: until the line of the exchange just asked as a stream is in trial's audit, above its mark.
ingested() {
  local n=0
  for _ in $(seq 1 30); do
    lines_since "$(get "$1.mark")"
    n=$(jq --arg u "$builder_email" '[.[] | select(.event == "exchange" and (.user | ascii_downcase) == $u)] | length' \
      "$tmp/since.json")
    [ "$n" -gt 0 ] && return 0
    sleep 2
  done
  fail "the exchange asked as a stream has no audit line above line $(get "$1.mark") after 60 s"
}
# failure <name> <json|stream>: what went wrong with an ask, by its answer: "" for an answer, model for the model
# server (the airlock's fixed sentence), audit for the pod's "audit unavailable", else what the answer was.
failure() {
  local detail="" said=""
  # A problem document's detail, when the answer is one; anything else has none.
  if [ "$(head -c 1 "$tmp/$1.json")" = "{" ]; then
    detail=$(jq -r '.detail // empty' "$tmp/$1.json" 2>/dev/null || true)
  fi
  case $asked in
    200)
      if [ "$2" = json ]; then return 0; fi
      said=$(jq -r '[.[] | select(.type == "error") | .message] | first // empty' "$tmp/$1.json")
      if [ -z "$said" ]; then
        jq -e 'any(.[]; .type == "done")' "$tmp/$1.json" >/dev/null || echo "a stream that ended without done"
      elif [ "${said#The model is not available right now}" != "$said" ]; then echo model
      else echo "an error frame: $said"; fi
      ;;
    503)
      if [ "$detail" = "audit unavailable" ]; then echo audit
      elif [ -n "$(header "$1" x-aisolate-revision)" ]; then echo model
      else echo "a 503 from no airlock pod"; fi
      ;;
    *) echo "HTTP $asked" ;;
  esac
}

# audit_line <name>: the audit line of the exchange answered in $tmp/<name>.json, as the admin reads it, into
# $tmp/<name>.line.json; the airlock pod hands it over after the answer, so it is waited for.
audit_line() {
  local trace id="" h code
  trace=$(field "$1" '.trace_id // empty')
  [ -n "$trace" ] || fail "the answer carries no trace_id, which finds its audit line"
  for _ in $(seq 1 30); do
    h=$(bearer admin)
    code=$(call events -G "$api/v1/audit/events" --data-urlencode "space=$space" --data-urlencode "trace_id=$trace" \
      -H @"$h")
    if [ "$code" = 200 ]; then id=$(field events '.events[0].id // empty'); fi
    [ -n "$id" ] && break
    sleep 2
  done
  [ -n "$id" ] || fail "no audit line names trace $trace after 60 s: HTTP $code, $(body events)"
  code=$(call "$1.line" "$api/v1/audit/events/$id" -H @"$h")
  log "audit line $id: HTTP $code, $(body "$1.line")"
  [ "$code" = 200 ] || fail "HTTP $code for audit line $id"
  [ "$(field "$1.line" .event.trace_id)" = "$trace" ] || fail "audit line $id names another trace than $trace"
  line_shape "$1.line" "$id"
}
# line_shape <name> <id>: a line read is the line asked for, with its tools as the schema has them (every line has
# the list, every call its rows), so that a body of another shape never reads as "no tool call" or "no row".
line_shape() {
  jq -e --argjson id "$2" '.id == $id and (.event.tools | type == "array")
    and all(.event.tools[]; type == "object" and has("name") and has("rows") and has("rule_version"))' \
    "$tmp/$1.json" >/dev/null || fail "audit line $2 does not have the shape of an audit line: $(body "$1")"
}
# What the audit line records of each call, readable on a sealed line: no arguments.
tool_calls() { jq -c '[.event.tools[] | {name, rows, error, rule_version, sql_hash}]' "$tmp/$1.line.json"; }

# stream_line <name>: the audit line of the exchange asked as a stream: the one exchange line of the builder's that
# trial's audit gained above the mark ask took before it, into $tmp/<name>.line.json, at the revision that answered.
stream_line() {
  local n=0 id h code
  for _ in $(seq 1 30); do
    lines_since "$(get "$1.mark")"
    n=$(jq --arg u "$builder_email" '[.[] | select(.event == "exchange" and (.user | ascii_downcase) == $u)] | length' \
      "$tmp/since.json")
    [ "$n" -gt 0 ] && break
    sleep 2
  done
  [ "$n" = 1 ] || fail "expected one exchange line of the builder above line $(get "$1.mark"), found $n:" \
    "$(jq -c . "$tmp/since.json")"
  id=$(jq -r --arg u "$builder_email" '.[] | select(.event == "exchange" and (.user | ascii_downcase) == $u) | .id' \
    "$tmp/since.json")
  h=$(bearer admin)
  code=$(call "$1.line" "$api/v1/audit/events/$id" -H @"$h")
  log "audit line $id: HTTP $code, $(body "$1.line")"
  [ "$code" = 200 ] || fail "HTTP $code for audit line $id"
  line_shape "$1.line" "$id"
  [ "$(field "$1.line" .event.revision)" = "$(header "$1" x-aisolate-revision)" ] \
    || fail "audit line $id names revision $(field "$1.line" .event.revision), the stream's answer" \
      "$(header "$1" x-aisolate-revision)"
}

# The calls of an exchange asked as a stream, as its asker saw them: each tool_call frame with its arguments (null
# when it has none), and the evidence or tool_error frame of the same call id. agrees: the audit line records the
# same calls in the same order, name, rows, rule_version, sql_hash and error alike, so the two are one exchange.
# (The $ names in these programs are jq's.)
# shellcheck disable=SC2016
calls_jq='def stream_calls($frames):
  [$frames[] | select(.type == "tool_call")] as $called
  | [$called[] | .id as $id
    | ([$frames[] | select(.type == "evidence" and .call_id == $id)] | first) as $e
    | ([$frames[] | select(.type == "tool_error" and .call_id == $id)] | first) as $x
    | {name: .tool, args: .args, rows: $e.row_count, rule_version: $e.rule_version, sql_hash: $e.sql_hash,
       entity: $e.entity, rules: $e.rules, error: $x.error}];
def agrees($frames; $line):
  (stream_calls($frames) | map({name, rows, rule_version, sql_hash, error}))
  == ($line.event.tools | map({name, rows, rule_version, sql_hash, error}));
def show: {name, args, rows, rule_version, sql_hash, entity, rules} | tojson;'

# shellcheck disable=SC2016
agrees_jq="$calls_jq"' agrees($frames[0]; $line[0])'

# The call step 9 compares with: fetch_salary with arguments, reading rows at the published revision by a statement,
# from hr.salary, in an exchange its audit line agrees with.
# shellcheck disable=SC2016
baseline_jq="$calls_jq"'
  if agrees($frames[0]; $line[0]) | not then empty
  else stream_calls($frames[0])
    | [.[] | select(.name == "fetch_salary" and .error == null and (.args | type) == "object" and .rows > 0
        and .rule_version == $published and .sql_hash != "" and .entity == $entity)]
    | first // empty end'

# What one exchange after the tightening says of it: FAIL, a row read (under the tightened revision: the property
# fails; under another: an old pod answered), a stream and a line that are not one exchange, or a zero that is no
# deny of the rules; PROOF, the call of the baseline (same tool, same arguments, both read) at the tightened
# revision reading 0 rows without a statement, the tool server naming the entity; AGAIN, nothing either way: no such
# call (another call, or one without arguments), or one under another revision. The tool servers tell a rule's deny
# from their own refusal by the entity alone: a refusal returns an empty result naming none (governed.py,
# GovernedQueryService.java), and the stream's evidence frame carries it. An hr.salary with no rule set, and a role
# no rule matches, read like a deny.
# shellcheck disable=SC2016
verdict_jq="$calls_jq"'
  stream_calls($frames[0]) as $calls
  | ($line[0].event.tools) as $tools
  | ([$calls[] | select((.rows // 0) > 0)] + [$tools[] | select((.rows // 0) > 0)]) as $read
  | if ($baseline | type) != "object" then "FAIL the baseline holds no arguments to compare with: \($baseline | tojson)"
    elif ($read | length) > 0 then
      $read[0] as $r
      | if $r.rule_version == $tightened
        then "FAIL trial read \($r.rows) row(s) under the tightened rule, revision \($tightened): \($r | show)"
        else "FAIL trial read \($r.rows) row(s) under revision \($r.rule_version), not the tightened \($tightened):"
          + " an old pod answered after step 8 waited for the new one: \($r | show)" end
    elif agrees($frames[0]; $line[0]) | not then
      ($calls | map({name, rows, rule_version, sql_hash, error}) | tojson) as $seen
      | ($tools | map({name, rows, rule_version, sql_hash, error}) | tojson) as $kept
      | "FAIL the stream and the audit line do not record the same calls: \($seen) and \($kept)"
    else
      [$calls[] | select(.name == "fetch_salary" and .error == null and (.args | type) == "object"
        and .args == $baseline)] as $same
      | if ($same | length) == 0 then "AGAIN no call with the arguments of the baseline, \($baseline | tojson):"
          + " \($calls | map({name, args, rows, error}) | tojson)"
        else $same[0] as $c
        | if $c.rule_version != $tightened
          then "AGAIN the call of the baseline ran under revision \($c.rule_version | tojson), not \($tightened)"
          elif $c.entity != $entity then "FAIL the call of the baseline read 0 rows, but the tool server names"
            + " \($c.entity | tojson) as read, not \($entity): it refused the call itself, which is no deny of the"
            + " rules: \($c | show)"
          elif $c.sql_hash != "" then "FAIL the call of the baseline ran a statement and found nothing, which is"
            + " not the deny step 8 deployed: \($c | show)"
          else "PROOF \($c | show)" end
        end
    end'
judge() { # <name> <program> [<jq arguments>]: the program on the stream's frames in $tmp/<name>.json and its line
  local name=$1 program=$2
  shift 2
  jq -ncr --slurpfile line "$tmp/$name.line.json" --slurpfile frames "$tmp/$name.json" --arg entity "$salary_entity" \
    "$@" "$program"
}

# lines_since <marker id>: trial's audit lines above that id, as the list gives them, into $tmp/since.json. The ids
# grow in the order the backend received the lines, so no clock decides what is new.
lines_since() {
  local h code cursor=() next
  : >"$tmp/since.jsonl"
  while :; do
    h=$(bearer admin)
    code=$(call page -G "$api/v1/audit/events" --data-urlencode "space=$space" --data-urlencode "airlock=$airlock" \
      --data-urlencode "version=$built" --data-urlencode "limit=200" ${cursor[@]+"${cursor[@]}"} -H @"$h")
    if [ "$code" != 200 ] || ! jq -e '.events | type == "array"' "$tmp/page.json" >/dev/null; then
      fail "the audit list answered HTTP $code: $(body page)"
    fi
    jq -c --argjson m "$1" '.events[] | select(.id > $m)' "$tmp/page.json" >>"$tmp/since.jsonl"
    next=$(jq -r --argjson m "$1" 'if .next_cursor != null and all(.events[]; .id > $m) then .next_cursor
      else empty end' "$tmp/page.json")
    [ -n "$next" ] || break
    cursor=(--data-urlencode "cursor=$next")
  done
  jq -s . "$tmp/since.jsonl" >"$tmp/since.json"
}
# mark <name>: the id of trial's newest audit line now (0 without one), kept as the state <name>.
mark() {
  local h code
  h=$(bearer admin)
  code=$(call newest -G "$api/v1/audit/events" --data-urlencode "space=$space" --data-urlencode "airlock=$airlock" \
    --data-urlencode "version=$built" --data-urlencode "limit=1" -H @"$h")
  if [ "$code" != 200 ] || ! jq -e '.events | type == "array"' "$tmp/newest.json" >/dev/null; then
    fail "the audit list answered HTTP $code: $(body newest)"
  fi
  put "$1" "$(field newest '.events[0].id // 0')"
}
# sweep: every audit line of trial since step 8's deploy, once each exchange asked since has its line (a 503 too);
# fails on any tool call that read a row.
sweep() {
  local n=0 want id h code found
  want=$(get asks)
  for _ in $(seq 1 30); do
    lines_since "$(get marker)"
    n=$(jq length "$tmp/since.json")
    [ "$n" -ge "$want" ] && break
    sleep 2
  done
  [ "$n" -ge "$want" ] || fail "$want exchanges asked trial since step 8's deploy, $n audit lines after 60 s"
  for id in $(jq -r '.[].id' "$tmp/since.json"); do
    h=$(bearer admin)
    code=$(call swept "$api/v1/audit/events/$id" -H @"$h")
    [ "$code" = 200 ] || fail "HTTP $code for audit line $id: $(body swept)"
    line_shape swept "$id"
    found=$(jq -r --arg t "$(get tightened)" --arg id "$id" '[.event.tools[] | select((.rows // 0) > 0)] | first
      // empty | {name, rows, rule_version, sql_hash} as $c
      | if .rule_version == $t then "audit line \($id) read \(.rows) row(s) under the tightened rule,"
        + " revision \($t): \($c | tojson)" else "audit line \($id) read \(.rows) row(s) under revision"
        + " \(.rule_version), not the tightened \($t): an old pod answered after step 8 waited: \($c | tojson)" end' \
      "$tmp/swept.json")
    [ -z "$found" ] || fail "$found"
  done
  log "swept the $n audit lines of trial since step 8's deploy: no tool call read a row"
  put swept "$n"
}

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
# wait_unserved: until trial's endpoint is answered, three times in a row, and never by an airlock pod (each of which
# names its revision): its pods left. An answer it is: a request nothing answered proves nothing.
wait_unserved() {
  local streak=0 code rev last=""
  for _ in $(seq 1 60); do
    code=$(call probe -X POST "$(get endpoint)" -H 'Content-Type: application/json' -d '{}')
    rev=$(header probe x-aisolate-revision)
    last="$code, revision ${rev:-(none)}"
    if [ "$code" != 000 ] && [ -z "$rev" ]; then streak=$((streak + 1)); else streak=0; fi
    if [ "$streak" -ge 3 ]; then
      log "trial's endpoint answers $code, from no airlock pod"
      return 0
    fi
    sleep 3
  done
  fail "after 180 s trial's endpoint answers $last"
}

k() { kubectl -n "$ns" "$@"; }
# The AirlockVersion of one of the run's versions, as the cluster holds it; empty when there is none. A kubectl that
# fails fails the assignment that calls it, never reads as "none".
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
# wait_removed: until the cluster holds no AirlockVersion of trial, in a read that does hold v1's, so that a wrong
# namespace or an empty answer is never taken for "gone".
wait_removed() {
  local listed v1="" left=""
  for _ in $(seq 1 60); do
    listed=$(k get airlockversions -o json)
    v1=$(jq -r --arg a "$airlock" --arg v "$version" '.items[] | select(.spec.airlock == $a and .spec.version == $v)
      | .metadata.name' <<<"$listed")
    [ -n "$v1" ] || fail "kubectl lists no AirlockVersion of $airlock/$version in namespace $ns: not the install's"
    left=$(jq -r --arg a "$airlock" --arg v "$built" '.items[] | select(.spec.airlock == $a and .spec.version == $v)
      | "\(.metadata.name) \(.status.phase // "")"' <<<"$listed")
    [ -z "$left" ] && break
    sleep 3
  done
  [ -z "$left" ] || fail "after 180 s the cluster still holds trial's AirlockVersion: $left"
  log "the cluster holds $v1 and no AirlockVersion of trial"
}

# listed <asker|second>: discovery as that user. Fails (status 1) when the read itself failed, which is never an
# answer; otherwise $tmp/listed holds the airlock's versions as listed to them ([] when it lists no such airlock).
listed() {
  local h code
  h=$(bearer "$1") || return 1
  code=$(call discovery "$airlocks/v1/airlocks" -H @"$h")
  if [ "$code" != 200 ] || ! jq -e 'type == "array"' "$tmp/discovery.json" >/dev/null 2>&1; then
    echo "HTTP $code, $(head -c 200 "$tmp/discovery.json" 2>/dev/null)" >"$tmp/listed"
    return 1
  fi
  jq -c --arg s "$space" --arg a "$airlock" '[.[] | select(.space == $s and .id == $a) | .versions[]?.version]' \
    "$tmp/discovery.json" >"$tmp/listed"
}
listed_endpoint() {
  jq -r --arg s "$space" --arg a "$airlock" --arg v "$built" \
    '.[] | select(.space == $s and .id == $a) | .versions[]? | select(.version == $v) | .endpoint' "$tmp/discovery.json"
}
# The discovery pods read the airlocks from a mounted ConfigMap, which the kubelet refreshes within about a minute.
# yes: trial listed, at the backend's endpoint; no: the airlock listed with v1 alone, in an answer that worked.
wait_listed() { # <asker|second> <yes|no>
  local worked=no endpoint=""
  for _ in $(seq 1 60); do
    worked=no
    if listed "$1"; then
      worked=yes
      endpoint=$(listed_endpoint)
      if [ "$2" = yes ] && [ -n "$endpoint" ]; then break; fi
      if [ "$2" = no ] && [ "$(cat "$tmp/listed")" = "[\"$version\"]" ]; then break; fi
    fi
    sleep 3
  done
  log "GET $airlocks/v1/airlocks as the $1: $airlock lists $(cat "$tmp/listed")"
  [ "$worked" = yes ] || fail "after 180 s discovery still fails to answer the $1: $(cat "$tmp/listed")"
  if [ "$2" = yes ]; then
    [ -n "$endpoint" ] || fail "after 180 s discovery lists no $built to the $1"
    [ "$endpoint" = "$(get endpoint)" ] || fail "discovery lists $built at $endpoint, the backend at $(get endpoint)"
  else
    [ "$(cat "$tmp/listed")" = "[\"$version\"]" ] \
      || fail "after 180 s discovery lists $airlock to the $1 with $(cat "$tmp/listed"), not $version alone"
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
  local form h code from
  form=$(jq -nc --arg id "$space" --arg developer "$developer_email" --arg builder "$builder_email" \
    '{id: $id, name: $id, developers: [$developer], builders: [$builder], roles: [],
      description: "The builders path end to end (scripts/e2e-builders.sh); left behind: no route deletes one space"}')
  h=$(bearer admin)
  log "POST $api/v1/spaces as the admin: $form"
  code=$(call space -X POST "$api/v1/spaces" -H @"$h" -H 'Content-Type: application/json' -d "$form")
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
  local h code
  h=$(bearer developer)
  log "PUT $api/v1/spaces/$space/airlocks/$airlock/versions/$version/opened as the developer: {\"opened\": true}"
  code=$(call opened -X PUT "$api/v1/spaces/$space/airlocks/$airlock/versions/$version/opened" \
    -H @"$h" -H 'Content-Type: application/json' -d '{"opened": true}')
  expect opened 200 "$code"
  [ "$(field opened .opened)" = true ] || fail "the version answers opened $(field opened .opened)"
  h=$(bearer builder)
  log "GET $api/v1/spaces/$space/build/opened as the builder"
  code=$(call build-opened "$api/v1/spaces/$space/build/opened" -H @"$h")
  expect build-opened 200 "$code"
  jq -e --arg a "$airlock" --arg v "$version" 'any(.[]; .airlock_id == $a and .version == $v)' \
    "$tmp/build-opened.json" >/dev/null || fail "the builder does not see $airlock/$version among the opened versions"
  log "GET $api/v1/spaces as the builder"
  code=$(call spaces "$api/v1/spaces" -H @"$h")
  expect spaces 200 "$code"
  jq -e '. == []' "$tmp/spaces.json" >/dev/null || fail "GET /v1/spaces answers the builder $(body spaces), not []"
  detail "$version opened; the builder sees it, tools $(jq -c --arg a "$airlock" --arg v "$version" \
    'map(select(.airlock_id == $a and .version == $v))[0].tools | map(.name)' "$tmp/build-opened.json")," \
    "and GET /v1/spaces answers []"
}

step3() {
  local h code opened llm form found
  h=$(bearer builder)
  log "GET $api/v1/spaces/$space/build/opened as the builder"
  code=$(call build-opened "$api/v1/spaces/$space/build/opened" -H @"$h")
  expect build-opened 200 "$code"
  opened=$(jq -c --arg a "$airlock" --arg v "$version" 'map(select(.airlock_id == $a and .version == $v))[0]' \
    "$tmp/build-opened.json")
  # The opened version's model when a built version may choose it, as the editor starts; else the first offered.
  llm=$(jq -r '.llm as $l | if any(.models[]; .id == $l) then $l else .models[0].id // empty end' <<<"$opened")
  [ -n "$llm" ] || fail "the opened version offers no model: $opened"
  jq -e 'any(.tools[]; .name == "fetch_salary")' <<<"$opened" >/dev/null \
    || fail "the opened version lists no fetch_salary"
  # fetch_salary alone: the salary question then reads hr.salary, the entity whose rules step 8 tightens, and no
  # other tool can read the salary under rules step 8 leaves as they are.
  form=$(jq -c --arg v "$built" --arg from "$version" --arg llm "$llm" --arg tester "$builder_email" \
    '{airlock_id, from: $from, version: $v, description: "Built by the end-to-end path", llm: $llm, prompt,
      tools: ["fetch_salary"], testers: [$tester]}' <<<"$opened")
  log "POST $api/v1/spaces/$space/build/versions as the builder: $(jq -c '.prompt |= .[:80] + "…"' <<<"$form")"
  code=$(call build -X POST "$api/v1/spaces/$space/build/versions" -H @"$h" -H 'Content-Type: application/json' \
    -d "$form")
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
    found=$(airlock_version "$built")
    detail "a draft, applied; its AirlockVersion $(jq -r .metadata.name <<<"$found") is Ready at revision" \
      "$(get revision), testers $(jq -c .spec.draft.testers <<<"$found"); discovery lists it to its tester"
  else
    detail "a draft, applied; its pod answers at revision $(get revision) and discovery lists it to its tester (the" \
      "API alone: the cluster itself was not looked at)"
  fi
}

step4() {
  local try rows
  for try in 1 2 3; do
    ask asker answer json
    [ "$asked" = 200 ] || fail "HTTP $asked${failed:+ ($failed)}, expected 200"
    audit_line answer
    rows=$(jq '[.event.tools[].rows // 0] | max // 0' "$tmp/answer.line.json")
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
  local n=0 text
  # The 403 carries no trace id (its body is a problem document), and a sealed line no question, so its line is the
  # one trial's audit list gains after it, found by the event, the outcome, the reason and the user it keeps readable,
  # and counted once the list has stopped growing, not at first sight.
  mark refusal
  ask second refused json
  [ "$asked" = 403 ] || fail "HTTP $asked${failed:+ ($failed)}, expected 403"
  log "trial's audit lines above $(get refusal), as the admin"
  for _ in $(seq 1 30); do
    lines_since "$(get refusal)"
    n=$(jq length "$tmp/since.json")
    [ "$n" -gt 0 ] && break
    sleep 2
  done
  sleep 5
  lines_since "$(get refusal)"
  log "-> $(jq -c . "$tmp/since.json")"
  [ "$(jq length "$tmp/since.json")" = 1 ] || fail "expected one audit line for the one 403"
  jq -e --arg u "$(lower "$second_email")" '.[0] | .event == "refusal" and .outcome == "refused"
    and .reason == "tester" and (.user | ascii_downcase) == $u' "$tmp/since.json" >/dev/null \
    || fail "expected a refusal line of the second user, reason tester"
  text=$(jq -r '.[0] | if .text == "sealed" then "its text sealed with key \(.key_id)" else "its text \(.text)" end' \
    "$tmp/since.json")
  listed second || fail "discovery's answer to the second user failed: $(cat "$tmp/listed")"
  log "GET $airlocks/v1/airlocks as the second user: $airlock lists $(cat "$tmp/listed")"
  [ "$(cat "$tmp/listed")" = "[\"$version\"]" ] || fail "expected discovery to list $version alone to the second user"
  detail "403; one refusal line, reason tester, $text; discovery lists them $airlock with $(cat "$tmp/listed") alone"
}

step6() {
  local h code at
  h=$(bearer builder)
  log "POST $api/v1/spaces/$space/build/versions/$airlock/$built/ask as the builder"
  code=$(call ask -X POST "$api/v1/spaces/$space/build/versions/$airlock/$built/ask" -H @"$h" \
    -H 'Content-Type: application/json' -d '{"note": "Asked by the end-to-end path"}')
  expect ask 200 "$code"
  require_applied ask
  [ "$(field ask .state)" = awaiting_approval ] || fail "expected the state awaiting_approval"
  # Each approval names the save it approves: If-Match is the updated_at its reader read.
  at=$(field ask .updated_at)
  log "POST …/$built/approve as the builder, If-Match: \"$at\""
  code=$(call self-approve -X POST "$api/v1/spaces/$space/build/versions/$airlock/$built/approve" \
    -H @"$h" -H "If-Match: \"$at\"")
  expect self-approve 403 "$code"
  h=$(bearer developer)
  log "GET …/build/versions/$airlock/$built as the developer"
  code=$(call request "$api/v1/spaces/$space/build/versions/$airlock/$built" -H @"$h")
  expect request 200 "$code"
  at=$(field request .updated_at)
  log "POST …/$built/approve as the developer, If-Match: \"$at\""
  code=$(call approve -X POST "$api/v1/spaces/$space/build/versions/$airlock/$built/approve" \
    -H @"$h" -H "If-Match: \"$at\"")
  expect approve 200 "$code"
  require_applied approve
  [ "$(field approve '"\(.state) \(.testers)"')" = "published null" ] || fail "expected published, its testers gone"
  detail "awaiting_approval, applied; the builder's approve 403; the developer's 200: published, applied"
}

step7() {
  local try kept
  wait_revision "$(get draft)"
  put published "$(get revision)"
  [ -z "$ns" ] || wait_ready "$(get revision)"
  wait_listed second yes
  ask second published json
  [ "$asked" = 200 ] || fail "HTTP $asked${failed:+ ($failed)}, expected 200"
  [ "$(field published .revision)" = "$(get published)" ] || fail "the answer names revision" \
    "$(field published .revision), not the published $(get published)"
  # Its line read now, so that the marks taken after it (the baseline's, step 8's) hold every line of step 7 below.
  audit_line published
  # The baseline of step 9: the builder's own question at the published revision, before the rule tightens, asked as
  # a stream for the arguments, and the fetch_salary call that read a row by a statement, kept with them.
  for try in 1 2 3; do
    ask asker baseline stream
    if [ "$asked" != 200 ] || [ -n "$failed" ]; then
      fail "HTTP $asked${failed:+ ($failed)}, expected the stream of an answer"
    fi
    [ "$(header baseline x-aisolate-revision)" = "$(get published)" ] || fail "the builder's answer comes from" \
      "revision $(header baseline x-aisolate-revision), not the published $(get published)"
    stream_line baseline
    agree baseline
    kept=$(judge baseline "$baseline_jq" --arg published "$(get published)")
    if [ -n "$kept" ]; then
      put baseline "$(jq -c .args <<<"$kept")"
      put baseline_call "$(jq -c '{name, args, rows, rule_version, sql_hash, entity, rules}' <<<"$kept")"
      put baseline_line "$(sealed_as baseline)"
      detail "discovery lists trial to them, and their answer is 200 at revision $(get published); the builder's" \
        "baseline for step 9, from the stream (exchange $try of 3 at most): $(get baseline_call), $(get baseline_line)"
      return 0
    fi
    [ "$try" = 3 ] || note "baseline exchange $try: no fetch_salary call with arguments read a row at revision" \
      "$(get published): $(stream_summary baseline): asked again"
  done
  fail "three exchanges of the builder at revision $(get published), and no fetch_salary call with arguments read a" \
    "row by a statement: no baseline for step 9: $(stream_summary baseline)"
}
# agree <name>: the stream and its audit line record the same calls, or the step fails: they are one exchange.
agree() {
  [ "$(judge "$1" "$agrees_jq")" = true ] || fail "the stream and audit line" \
    "$(field "$1.line" .id) do not record the same calls: $(stream_summary "$1") and $(tool_calls "$1")"
}
# What the stream showed its asker of each call.
stream_summary() {
  jq -c "$calls_jq"' stream_calls(.) | map({name, args, rows, rule_version, sql_hash, entity, error})' "$tmp/$1.json"
}
# How the line is kept: "audit line <id>, its text sealed with key <key_id>", or its text clear.
sealed_as() {
  jq -r '"audit line \(.id), " + (if .event.text == "sealed" then "its text sealed with key \(.event.sealed.key_id)"
    else "its text \(.event.text)" end)' "$tmp/$1.line.json"
}

step8() {
  local h code
  # A deny for every role of the salary rules: whichever role of the airlock the builder asks with, it reads no
  # salary row, and the tool server runs no statement for it. The project file is unchanged: only the copy is.
  log "rules/hr.salary.json before: $(jq -c . "$copy/rules/hr.salary.json")"
  jq '.rules |= map({name, principals, actions, effect: "deny"})' "$copy/rules/hr.salary.json" >"$tmp/hr.salary.json"
  mv "$tmp/hr.salary.json" "$copy/rules/hr.salary.json"
  log "rules/hr.salary.json after: $(jq -c . "$copy/rules/hr.salary.json")"
  # What step 9 sweeps: every audit line of trial above this one, and how many exchanges asked it since.
  mark marker
  put asks 0
  log "trial's newest audit line before the deploy: $(get marker)"
  deploy updated
  wait_revision "$(get published)"
  put tightened "$(get revision)"
  [ -z "$ns" ] || wait_ready "$(get revision)"
  # Still published, and fitting: the deploy changed a rule, no tool and no model.
  h=$(bearer builder)
  code=$(call after "$api/v1/spaces/$space/build/versions/$airlock/$built" -H @"$h")
  expect after 200 "$code"
  [ "$(field after '"\(.state) \(.invalid_reason)"')" = "published null" ] || fail "expected published and not Invalid"
  if [ -n "$ns" ]; then
    detail "every salary rule a deny; the CLI deployed $(cat "$tmp/deployed"), the cluster applied; trial, still" \
      "published, Ready at revision $(get tightened), both pods (before: $(get published))"
  else
    detail "every salary rule a deny; the CLI deployed $(cat "$tmp/deployed"), the cluster applied; trial, still" \
      "published, its airlock pod at revision $(get tightened) (before: $(get published); the API alone: the" \
      "tool server's rollout was not observed)"
  fi
}

# Step 9 rests on the call of the baseline seen again: same tool, same arguments (both from the stream its asker
# read, both present), at the revision step 8 waited for, 0 rows, no statement run, the tool server naming hr.salary
# (a refusal of its own names nothing); the stream and its audit line agreeing call by call; and every audit line of
# trial since the deploy swept for a row. A row read anywhere fails at once and is never asked again.
step9() {
  local try verdict
  for try in 1 2 3; do
    ask asker tightened stream sweep
    if [ "$asked" != 200 ] || [ -n "$failed" ]; then
      sweep
      fail "HTTP $asked${failed:+ ($failed)}, expected the stream of an answer"
    fi
    stream_line tightened
    verdict=$(judge tightened "$verdict_jq" --argjson baseline "$(get baseline)" --arg tightened "$(get tightened)")
    log "verdict: $verdict"
    case $verdict in
      PROOF*)
        sweep
        detail "\"$(jq -r '[.[] | select(.type == "done") | .answer] | first // "" | gsub("\\s+"; " ")' \
          "$tmp/tightened.json")\"; the call of the baseline, which read $(jq -r .rows <<<"$(get baseline_call)")" \
          "row(s) at revision $(get published), now reads ${verdict#PROOF }: the same arguments, 0 rows, no" \
          "statement run, the tool server naming $salary_entity as for a deny of the rules; the stream and" \
          "$(sealed_as tightened) agree call by call; $(get swept) audit line(s) of trial since the deploy, none" \
          "read a row (exchange $try of 3 at most)"
        return 0
        ;;
      FAIL*) fail "${verdict#FAIL }" ;;
    esac
    if [ "$try" != 3 ]; then
      sweep
      note "exchange $try: ${verdict#AGAIN }: asked again"
    fi
  done
  sweep
  fail "three exchanges, and none made the call of the baseline under the tightened revision: ${verdict#AGAIN }"
}

step10() {
  local h code order
  h=$(bearer developer)
  log "GET $api/v1/spaces/$space/build/events?airlock=$airlock as the developer"
  code=$(call record -G "$api/v1/spaces/$space/build/events" --data-urlencode "airlock=$airlock" -H @"$h")
  expect record 200 "$code"
  # Oldest first; the four in this order, other rows between them allowed.
  order=$(jq -c 'reverse | map("\(.version):\(.action)")' "$tmp/record.json")
  log "the record, oldest first: $order"
  jq -e --arg o "$version:opened" --arg b "$built" '
    [$o, "\($b):built", "\($b):publication_asked", "\($b):approved"] as $want
    | reduce (reverse[] | "\(.version):\(.action)") as $row (0; if . < 4 and $row == $want[.] then . + 1 else . end)
    | . == 4' "$tmp/record.json" >/dev/null \
    || fail "expected $version:opened, $built:built, $built:publication_asked, $built:approved in this order"
  h=$(bearer builder)
  log "POST $api/v1/spaces/$space/build/versions/$airlock/$built/withdraw as the builder"
  code=$(call withdraw -X POST "$api/v1/spaces/$space/build/versions/$airlock/$built/withdraw" -H @"$h")
  expect withdraw 200 "$code"
  require_applied withdraw
  [ "$(field withdraw .state)" = withdrawn ] || fail "expected the state withdrawn"
  removed
  if [ -n "$ns" ]; then
    detail "$order; withdrawn, applied: its AirlockVersion is gone beside v1's, discovery lists $version alone, and" \
      "no airlock pod answers its endpoint"
  else
    detail "$order; withdrawn, applied: discovery lists $version alone, and no airlock pod answers its endpoint" \
      "(the API alone: the cluster itself was not looked at)"
  fi
}
# What "gone" rests on, each from a read that worked: discovery, trial's endpoint and, with --namespace, the cluster.
removed() {
  wait_listed second no
  wait_unserved
  [ -z "$ns" ] || wait_removed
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
  echo "the space $space stays: no route deletes one space or one version"
  exit 1
}

echo "builders end to end on $api: space $space, airlock $airlock (from $project); the space stays when the run ends"
step "1. the admin creates $space with the developer and the builder; the developer deploys $airlock/$version" step1
step "2. the developer opens $version; the builder sees it under build/opened and no space under /v1/spaces" step2
step "3. the builder builds $built from $version with one tester, themselves" step3
step "4. the builder asks $built a salary question: 200, a tool call reads a row" step4
step "5. the second user asks $built: 403, refused as no tester" step5
step "6. the builder asks for publication; their own approve is 403; the developer approves" step6
step "7. the second user asks the published $built: 200; the builder asks it too, the baseline of step 9" step7
step "8. the developer tightens the salary rule and deploys $version again: $built follows" step8
step "9. the builder asks $built again: the baseline's call reads 0 rows, the tightened rule holds" step9
step "10. the record holds opened, built, publication_asked, approved in order; the builder withdraws $built" step10
echo "PASS builders end to end (${SECONDS}s); the space $space stays, with $airlock and $version's pods running:" \
  "no route deletes one space or one version"
