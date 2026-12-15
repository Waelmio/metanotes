#!/usr/bin/env bash
# Runs Gradle, and runs it again after a pause (up to 3 times in all) when a download was refused. GitHub's machines
# share their internet addresses, so the library sites sometimes answer "429 Too Many Requests"; Gradle then gives that
# site up for the rest of the build. What was downloaded is kept between tries. Any other failure stops at once.
# Only a safety net: what really helps is asking those sites for less (the saved downloads, and settings.gradle.kts).
set -uo pipefail
log="$(mktemp)"
trap 'rm -f "$log"' EXIT
for try in 1 2 3; do
  ./gradlew "$@" --console=plain 2>&1 | tee "$log"
  code=${PIPESTATUS[0]}
  [ "$code" -eq 0 ] && exit 0
  grep -qE "Could not (resolve|GET|HEAD|download)|Received status code|was not found in any of the following sources" "$log" || exit "$code"
  [ "$try" -eq 3 ] && break
  pause=$((try * ${RETRY_PAUSE:-60}))
  echo "::warning::A download was refused (try $try of 3). Trying again in $pause seconds."
  sleep "$pause"
done
exit "$code"
