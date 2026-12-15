#!/usr/bin/env bash
# Retry only transient Gradle dependency downloads. Never retry test or compilation failures.
set -euo pipefail
log=$(mktemp)
trap 'rm -f "$log"' EXIT
for delay in 0 20 60; do
  if (( delay > 0 )); then
    echo "::warning::Transient Gradle download failure. Retrying in ${delay}s."
    sleep "$delay"
  fi
  if "$@" 2>&1 | tee "$log"; then
    exit 0
  else
    status=$?
  fi
  if ! grep -Eq 'Could not (GET|HEAD) .*Received status code (429|502|503|504) from server:' "$log"; then
    exit "$status"
  fi
done
exit "$status"
