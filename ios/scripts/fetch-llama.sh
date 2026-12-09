#!/usr/bin/env bash
# Builds llama.xcframework from source into the SpillwayNative package (macOS only, ~15 min, cached in CI).
# The official llama.cpp release zip has no iOS Simulator slice, and the Simulator is where the app is tested.
# usage: fetch-llama.sh [BUILD ...]   builds: ios-sim (default) ios-device – pass both for a real-device build.
set -euo pipefail
TAG=b13132
OUT="$(cd "$(dirname "$0")/.." && pwd)/Packages/SpillwayNative/Frameworks"
[ -d "$OUT/llama.xcframework" ] && { echo "llama.xcframework already built"; exit 0; }
SRC="${LLAMA_SRC:-${TMPDIR:-/tmp}/llama.cpp-$TAG}"
[ -d "$SRC" ] || git clone -q --depth 1 --branch "$TAG" https://github.com/ggml-org/llama.cpp "$SRC"
(cd "$SRC" && ./build-xcframework.sh "${@:-ios-sim}")
mkdir -p "$OUT" && cp -R "$SRC/build-apple/llama.xcframework" "$OUT/"
