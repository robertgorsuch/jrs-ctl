#!/usr/bin/env bash
# Runs a command; when it fails because Maven Central refused a download (HTTP 429, "Could not
# transfer", "No plugin found for prefix" and "Could not find artifact" (what Central's 429s leave behind), or the wrapper's own wget or curl download failing, which is the first call of a job with a cold
# wrapper cache), waits and runs it again, up to three attempts in
# all (45 s, then 120 s). Any other failure is not retried: a real test failure must not cost a
# second run. Usage: scripts/ci-retry.sh ./mvnw -B verify
set -o pipefail
log="$(mktemp)"
trap 'rm -f "$log"' EXIT
delays=(45 120)
attempt=1
while true; do
  "$@" 2>&1 | tee "$log"
  status=${PIPESTATUS[0]}
  if [ "$status" -eq 0 ]; then
    exit 0
  fi
  if [ "$attempt" -gt "${#delays[@]}" ] \
    || ! grep -Eq 'status 429|HTTP Status: 429|Too Many Requests|Failed to fetch|Could not transfer|No plugin found for prefix|Could not find artifact' "$log"; then
    exit "$status"
  fi
  delay=${delays[$((attempt - 1))]}
  echo "ci-retry: Maven Central refused a download (attempt $attempt); retrying in ${delay} s"
  sleep "$delay"
  attempt=$((attempt + 1))
done
