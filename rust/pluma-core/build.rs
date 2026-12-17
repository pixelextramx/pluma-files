//! En Android, el código C++ de UnRAR necesita la libc++ del NDK.
//! Sin enlazarla, el .so queda con símbolos C++ sin resolver y Android
//! no ofrece libc++_shared a las apps: dlopen falla y la app se cierra
//! al abrir (bug real de la v0.1.2). Se enlaza ESTÁTICA para que el
//! motor sea autosuficiente. Va en build.rs y no en RUSTFLAGS porque
//! Cargo coloca estas librerías después de los objetos; puestas antes,
//! el enlazador las descarta por «no usadas todavía».
//!
//! Ojo: NO se agrega la carpeta del sysroot a la ruta de búsqueda tal
//! cual, porque ahí también viven libc.a/libm.a/libdl.a y el enlazador
//! acabaría enlazando bionic estática (no soportado). Se copian solo
//! libc++_static.a y libc++abi.a a OUT_DIR y se busca ahí.

use std::path::PathBuf;

fn main() {
    let target = std::env::var("TARGET").unwrap_or_default();
    if !target.contains("android") {
        return;
    }
    let ndk = match std::env::var("ANDROID_NDK_HOME") {
        Ok(v) => v,
        Err(_) => return,
    };
    let host = if cfg!(target_os = "windows") {
        "windows-x86_64"
    } else if cfg!(target_os = "macos") {
        "darwin-x86_64"
    } else {
        "linux-x86_64"
    };
    let arch = target.split('-').next().unwrap_or("aarch64");
    let sysroot_lib = PathBuf::from(format!(
        "{ndk}/toolchains/llvm/prebuilt/{host}/sysroot/usr/lib/{arch}-linux-android"
    ));
    let out_dir = PathBuf::from(std::env::var("OUT_DIR").unwrap());
    for lib in ["libc++_static.a", "libc++abi.a"] {
        let src = sysroot_lib.join(lib);
        if src.exists() {
            let _ = std::fs::copy(&src, out_dir.join(lib));
        }
    }
    println!("cargo:rustc-link-search=native={}", out_dir.display());
    println!("cargo:rustc-link-lib=static=c++_static");
    println!("cargo:rustc-link-lib=static=c++abi");
}
