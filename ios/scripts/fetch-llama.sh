#!/usr/bin/env bash
# Builds llama.xcframework from source into the SpillwayNative package (macOS only, ~15 min, cached in CI).
# The official llama.cpp release zip has no iOS Simulator slice, and the Simulator is where the app is tested.
# usage: fetch-llama.sh [BUILD ...]   builds: ios-sim (default) ios-device – pass both for a real-device build.
set -euo pipefail
TAG=b13132
OUT="$(cd "$(dirname "$0")/.." && pwd)/Packages/SpillwayNative/Frameworks"
if [ "$#" -eq 0 ]; then set -- ios-sim; fi
if [ -d "$OUT/llama.xcframework" ]; then
    # A previous simulator-only build must not be reused for a phone archive.
    available=true
    for target in "$@"; do
        case "$target" in
            ios-device) test -d "$OUT/llama.xcframework/ios-arm64" || available=false ;;
            ios-sim) compgen -G "$OUT/llama.xcframework/ios-*-simulator" >/dev/null || available=false ;;
            *) echo "Unsupported iOS target: $target" >&2; exit 1 ;;
        esac
    done
    if "$available"; then echo "llama.xcframework already built for $*"; exit 0; fi
fi
SRC="${LLAMA_SRC:-${TMPDIR:-/tmp}/llama.cpp-$TAG}"
[ -d "$SRC" ] || git clone -q --depth 1 --branch "$TAG" https://github.com/ggml-org/llama.cpp "$SRC"
(cd "$SRC" && ./build-xcframework.sh "$@")
mkdir -p "$OUT"
# Replace only this generated framework after a successful build.
ditto "$SRC/build-apple/llama.xcframework" "$OUT/llama.xcframework"
