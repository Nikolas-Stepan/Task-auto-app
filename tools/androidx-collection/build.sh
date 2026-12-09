#!/usr/bin/env bash
# Builds a local androidx.collection jar for the desktop design preview ONLY (not used by the Android app).
#
# Why: Compose Desktop 1.8 depends on androidx.collection, which is published only on Google's Maven
# (dl.google.com). Where that host is unreachable, this compiles the same library from the official
# AndroidX sources (github.com/androidx/androidx, androidx-main branch, Apache-2.0) instead of using a
# third-party mirror. Two small source-only stand-ins are added: stubs for @IntRange/@RestrictTo
# (stubs/) and the JVM actual of floatFromBits (shim/). Needs: curl, java, javac, jar, and a Gradle
# cache containing kotlin-compiler-embeddable 2.2.20 (any ./gradlew run of this project provides it).
#
# Usage: tools/androidx-collection/build.sh OUT_DIR   → OUT_DIR/androidx-collection-local.jar
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
OUT="$(mkdir -p "${1:?output dir}" && cd "$1" && pwd)"
REF="${ANDROIDX_REF:-androidx-main}"
BASE="https://raw.githubusercontent.com/androidx/androidx/$REF/collection/collection/src"
C="${GRADLE_USER_HOME:-$HOME/.gradle}/caches/modules-2/files-2.1"
WORK="$OUT/work"; rm -rf "$WORK"; mkdir -p "$WORK/src" "$WORK/classes"

while read -r f; do
  ss="${f%%/*}"; rel="${f#*/}"; lang=kotlin; [[ "$f" == *.java ]] && lang=java
  mkdir -p "$WORK/src/$ss/$(dirname "$rel")"
  curl -fsS -o "$WORK/src/$ss/$rel" "$BASE/$ss/$lang/$rel"
done < "$HERE/files.txt"
curl -fsS -o "$WORK/jspecify.jar" https://repo1.maven.org/maven2/org/jspecify/jspecify/1.0.0/jspecify-1.0.0.jar

jars() { ls $1 2>/dev/null | grep -v sources | tr '\n' ':'; }
KC="$(jars "$C/org.jetbrains.kotlin/kotlin-compiler-embeddable/2.2.20/*/*.jar")$(jars "$C/org.jetbrains.kotlin/kotlin-stdlib/2.2.20/*/kotlin-stdlib-2.2.20.jar")$(jars "$C/org.jetbrains.kotlin/kotlin-script-runtime/2.2.20/*/*.jar")$(jars "$C/org.jetbrains.kotlin/kotlin-reflect/*/*/*.jar")$(jars "$C/org.jetbrains.kotlin/kotlin-daemon-embeddable/2.2.20/*/*.jar")$(jars "$C/org.jetbrains.kotlinx/kotlinx-coroutines-core-jvm/*/*/*.jar")$(jars "$C/org.jetbrains/annotations/*/*/*.jar")"
STD="$(ls $C/org.jetbrains.kotlin/kotlin-stdlib/2.2.20/*/kotlin-stdlib-2.2.20.jar | grep -v sources | head -1)"
COMMON="$(find "$WORK/src/commonMain" "$HERE/stubs" -name '*.kt' | paste -sd, -)"

java -Xmx2g -cp "$KC" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -cp "$STD" -jvm-target 1.8 -nowarn \
  -opt-in=kotlin.contracts.ExperimentalContracts -Xmulti-platform -Xcommon-sources="$COMMON" -Xexpect-actual-classes \
  -module-name collection -d "$WORK/classes" $(find "$WORK/src" "$HERE/stubs" "$HERE/shim" -name '*.kt' -o -name '*.java')
javac -nowarn -source 8 -target 8 -cp "$WORK/classes:$STD:$WORK/jspecify.jar" -d "$WORK/classes" $(find "$WORK/src" -name '*.java')
(cd "$WORK/classes" && jar cf "$OUT/androidx-collection-local.jar" .)
echo "$OUT/androidx-collection-local.jar"
