#!/usr/bin/env bash
# Descarga las dependencias del reproductor interno (v0.2.0) para la
# ruta de compilación manual (aapt2 + kotlinc + d8). Con Gradle /
# Android Studio NO hace falta: app/build.gradle.kts ya declara
# androidx.media3:media3-exoplayer:1.8.0 y Gradle baja lo demás.
#
# Solo el núcleo de ExoPlayer y sus dependencias mínimas: sin
# media3-ui (controles propios), sin dash/hls/rtsp y sin
# decodificadores por software. Cada archivo se verifica con el
# SHA-1 publicado por Google/Maven Central.
set -euo pipefail

DEST="${1:-$HOME/.cache/pluma-media3}"
mkdir -p "$DEST"
cd "$DEST"

dl() {
  local url="$1" file
  file="$(basename "$url")"
  if [ ! -f "$file" ]; then
    curl -fsSL -o "$file" "$url"
  fi
  curl -fsSL -o "$file.sha1" "$url.sha1"
  echo "$(cat "$file.sha1")  $file" | sha1sum -c -
}

GOOGLE="https://dl.google.com/dl/android/maven2"
for m in media3-exoplayer media3-common media3-datasource media3-decoder \
         media3-extractor media3-container media3-database; do
  dl "$GOOGLE/androidx/media3/$m/1.8.0/$m-1.8.0.aar"
done
dl "$GOOGLE/androidx/core/core/1.8.0/core-1.8.0.aar"
dl "$GOOGLE/androidx/exifinterface/exifinterface/1.3.6/exifinterface-1.3.6.aar"
dl "$GOOGLE/androidx/collection/collection/1.2.0/collection-1.2.0.jar"
dl "$GOOGLE/androidx/annotation/annotation-experimental/1.3.1/annotation-experimental-1.3.1.aar"
dl "$GOOGLE/androidx/concurrent/concurrent-futures/1.0.0/concurrent-futures-1.0.0.jar"
dl "$GOOGLE/androidx/versionedparcelable/versionedparcelable/1.1.1/versionedparcelable-1.1.1.aar"
dl "$GOOGLE/androidx/lifecycle/lifecycle-runtime/2.3.1/lifecycle-runtime-2.3.1.aar"
dl "$GOOGLE/androidx/lifecycle/lifecycle-common/2.3.1/lifecycle-common-2.3.1.jar"
dl "https://repo1.maven.org/maven2/com/google/guava/guava/33.3.1-android/guava-33.3.1-android.jar"
dl "https://repo1.maven.org/maven2/com/google/guava/failureaccess/1.0.2/failureaccess-1.0.2.jar"

echo "Dependencias Media3 listas en $DEST"
