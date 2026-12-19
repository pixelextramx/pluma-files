#!/usr/bin/env bash
# Pruebas Kotlin en JVM (v0.3.3+): frontera RustSafe,
# accesibilidad, tiempo relativo, ancla de scroll, entrega de
# listas y catálogo de categorías. Sin teléfono ni emulador.
#
# Uso:  ./run-kotlin-tests.sh
#
# Necesita un JDK 17+ y el android.jar del SDK (solo para
# compilar; las pruebas no llaman APIs de Android). El
# compilador Kotlin se busca en PATH (kotlinc) o en la caché
# de Gradle de esta máquina.
set -euo pipefail
cd "$(dirname "$0")"

JAVA_BIN="${JAVA_HOME:+$JAVA_HOME/bin/java}"
[ -n "${JAVA_BIN:-}" ] && [ -x "$JAVA_BIN" ] || JAVA_BIN="$(command -v java || true)"
if [ -z "${JAVA_BIN:-}" ] && [ -x "$HOME/jdk17/jdk-17.0.21.1+2/bin/java" ]; then
  JAVA_BIN="$HOME/jdk17/jdk-17.0.21.1+2/bin/java"
fi
[ -n "${JAVA_BIN:-}" ] || { echo "No encontré java (JDK 17+)"; exit 1; }

SDK="${ANDROID_HOME:-$HOME/Android/Sdk}"
ANDROID_JAR="$(ls "$SDK"/platforms/android-*/android.jar 2>/dev/null | sort | tail -1)"
[ -n "$ANDROID_JAR" ] || { echo "No encontré android.jar en $SDK"; exit 1; }

OUT="$(mktemp -d)"
trap 'rm -rf "$OUT"' EXIT
SRC="app/src/main/java/com/plumafiles/app/Strings.kt
app/src/main/java/com/plumafiles/app/FileUtils.kt
app/src/main/java/com/plumafiles/app/Catalog.kt
app/src/main/java/com/plumafiles/app/Analysis.kt
app/src/main/java/com/plumafiles/app/PlumaProvider.kt
app/src/main/java/com/plumafiles/app/PromoStyle.kt
app/src/main/java/com/plumafiles/app/SongLyrics.kt
app/src/main/java/com/plumafiles/app/OfficePrintMath.kt
app/src/main/java/com/plumafiles/app/EqModel.kt
app/src/main/java/com/plumafiles/app/PullRefresh.kt
app/src/main/java/com/plumafiles/app/SearchModel.kt
app/src/main/java/com/plumafiles/app/SearchIndex.kt
app/src/main/java/com/plumafiles/app/PlaybackModel.kt
app/src/main/java/com/plumafiles/app/FloatPcm.kt
app/src/main/java/com/plumafiles/app/DvcModel.kt
app/src/main/java/com/plumafiles/app/DecoderModel.kt
app/src/main/java/com/plumafiles/app/HiResModel.kt
app/src/main/java/com/plumafiles/app/ListDiff.kt
app/src/main/java/com/plumafiles/app/AudioOutputModel.kt
app/src/main/java/com/plumafiles/app/VideoHoldModel.kt
app/src/main/java/com/plumafiles/app/BatchRename.kt
app/src/main/java/com/plumafiles/app/Tags.kt
app/src/main/java/com/plumafiles/app/MusicLibrary.kt
app/src/main/java/com/plumafiles/app/FastScroll.kt
app/src/main/java/com/plumafiles/app/ThumbQueue.kt
app/src/main/java/com/plumafiles/app/PlayerPolish.kt
app/src/main/java/com/plumafiles/app/AudioMetaModel.kt
app/src/test/java/com/plumafiles/app/PlumaUnitTest.kt"

CACHE="$HOME/.gradle/caches/modules-2/files-2.1"
KOTLINC_JAR="$(find "$CACHE/org.jetbrains.kotlin/kotlin-compiler-embeddable" \
  -name 'kotlin-compiler-embeddable-*.jar' 2>/dev/null | sort | tail -1)"
STDLIB_JAR="$(find "$CACHE/org.jetbrains.kotlin/kotlin-stdlib" \
  -name 'kotlin-stdlib-*.jar' 2>/dev/null | grep -v sources | sort | tail -1)"

if command -v kotlinc >/dev/null 2>&1; then
  kotlinc -classpath "$ANDROID_JAR" -jvm-target 17 -d "$OUT" $SRC
  RUN_CP="$OUT:$ANDROID_JAR"
elif [ -n "$KOTLINC_JAR" ] && [ -n "$STDLIB_JAR" ]; then
  ANNOT_JAR="$(find "$CACHE/org.jetbrains/annotations" -name 'annotations-*.jar' 2>/dev/null | sort | tail -1)"
  REFLECT_JAR="$(find "$CACHE/org.jetbrains.kotlin/kotlin-reflect" -name 'kotlin-reflect-*.jar' 2>/dev/null | sort | tail -1)"
  COROUTINES_JAR="$(find "$CACHE/org.jetbrains.kotlinx/kotlinx-coroutines-core-jvm" -name 'kotlinx-coroutines-core-jvm-*.jar' 2>/dev/null | sort | tail -1)"
  "$JAVA_BIN" -Xmx1g \
    -cp "$KOTLINC_JAR:$ANNOT_JAR:$STDLIB_JAR:$REFLECT_JAR:$COROUTINES_JAR" \
    org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
    -classpath "$ANDROID_JAR:$STDLIB_JAR" \
    -jvm-target 17 -no-stdlib -no-reflect -d "$OUT" $SRC
  RUN_CP="$OUT:$ANDROID_JAR:$STDLIB_JAR"
else
  echo "No encontré kotlinc ni el compilador en la caché de Gradle"
  exit 1
fi

"$JAVA_BIN" -cp "$RUN_CP" com.plumafiles.app.PlumaUnitTestKt
