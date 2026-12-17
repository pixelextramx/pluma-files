# Pluma Files

**Navega, ligero como una pluma** 🪶

Versión **1.0.5** — código abierto
bajo GPL-3.0 (con aviso de UnRAR).

Explorador de archivos para Android rápido y ligero: unos
4.8 MB, sin anuncios, sin cuentas, sin internet y sin
rastreo. Motor de archivos en **Rust** y pantalla en
**Kotlin** con vistas, unidos con UniFFI.

[Read in English](README.en.md)


## Capturas

| Inicio | Música | Ecualizador |
|---|---|---|
| ![Inicio](docs/capturas/inicio.png) | ![Música](docs/capturas/musica.png) | ![Ecualizador](docs/capturas/ecualizador.png) |

| Letra sincronizada | Video | Comprimido |
|---|---|---|
| ![Letra](docs/capturas/letra-sincronizada.png) | ![Video](docs/capturas/video.png) | ![Comprimido](docs/capturas/comprimido.png) |

## Funciones

- **Explorador completo:** categorías al instante
  (Imágenes, Videos, Audio, Documentos, Descargas, APK),
  álbumes por carpeta, favoritos al inicio, Recientes,
  Archivos grandes, papelera con deshacer, búsqueda local
  y en todo el teléfono, selección múltiple, copiar,
  mover, renombrar, compartir y arrastrar para actualizar.
  La lista recuerda dónde estabas.
- **Comprimidos como carpeta:** ZIP, RAR y 7z, también
  con contraseña (ZipCrypto, AES, nombres cifrados).
  Extraer aquí o en carpeta nueva, crear ZIP eligiendo
  destino, aviso de espacio libre antes de empezar.
- **Música:** FLAC, MP3, AAC, OGG/Opus y WAV con
  reproductor propio, segundo plano, letra sincronizada
  incrustada o `.lrc` sin marcas técnicas, cola, volteo
  de carátula con datos, crossfade entre canciones,
  indicador de salida de audio y **ecualizador DSP en
  Rust**: 10 bandas, preamp, graves/agudos, balance,
  ancho estéreo, 11 preajustes y limitador de picos con
  anticipación que no aplana la dinámica.
- **Video:** MKV, MP4, WebM y más con ExoPlayer,
  controles transparentes, subtítulos, pistas de audio
  y 2× manteniendo el dedo en el borde.
- **Lectores:** texto y código con resaltado (motor
  Rust), PDF con zoom de pellizco y lector Office propio
  en Rust para Word, Excel y PowerPoint en vista de
  impresión ajustada a la hoja, con tablas modeladas.
- **Imágenes:** visor con zoom, GIF animado, ICO,
  editor con recorte, pluma, difuminar y pixelar
  guardando copia nueva.
- **Extras:** duplicados con SHA-256, mapa de espacio,
  respaldo exportable de favoritos y ajustes, archivos
  ocultos configurables y diagnóstico de fallos
  compartible sin rutas personales.


## Requisitos

- Android 11 o superior (minSdk 30), procesador arm64.
- Permiso «Acceso a todos los archivos» para explorar
  el almacenamiento. Android sigue protegiendo
  `Android/data` y `Android/obb` de otras apps.

## Compilar

Con Android Studio o Gradle, sin Rust: el motor ya
compilado va en `app/src/main/jniLibs/arm64-v8a/`.

```bash
./gradlew assembleDebug
```

Si cambias el código Rust, regenera el motor y el
puente Kotlin (necesitas Rust, `cargo-ndk` y el NDK):

```bash
export ANDROID_NDK_HOME=~/Android/Sdk/ndk/<versión>
./build-rust.sh
```

Pruebas:

```bash
cd rust/pluma-core && cargo test   # motor Rust
./run-kotlin-tests.sh              # lógica Kotlin en JVM
```

El historial completo de versiones está en
[`HISTORIAL.md`](HISTORIAL.md).

## Licencia

Pluma Files es software libre bajo la licencia
**GPL-3.0** (ver [`LICENSE`](LICENSE)): puedes usarla,
estudiarla, modificarla y repartirla, y las versiones
modificadas que repartas deben seguir siendo abiertas
bajo la misma licencia.

Las librerías de terceros conservan sus licencias;
ver [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md),
incluido el aviso de UnRAR para la lectura de RAR.

## Contribuidores

- **píxel (Muse AI)** 🐉 — desarrollo principal junto a Kevin.
