#!/usr/bin/env bash
# Runs a command that fetches dependencies and retries it with backoff only when its output shows a network or fetch
# failure: Maven Central answers 429 Too Many Requests under load and third-party repositories stall at times. Any
# other failure, a compile error above all, exits at once. Only for trusted host steps that need the network.
set -uo pipefail
attempts="${RETRY_ATTEMPTS:-3}"
backoff="${RETRY_BACKOFF_SECONDS:-60}"
# "Could not resolve all files" also heads a missing artifact; only a per-dependency "Could not resolve g:a" counts.
network='status code (429|5[0-9][0-9])|Could not resolve [A-Za-z0-9_.-]+:|Could not (GET|HEAD)|Connection reset|timed out'
output="$(mktemp)"
trap 'rm -f "$output"' EXIT
attempt=1
while true; do
  "$@" 2>&1 | tee "$output"
  rc="${PIPESTATUS[0]}"
  if [[ "$rc" -eq 0 ]]; then exit 0; fi
  signature="$(grep -oE "$network" "$output" | head -n1)"
  if [[ -z "$signature" ]]; then exit "$rc"; fi
  if [[ "$attempt" -ge "$attempts" ]]; then
    echo "::error::Dependency fetch still failing after $attempts attempts (exit $rc, '$signature')"
    exit "$rc"
  fi
  wait=$((attempt * backoff))
  echo "::warning::Network failure '$signature' on attempt $attempt of $attempts (exit $rc); retrying in ${wait}s"
  sleep "$wait"
  attempt=$((attempt + 1))
done
