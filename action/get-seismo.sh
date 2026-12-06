#!/usr/bin/env bash
# Puts seismo.jar in $RUNNER_TEMP/seismo-bin (step 2c′). Usage: get-seismo.sh <action dir> <owner/repo> [capture]
#   With <action dir>/release.json: downloads seismo-<v>.jar (and seismo-capture-<v>.jar with "capture") from the
#   GitHub Release v<v> of <owner/repo>, checks each SHA-256 against release.json and stops on any mismatch, before
#   anything runs. "capture" also installs seismo-capture into the local Maven repository.
#   Without release.json (development): builds from the Action's own source.
set -euo pipefail
action_dir=$1
repo=$2
want_capture=${3:-}
bin="$RUNNER_TEMP/seismo-bin"
mkdir -p "$bin"
release="$action_dir/release.json"
root="$action_dir/.."
[ -f "$root/pom.xml" ] || root="$action_dir/../.."

if [ ! -f "$release" ]; then
  echo "no release.json: building Seismo from the Action's source"
  if [ -n "$want_capture" ]; then
    mvn -B -ntp -q -f "$root/pom.xml" -pl seismo-capture,seismo-cli install -DskipTests
  else
    mvn -B -ntp -q -f "$root/pom.xml" -pl seismo-cli package -DskipTests
  fi
  cp "$root/seismo-cli/target/seismo.jar" "$bin/seismo.jar"
  exit 0
fi

version=$(jq -r '.version' "$release")
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || { echo "::error::release.json: bad version"; exit 1; }
[[ "$repo" =~ ^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$ ]] || { echo "::error::bad action repository: $repo"; exit 1; }

fetch() { # <asset> <release.json key> <target>
  curl -fsSL --retry 3 -o "$3" "https://github.com/$repo/releases/download/v$version/$1"
  expected=$(jq -r --arg k "$2" '.sha256[$k]' "$release")
  actual=$(sha256sum "$3" | cut -d' ' -f1)
  if [ "$expected" != "$actual" ]; then
    echo "::error::$1: SHA-256 $actual does not match release.json ($expected); not running"
    rm -f "$3"
    exit 1
  fi
  echo "$1: SHA-256 matches release.json"
}

fetch "seismo-$version.jar" seismo "$bin/seismo.jar"
if [ -n "$want_capture" ]; then
  fetch "seismo-capture-$version.jar" seismo-capture "$bin/seismo-capture.jar"
  mvn -B -ntp -q install:install-file -Dfile="$bin/seismo-capture.jar" -DgroupId=dev.seismo \
    -DartifactId=seismo-capture -Dversion="$version" -Dpackaging=jar
fi
