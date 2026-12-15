#!/usr/bin/env bash
# Puts a minimal `unzip` on the PATH of the later steps of a Windows CI job (GITHUB_PATH).
#
# Why: the Git Bash of the Windows runners has no `unzip`, and `mvnw` then silently swaps the
# distribution it downloads from .zip to .tar.gz and checks that against the .zip's SHA-256, so a
# fresh download fails with "Failed to validate Maven distribution SHA-256" (apache/maven-wrapper
# #425, still open). The build only passed there while the wrapper cache was warm; a cold cache at
# tag time would have failed the release build (GA review #244).
#
# The shim answers the one call `mvnw` makes, `unzip [-q] <zip> -d <dir>`, with the runner's own
# 7-Zip. Usage: bash scripts/ci-windows-unzip.sh [<shim dir>]  (default $RUNNER_TEMP/unzip-shim)
set -euo pipefail
shim="${1:-${RUNNER_TEMP:?RUNNER_TEMP is not set}/unzip-shim}"
sevenzip="$(command -v 7z 2>/dev/null || true)"
[ -n "$sevenzip" ] || sevenzip="/c/Program Files/7-Zip/7z.exe"
[ -x "$sevenzip" ] || { echo "::error::7-Zip not found; cannot provide unzip for mvnw"; exit 1; }
mkdir -p "$shim"
cat > "$shim/unzip" <<SHIM
#!/usr/bin/env bash
# unzip shim for mvnw (scripts/ci-windows-unzip.sh): unzip [-q] <zip> -d <dir>
set -euo pipefail
zip=""; dir="."
while [ \$# -gt 0 ]; do
  case "\$1" in
    -q) shift ;;
    -d) dir="\$2"; shift 2 ;;
    *) zip="\$1"; shift ;;
  esac
done
[ -n "\$zip" ] || { echo "unzip shim: no archive given" >&2; exit 2; }
exec "$sevenzip" x -y -bd -o"\$(cygpath -w "\$dir")" "\$(cygpath -w "\$zip")" > /dev/null
SHIM
chmod +x "$shim/unzip"
if [ -n "${GITHUB_PATH:-}" ]; then
  echo "$(cygpath -w "$shim")" >> "$GITHUB_PATH"
fi
echo "unzip shim in $shim (7-Zip: $sevenzip)"
