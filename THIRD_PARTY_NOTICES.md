# Avisos de terceros

Pluma Files se reparte bajo GPL-3.0 (ver `LICENSE`).
Las librerías siguientes conservan sus propias
licencias, compatibles con GPL-3.0 salvo la nota de
UnRAR al final.

## Android / Kotlin

- **AndroidX Media3 / ExoPlayer 1.8.0** y dependencias
  AndroidX (core, exifinterface, collection, lifecycle,
  annotation, concurrent, versionedparcelable):
  Apache-2.0.
- **Kotlin** (compilador y biblioteca estándar):
  Apache-2.0.
- **Guava** y failureaccess: Apache-2.0.
- **JNA 5.19.1**: LGPL-2.1-o-posterior o Apache-2.0
  (doble licencia; se usa bajo Apache-2.0).
- **libc++ del NDK** (enlazada estática en el motor):
  Apache-2.0 con excepción LLVM.

## Rust

- **UniFFI 0.33** (Mozilla, puente Rust↔Kotlin):
  MPL-2.0.
- **Symphonia 0.5** (decodificador FLAC/MP3 en Rust):
  MPL-2.0.
- **zip 9.9**: MIT.
- **sevenz-rust2 0.28** y lzma-rust2: Apache-2.0.
- **unrar / unrar_sys 0.5.8** (envoltura Rust):
  MIT o Apache-2.0. El código C++ de UnRAR que trae
  dentro tiene su propio aviso, abajo.
- Resto de crates del `Cargo.lock` (aes, flate2,
  sha1/sha2, crc32fast, regex, serde y demás):
  MIT, Apache-2.0, Zlib, Unlicense o CC0 según cada
  crate; todas permisivas y compatibles con GPL-3.0.

## UnRAR (lectura de archivos RAR)

Pluma solo lee y extrae RAR; no crea RAR ni recrea
su algoritmo de compresión. Aviso exigido por la
licencia de UnRAR, reproducido tal cual:

> UnRAR source code may be used in any software to
> handle RAR archives without limitations free of
> charge, but cannot be used to develop RAR (WinRAR)
> compatible archiver and to re-create RAR compression
> algorithm, which is proprietary. Distribution of
> modified UnRAR source code in separate form or as a
> part of other software is permitted, provided that
> full text of this paragraph, starting from "UnRAR
> source code" words, is included in license, or in
> documentation if license is not available, and in
> source code comments of resulting package.

Todos los derechos de RAR y de la utilidad UnRAR son
de su autor, Alexander Roshal. UnRAR se reparte
«tal cual», sin garantía de ningún tipo.
