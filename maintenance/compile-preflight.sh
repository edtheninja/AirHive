#!/usr/bin/env bash
# Compile against the pinned application's classes without changing the JAR.
set -euo pipefail
jar_path=$1
dest=$2
tmp=$(mktemp -d)
trap 'rm -rf -- "$tmp"' EXIT
if command -v sha256sum >/dev/null; then
  check=(sha256sum -c -)
else
  check=(shasum -a 256 -c -)
fi
echo "09b4151b59a4cc1de41a64e5df89ccb297ec5072c2c46e0e7243606ecac22271  $jar_path" | "${check[@]}"
jar xf "$jar_path" -C "$tmp" BOOT-INF/lib BOOT-INF/classes
javac -proc:none -cp "$tmp/BOOT-INF/lib/*:$tmp/BOOT-INF/classes" -d "$dest" "$(dirname "$0")/RedisPreflight.java"
