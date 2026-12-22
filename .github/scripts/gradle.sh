#!/usr/bin/env bash
# Runs Gradle and, if it fails, posts the key error lines as a GitHub annotation
# so the failure can be read without opening the full log.
set -o pipefail
./gradlew "$@" --console=plain 2>&1 | tee gradle-output.log
status=${PIPESTATUS[0]}
if [ "$status" -ne 0 ]; then
  summary=$(grep -E "What went wrong|^e: |FAILED|Caused by|^> |error:" -A2 gradle-output.log | grep -v "^--$" | head -30)
  summary=${summary//'%'/'%25'}
  summary=${summary//$'\r'/}
  summary=${summary//$'\n'/'%0A'}
  echo "::error title=Gradle $*::${summary}"
fi
exit "$status"
