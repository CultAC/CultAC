#!/usr/bin/env bash
# Runs a command that fetches dependencies, retrying it with backoff: Maven Central answers 429 Too Many Requests
# under load and third-party repositories stall at times. Only for trusted host steps that need the network.
set -uo pipefail
attempts="${RETRY_ATTEMPTS:-3}"
attempt=1
while true; do
  "$@"
  rc=$?
  if [[ "$rc" -eq 0 ]]; then exit 0; fi
  if [[ "$attempt" -ge "$attempts" ]]; then exit "$rc"; fi
  echo "::warning::Dependency fetch attempt $attempt of $attempts failed (exit $rc); retrying"
  sleep $((attempt * 60))
  attempt=$((attempt + 1))
done
