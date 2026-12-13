#!/usr/bin/env bash
# Runs a command; when it fails because Maven Central refused a download with HTTP 429
# ("Could not transfer ... 429"), waits and runs it once more. Any other failure, and a 429 the
# resolver itself retried past, are not retried: a real test failure must not cost a second run.
# Usage: scripts/ci-retry.sh ./mvnw -B verify
set -o pipefail
log="$(mktemp)"
trap 'rm -f "$log"' EXIT
"$@" 2>&1 | tee "$log"
status=${PIPESTATUS[0]}
if [ "$status" -eq 0 ]; then
  exit 0
fi
if grep -Eq 'Could not transfer.*429' "$log"; then
  echo "ci-retry: Maven Central rate-limited the download; retrying once in 30 s"
  sleep 30
  exec "$@"
fi
exit "$status"
