#!/usr/bin/env bash
# Builds Spillway.app for the iOS Simulator from a clean checkout (macOS runner). Used by the agent testers.
# Output: ios/build/Build/Products/Debug-iphonesimulator/Spillway.app
set -euo pipefail
cd "$(dirname "$0")/.."
# The project needs the newest Xcode on the runner (same pick as .github/workflows/ios.yml).
XCODE=$(ls -d /Applications/Xcode_26*.app 2>/dev/null | sort -V | tail -1 || true)
[ -n "$XCODE" ] && sudo xcode-select -s "$XCODE"
command -v xcodegen >/dev/null || brew install xcodegen
bash scripts/fetch-llama.sh
xcodegen generate
xcodebuild -project Spillway.xcodeproj -scheme Spillway -configuration Debug -sdk iphonesimulator \
  -destination 'generic/platform=iOS Simulator' -derivedDataPath build \
  EXCLUDED_ARCHS=x86_64 CODE_SIGNING_REQUIRED=NO build
