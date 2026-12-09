#!/usr/bin/env bash
# Sets up AI testers for Spillway (https://github.com/pierridotite/mobile-agent-testers) and starts one run.
# Run it on your own computer (macOS/Linux terminal, or Git Bash on Windows), in the folder where the
# testers repo should live. Safe to run again: steps already done are skipped.
#
# What it costs: nothing extra, if you choose option 1 (your Claude Pro/Max subscription) when asked.
#  - The testers repo is PRIVATE, so GitHub runs it on your included Actions minutes (Linux only, 1x).
#    A run with 2 phones takes roughly 40-80 minutes of that allowance.
#  - Option 2 (an Anthropic API key) is billed per token: don't choose it.
#
# Usage: bash run-testers.sh [personas]      default personas: malik,grace
set -euo pipefail

APP_REPO=Nikolas-Stepan/Task-auto-app
TESTERS=spillway-testers
PERSONAS=${1:-malik,grace}   # Android 12+ only: Spillway needs Android 12 (anna, kenji, ravi can't install it)

for c in gh git openssl; do command -v $c >/dev/null || { echo "Install $c first."; exit 1; }; done
gh auth status >/dev/null 2>&1 || { echo "Run: gh auth login"; exit 1; }
ME=$(gh api user -q .login)

# 1. A private testers repo from the template
if [ ! -d "$TESTERS/.git" ]; then
  if ! gh repo view "$ME/$TESTERS" >/dev/null 2>&1; then
    gh repo create "$TESTERS" --private --template pierridotite/mobile-agent-testers
    sleep 5   # GitHub fills the new repo from the template in the background
  fi
  gh repo clone "$ME/$TESTERS"
fi
cd "$TESTERS"

# 2. The template's own setup: results key pair (private half stays on this computer) and Claude access.
#    When it asks, choose 1 and paste the token from `claude setup-token` (run that in another terminal).
bash setup.sh

# 3. Read-only access to the private Spillway repo
if ! gh secret list --json name -q '.[].name' | grep -qx SOURCE_REPO_TOKEN; then
  cat <<MSG

The testers need to read the private $APP_REPO repo. Create a read-only token:
  1. Open https://github.com/settings/personal-access-tokens/new
  2. Name: spillway-testers. Expiration: 30 days.
  3. Repository access: Only select repositories -> $(echo $APP_REPO | cut -d/ -f2)
  4. Permissions -> Repository -> Contents: Read-only. Nothing else.
  5. Generate, copy it, and paste it at the prompt below (it is hidden, and goes straight into a GitHub secret).
MSG
  gh secret set SOURCE_REPO_TOKEN
fi

# 4. Spillway's brief for the agents
mkdir -p briefs
gh api "repos/$APP_REPO/contents/testing/spillway-brief.md" -H "Accept: application/vnd.github.raw" > briefs/spillway.md
if ! git diff --quiet -- briefs/spillway.md 2>/dev/null || ! git ls-files --error-unmatch briefs/spillway.md >/dev/null 2>&1; then
  git add briefs/spillway.md && git commit -qm "Add Spillway brief" && git push -q
fi

# 5. Start the run: debug build without the on-device models (quick to build, installs on the emulator)
gh workflow run agent-testers.yml \
  -f source_repo="$APP_REPO" -f app_dir=. -f app_id=app.spillway.debug \
  -f android_build="chmod +x gradlew && ./gradlew :app:assembleDebug -Pspillway.native=false --no-daemon" \
  -f apk_path=app/build/outputs/apk/debug/app-debug.apk \
  -f android_personas="$PERSONAS" -f ios_personas=none \
  -f brief=briefs/spillway.md -f model=sonnet
sleep 5
RUN=$(gh run list --workflow agent-testers.yml -L 1 --json databaseId -q '.[0].databaseId')
echo "Started run $RUN. Following it (Ctrl+C stops following, not the run)..."
gh run watch "$RUN" || true

# 6. Download and decrypt the reports on this computer
bash scripts/collect.sh "$RUN"
echo
echo "Reports: $(pwd)/runs/$RUN/SUMMARY.md (one folder per persona with report.md and screenshots)."
