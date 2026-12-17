#!/usr/bin/env bash
# Regenera el motor Rust (.so arm64) y el puente Kotlin (UniFFI).
# Solo hace falta si cambias el código Rust; la APK normal se compila
# con Gradle/Android Studio sin Rust porque el .so ya va en el proyecto.
set -euo pipefail
cd "$(dirname "$0")/rust/pluma-core"
export PATH="$HOME/.cargo/bin:$PATH"
: "${ANDROID_NDK_HOME:?Define ANDROID_NDK_HOME apuntando a tu NDK, ej. ~/Android/Sdk/ndk/28.2.13676358}"

# 1) Puente Kotlin: se genera desde una compilación host sin strip,
#    porque el .so final (sin símbolos) ya no trae los metadatos de UniFFI.
cargo build --lib
cargo run --quiet --features bindgen --bin uniffi-bindgen -- generate \
  --library target/debug/libpluma_core.so \
  --language kotlin \
  --out-dir ../../app/src/main/java

# 2) Motor para el teléfono (arm64). Plataforma 30 = Android 11, el
#    mínimo de la app (unrar necesita lutimes, que no existe en API 21).
#    unrar_sys pide -lpthread; en Android pthread vive dentro de libc,
#    así que se le da una librería vacía para que el enlazador no falle.
#    OJO (bug v0.1.2, app no abría): el código C++ de UnRAR necesita la
#    libc++ del NDK. Sin enlazarla, el .so queda con símbolos C++ sin
#    resolver y Android no ofrece libc++_shared a las apps, así que
#    dlopen falla al arrancar. Se enlaza ESTÁTICA desde build.rs
#    (rustc-link-lib=static=c++), no desde aquí: vía RUSTFLAGS el
#    enlazador la descarta por orden. Verifica tras compilar que
#    `llvm-nm -D --undefined-only libpluma_core.so` no liste símbolos
#    _ZNSt… ni __cxa….
STUB="$HOME/.cache/pluma-stublibs"
mkdir -p "$STUB"
"$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-ar" rcs "$STUB/libpthread.a"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_RUSTFLAGS="-L $STUB"
cargo ndk -t arm64-v8a --platform 30 -o ../../app/src/main/jniLibs build --release --lib
echo "Listo: .so y puente Kotlin actualizados."
