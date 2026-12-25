#!/usr/bin/env bash
# Copies the APKs of one build type into dist/ under names that say what they are.
# Usage: collect-apks.sh release|debug
set -euo pipefail

type="$1"
version=$(sed -nE 's/.*versionName = "([^"]+)".*/\1/p' app/build.gradle.kts)
test -n "$version"
suffix=""
if [ "$type" = "debug" ]; then suffix="-debug"; fi

mkdir -p dist
for abi in arm64-v8a armeabi-v7a x86_64 universal; do
  cp "app/build/outputs/apk/$type/app-$abi-$type.apk" "dist/FolioReader-v$version-$abi$suffix.apk"
done
ls -l dist
