## Pluma Files v1.1.4

Motor de audio propio y reproductor pulido. Todo lo nuevo entra directo en esta versión estable, probada en un Motorola Edge 60 Pro. Sigue bajo 6 MB, sin normalizador y sin permisos nuevos. Instala encima de v1.1.3 sin desinstalar.

### Cambios desde v1.1.3

- **Motor de audio float 32 propio:** todo PCM se convierte a float 32, pasa por el ecualizador Rust en float y sale a AudioTrack float, sin bajar a 16 bits ni en FLAC de 24 bits. Cola, gapless, crossfade, posición, pausa, segundo plano/notificación, letra y salida de audio se conservan.
- **Decodificador propio FLAC y MP3 en Rust** (Symphonia): decodifica a float 32 sin depender del decodificador de Android, con seek y gapless/crossfade cuidados. AAC/OGG/WAV y video siguen con Android, y si el decodificador propio no valida o falla, se reconstruye con el de Android en la misma canción y segundo: la música nunca se queda sin sonar. Todos los formatos revisados.
- **Volumen tipo Poweramp:** ganancia directa (DVC) calibrada por salida (DAC USB, cable, Bluetooth, altavoz) con volumen absoluto por USB. Preamp de 0 a +18 dB, solo hacia arriba, según el margen real de la salida, subiendo el volumen general de la canción. Al pausar, detener o apagar el EQ se restaura el volumen del sistema.
- **Ecualizador:** bandas ±15 dB, graves y agudos con cuerpo sin tapar ni distorsionar la voz, limitador que solo frena los picos sin bajar el volumen de la canción, reducción del limitador visible en vivo y salida hi-res pedida a la tasa exacta cuando pasa de 48 kHz y Android concede la ruta directa.
- **Reproductor pulido:** letra fluida palabra por palabra, mini-reproductor con portada y progreso, estadísticas más claras, tema con varios colores dominantes de la carátula, fade al deslizar, fundido suave al pausar, widget con portada y progreso, cola con arrastre y quitar fácil, botones legibles sobre cualquier carátula, «Salida: estándar/Hi-res» sobre el dispositivo y carátulas con respaldo cuando no cargan.
- **Correcciones:** aleatorio inteligente que ya no se atora, notificaciones que no traban la música ni hacen parpadear play/pausa, arranque en frío rápido, canción conservada al volver del segundo plano y listas desde el principio al volver de una carpeta o ventana.
- **Audio:** nombres sin extensión y, en FLAC/MP3, descripción tipo · kHz · duración. Fuera el icono de play sobrante de los Accesos en Inicio.

Pruebas: Rust 94/94 y Kotlin 577/577, humo de reproducción incluido.

Android 11+, arm64. Código abierto GPL-3.0 (con aviso de UnRAR). Firmada como píxel.
