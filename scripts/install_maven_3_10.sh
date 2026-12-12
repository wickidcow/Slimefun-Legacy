#!/usr/bin/env bash
set -euo pipefail

# Verify the published Apache binary before changing the runner's Maven PATH.
MAVEN_VERSION=3.10.2
MAVEN_SHA512=57d2db6b37e7582119137ade544557bba741b29e62109ef81539a2bdfd6d0e641fdd5d8edb014af1816d0510deac6fac8f347433b3a1aa36316ba85aa77b8119
: "${RUNNER_TEMP:?This installer must run on GitHub Actions}"
: "${GITHUB_PATH:?GitHub Actions PATH file is required}"

filename="apache-maven-${MAVEN_VERSION}-bin.tar.gz"
# Do not overlay a previous Maven installation or reuse a stale tarball.
install_root="$(mktemp -d "${RUNNER_TEMP}/slimefun-maven-${MAVEN_VERSION}.XXXXXX")"
installed=false
trap 'if [[ "$installed" != true ]]; then rm -rf -- "$install_root"; fi' EXIT
archive="${install_root}/$filename"
partial="${archive}.partial"

# Apache rotates releases off its live mirror. Bound connection stalls on
# the archive host and try the identical published binary from Central last.
download_maven_distribution() {
  local base
  for base in \
    "https://downloads.apache.org/maven/maven-3/${MAVEN_VERSION}/binaries" \
    "https://archive.apache.org/dist/maven/maven-3/${MAVEN_VERSION}/binaries" \
    "https://repo.maven.apache.org/maven2/org/apache/maven/apache-maven/${MAVEN_VERSION}"; do
    if curl --fail --location --proto '=https' --silent --show-error \
      --connect-timeout 10 --max-time 60 --retry 1 --retry-max-time 30 \
      --output "$partial" "$base/$filename"; then
      return 0
    fi
  done
  echo "Could not download Apache Maven ${MAVEN_VERSION} from any pinned source." >&2
  return 1
}

download_maven_distribution
# Only transport failures can select another mirror. Never retry a digest mismatch.
if ! printf '%s  %s\n' "$MAVEN_SHA512" "$partial" | sha512sum --check --status; then
  echo "Apache Maven ${MAVEN_VERSION} failed SHA-512 verification." >&2
  exit 1
fi
mv -- "$partial" "$archive"
tar -xzf "$archive" -C "$install_root"
maven_bin="${install_root}/apache-maven-${MAVEN_VERSION}/bin"
"$maven_bin/mvn" --version | awk -v version="$MAVEN_VERSION" '$1 == "Apache" && $2 == "Maven" && $3 == version { print; found=1 } END { exit !found }'
printf '%s\n' "$maven_bin" >> "$GITHUB_PATH"
installed=true
