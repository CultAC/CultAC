#!/usr/bin/env bash
# Runs checkGeyserLinkage against each Geyser build in geyser-linkage.tsv. CultAC calls into Geyser's internals, which
# change between Geyser releases, and a reference that no longer links fails only when a Bedrock player joins.
# Each jar is verified against its pinned SHA-256 and kept in GEYSER_LINKAGE_CACHE between runs.
set -euo pipefail
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cache="${GEYSER_LINKAGE_CACHE:-$root/build/geyser-linkage}"
mkdir -p "$cache"
failed=()
while IFS=$'\t' read -r version build sha256; do
  [[ -z "$version" || "$version" == \#* ]] && continue
  if [[ ! "$version" =~ ^[0-9.]+$ || ! "$build" =~ ^[0-9]+$ || ! "$sha256" =~ ^[a-f0-9]{64}$ ]]; then
    echo "::error::Malformed Geyser pin: $version $build $sha256"
    exit 1
  fi
  jar="$cache/$sha256.jar"
  if ! echo "$sha256  $jar" | sha256sum --check --status 2>/dev/null; then
    curl --fail --silent --show-error --location --retry 3 --max-time 300 --output "$jar.part" \
      "https://download.geysermc.org/v2/projects/geyser/versions/$version/builds/$build/downloads/standalone"
    if ! echo "$sha256  $jar.part" | sha256sum --check --status; then
      rm -f "$jar.part"
      echo "::error::Geyser $version build $build does not match its pinned SHA-256"
      exit 1
    fi
    mv "$jar.part" "$jar"
  fi
  echo "::group::Geyser $version build $build"
  # The pin is a task input, so the check runs again for each jar.
  "$root/gradlew" -p "$root" --console=plain checkGeyserLinkage "-PgeyserLinkageJars=$jar" \
    || failed+=("$version build $build")
  echo "::endgroup::"
done < "$root/.github/scripts/geyser-linkage.tsv"
if ((${#failed[@]})); then
  printf '::error::CultAC does not link against Geyser %s\n' "${failed[@]}"
  exit 1
fi
