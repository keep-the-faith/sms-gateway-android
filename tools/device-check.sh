#!/usr/bin/env bash
# Automated API checks against the gateway phone. Needs curl and python3.
#
#   export GW=https://192.168.1.42:8443 KEY=gw_... PIN='sha256//...'
#   tools/device-check.sh                 # HTTPS, pinning, auth, docs, health, validation (no SMS sent)
#   TO=+336XXXXXXXX tools/device-check.sh # + one SMS with delivery report, followed to its final status
#   TO=+336XXXXXXXX N=50 tools/device-check.sh   # + N SMS in a row with delivery reports
set -u
: "${GW:?set GW to the API URL}" "${KEY:?set KEY to the API key}" "${PIN:?set PIN to the SPKI pin}"
TO=${TO:-} N=${N:-0} WAIT=${WAIT:-180}
pass=0 fail=0

ok()   { pass=$((pass + 1)); printf '  \033[32m✓\033[0m %s\n' "$1"; }
ko()   { fail=$((fail + 1)); printf '  \033[31m✗\033[0m %s\n' "$1"; }
api()  { curl -sk --pinnedpubkey "$PIN" -H "Authorization: Bearer $KEY" -H 'Content-Type: application/json' "$@"; }
code() { curl -sk --pinnedpubkey "$PIN" -o /dev/null -w '%{http_code}' "$@"; }
json() { python3 -c "import json,sys; d=json.load(sys.stdin); print(eval(sys.argv[1], {}, {'d': d}))" "$1" 2>/dev/null; }
expect() { # name expected actual
  if [ "$2" = "$3" ]; then ok "$1"; else ko "$1 (expected $2, got $3)"; fi
}

echo "TLS and authentication"
curl -sk --pinnedpubkey "$PIN" -o /dev/null "$GW/v1/healthz"; expect "pinned connection" 0 $?
curl -sk --pinnedpubkey 'sha256//AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=' -o /dev/null "$GW/v1/healthz"; expect "wrong pin refused (curl exit 90)" 90 $?
curl -sk --tlsv1.0 --tls-max 1.1 -o /dev/null "$GW/v1/healthz" 2>/dev/null; rc=$?
if [ $rc -ne 0 ]; then ok "TLS 1.0/1.1 refused (curl exit $rc)"; else ko "TLS 1.0/1.1 accepted"; fi
tls=$(curl -skv --pinnedpubkey "$PIN" -o /dev/null "$GW/v1/healthz" 2>&1 | grep -o 'TLSv1\.[23]' | head -1)
if [ -n "$tls" ]; then ok "negotiated $tls"; else ko "TLS version not found"; fi
expect "no key: 401" 401 "$(code "$GW/v1/optout")"
expect "wrong key: 401" 401 "$(code -H 'Authorization: Bearer gw_wrong' "$GW/v1/optout")"

echo "Health and docs"
health=$(curl -sk --pinnedpubkey "$PIN" "$GW/v1/healthz")
if [ "$health" = "OK" ]; then ok "healthz (public): OK"; else ko "healthz: $health"; fi
docs=$(code "$GW/")
if [ "$docs" = 200 ]; then
  ok "Swagger UI at /"
  server=$(curl -sk --pinnedpubkey "$PIN" "$GW/openapi.json" | json 'd["servers"][0]["url"]')
  expect "openapi.json servers = the address used" "$GW" "$server"
elif [ "$docs" = 404 ]; then ok "docs turned off (\"Expose API docs\" off)"
else ko "docs: HTTP $docs"; fi

echo "API"
expect "GET /v1/optout: 200" 200 "$(code -H "Authorization: Bearer $KEY" "$GW/v1/optout")"
echo "    opted-out numbers: $(api "$GW/v1/optout?limit=5000" | json 'len(d["items"])')"
expect "POST /v1/sms without 'to': 400" 400 "$(code -H "Authorization: Bearer $KEY" -H 'Content-Type: application/json' -d '{"text":"x"}' "$GW/v1/sms")"
expect "reserved 'system:' reference: 400" 400 "$(code -H "Authorization: Bearer $KEY" -H 'Content-Type: application/json' -d '{"to":"0600000000","text":"x","reference":"system:x"}' "$GW/v1/sms")"
expect "unknown message: 404" 404 "$(code -H "Authorization: Bearer $KEY" "$GW/v1/messages/nope")"

# Waits until every id has a final status, prints a summary line per id. Args: ids…
follow() {
  local start=$(date +%s) pending=("$@") left status
  declare -A final
  while [ ${#pending[@]} -gt 0 ] && [ $(( $(date +%s) - start )) -lt "$WAIT" ]; do
    left=()
    for id in "${pending[@]}"; do
      status=$(api "$GW/v1/messages/$id" | json 'd["status"] + ((" " + d["error"]["code"]) if d["error"] else "")')
      case "$status" in
        delivered*|failed*) final[$id]="$status" ;;
        sent*) if [ "${DR:-1}" = 1 ]; then left+=("$id"); else final[$id]="$status"; fi ;;
        *) left+=("$id") ;;
      esac
    done
    pending=("${left[@]+"${left[@]}"}")
    [ ${#pending[@]} -gt 0 ] && sleep 3
  done
  for id in "$@"; do echo "${final[$id]:-timeout ($(api "$GW/v1/messages/$id" | json 'd["status"]'))}"; done
}

if [ -n "$TO" ]; then
  echo "One SMS with delivery report to $TO (up to ${WAIT}s)"
  id=$(api -X POST "$GW/v1/sms" -d "{\"to\":\"$TO\",\"text\":\"Gateway check $(date +%T)\",\"reference\":\"device-check\",\"deliveryReport\":true}" | json 'd["id"]')
  if [ -z "$id" ]; then ko "SMS not queued"; else
    result=$(follow "$id")
    case "$result" in delivered*) ok "SMS $id: $result" ;; sent*) ko "SMS $id: $result (no delivery report from the carrier?)" ;; *) ko "SMS $id: $result" ;; esac
  fi
fi

if [ -n "$TO" ] && [ "$N" -gt 0 ]; then
  echo "$N SMS in a row with delivery reports (delay between sends set in the app)"
  ids=() t0=$(date +%s)
  for i in $(seq "$N"); do
    ids+=("$(api -X POST "$GW/v1/sms" -d "{\"to\":\"$TO\",\"text\":\"Burst $i/$N\",\"reference\":\"burst-$i\",\"deliveryReport\":true}" | json 'd["id"]')")
  done
  results=$(WAIT=$(( WAIT + N * 10 )) follow "${ids[@]}")
  echo "$results" | sort | uniq -c | sed 's/^/    /'
  echo "    total time: $(( $(date +%s) - t0 )) s"
  delivered=$(echo "$results" | grep -c '^delivered')
  expect "burst: every SMS delivered" "$N" "$delivered"
fi

echo
echo "$pass passed, $fail failed"
[ "$fail" -eq 0 ]
