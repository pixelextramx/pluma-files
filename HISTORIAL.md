# Pluma Files — v1.1.4

**v1.1.4: motor de audio propio y reproductor pulido.**
Todo lo nuevo entra directo en esta versión estable,
probada por Kevin en su Motorola. Sigue bajo 6 MB,
sin normalizador y sin permisos nuevos.

- **Motor de audio float 32 propio:** sink propio entre
  el decodificador y AudioTrack; todo PCM se convierte
  a float 32, pasa por el ecualizador Rust en float y
  sale a AudioTrack float, sin bajar a 16 bits ni en
  FLAC de 24 bits. Cola, gapless, crossfade, posición,
  pausa, segundo plano/notificación, letra y salida de
  audio se conservan.
- **Decodificador propio FLAC y MP3 en Rust**
  (Symphonia, Rust puro): las tramas FLAC/MP3 se
  decodifican a float 32 sin depender del decodificador
  de Android, con seek y gapless/crossfade cuidados.
  AAC/OGG/WAV y video siguen con Android, y si el
  decodificador propio no valida o falla, se reconstruye
  con el de Android en la misma canción y segundo: la
  música nunca se queda sin sonar. Todos los formatos
  revisados: FLAC 16/24/32 bits hasta 192 kHz y más,
  MP3 MPEG1/2/2.5, AAC/M4A, Ogg Vorbis, Opus, WAV/PCM
  y AMR; ALAC/WMA/AC3 según el teléfono.
- **Volumen tipo Poweramp:** ganancia directa (DVC)
  calibrada por salida (DAC USB, cable, Bluetooth,
  altavoz) con volumen absoluto por USB, para que
  preamp y graves empujen con margen sin que el
  limitador aplaste; al pausar, detener o apagar el EQ
  se restaura el volumen del sistema. Preamp de 0 a
  +18 dB, solo hacia arriba, aplicado según el margen
  real de la salida, y sube el volumen general de la
  canción, no solo los bajos.
- **Ecualizador:** bandas ±15 dB, graves y agudos con
  cuerpo en ruta selectiva propia para no tapar ni
  distorsionar la voz, limitador que solo frena los
  picos sin bajar el volumen de la canción, reducción
  del limitador visible en vivo, y salida hi-res
  pedida a la tasa exacta de la fuente cuando pasa de
  48 kHz y Android concede la ruta directa (sin
  prometer bit-perfect: HAL/Bluetooth pueden
  remuestrear o codificar después).
- **Reproductor pulido:** letra fluida palabra por
  palabra, mini-reproductor con portada, tiempos y
  progreso, estadísticas más claras, tema con varios
  colores dominantes de la carátula (blanco y negro
  cuentan, sin correr tonos), fade al deslizar para
  cambiar de canción, fundido suave al pausar y
  reanudar, widget con portada y progreso, cola con
  arrastre y quitar fácil, botones de play y
  ecualizador legibles sobre cualquier carátula,
  «Salida: estándar/Hi-res» sobre el dispositivo y
  carátulas con respaldo (MediaStore, incrustada o
  portada de la carpeta) cuando no cargan.
- **Correcciones:** aleatorio inteligente que ya no se
  atora al avanzar, foco de audio único para que una
  notificación (p. ej. WhatsApp) no trabe la música ni
  haga parpadear play/pausa, arranque en frío rápido
  con Inicio inmediato, la canción se conserva al
  volver del segundo plano, y al salir de una carpeta
  o ventana la lista se ve desde el principio.
- **Audio:** en la categoría Audio los nombres van sin
  extensión y, en FLAC/MP3, la descripción bajo el
  nombre es tipo · kHz · duración (p. ej. «FLAC ·
  192 kHz · 3:14»). Fuera el icono de play sobrante
  de los Accesos en Inicio.

Pruebas: Rust 94/94 y Kotlin 577/577, humo de
reproducción incluido.

**v1.1.3: paquete seguro de la auditoría.** Sin
cambios visibles ni permisos nuevos: el índice de
búsqueda se guarda en disco (carpeta privada de la
app, comprimido) para que buscar en todo el teléfono,
Recientes y Archivos grandes respondan al instante al
reabrir la app, sin re-escanear decenas de miles de
archivos; detrás corre igual el escaneo que reconcilia
lo nuevo o borrado, y un índice de más de 7 días, con
fecha futura o corrupto se descarta solo. Invalidar a
medio escaneo ya no se pierde. Limpieza: fuera el
`libsevenz_rust2.so` huérfano de la fuente y
`Cargo.toml` ya dice GPL-3.0-only y versión 1.1.3.
Regla de arquitectura: MainActivity se frena, lo nuevo
va a su zona (esta vez, `SearchIndex.kt`). Sin
compresión de APK ni ofuscación. Pruebas: Rust 78/78
y Kotlin 454/454, humo de reproducción completo.

**v1.1.2: listas de música como página y portadas en
miniatura.** De las capturas de Kevin: fuera el icono
de play que sobraba en Artistas, Álbumes y Listas;
crear y renombrar listas ya no usa el diálogo gris,
sino la hoja inferior estilo promo de la app (nombre
sugerido seleccionado y validación sin cerrar); tocar
una lista —o un artista/álbum— la abre como página con
todas sus canciones y botón «Reproducir todo», y el
menú de la lista (reproducir, abrir, renombrar, borrar)
sale al mantenerla presionada. Las canciones salen con
su portada en miniatura a la izquierda si traen
carátula —en la lista abierta, Favoritas, Más
escuchadas, Historial, artista/álbum y la cola— y con
el icono de nota de Pluma si no; las listas y los
artistas/álbumes llevan la portada de su primera
canción. Sin permisos nuevos. Pruebas: Rust 78/78 y
Kotlin 446/446, humo de reproducción completo.

**v1.1.1: correcciones de v1.1.0 y botón + en el
reproductor.** De los videos de Kevin: nombres ya no se
enciman con tamaño/fecha; la burbuja de fecha de la barra
lateral cabe en pantalla y se lee; la barra ya no tapa los
tres puntos; miniaturas visibles primero al desplazar
(cola LIFO acotada); pestañas de Música en orden fijo sin
que el menú se regrese y Música abre en Listas; sin icono
de play en Estadísticas; metadatos tipo código/unknown se
muestran como desconocido o se rescatan de la carpeta, sin
mega-grupos; historial sin repetidas seguidas; «Ahora» ya
no se encima en la cola. Nuevo: corazón sustituido por
botón + (parejo con el de letra, igual que el de cola;
fila de reproducción intacta) con menú flotante de solo
dos opciones —añadir a favoritos y añadir a lista de
reproducción—, segundo menú con las listas y crear lista
ahí mismo con nombre sugerido seleccionado y la canción
añadida. Sin permisos nuevos. Pruebas: Rust 78/78 y
Kotlin 441/441, humo de reproducción completo.

**v1.1.0: el reproductor como app aparte y navegación
nueva.** Biblioteca de música propia (listas de
reproducción, favoritas con corazón, más escuchadas,
historial, navegar por artista y álbum y estadísticas),
cola que se reordena arrastrando y se guarda al cerrar
la app para continuar donde iba, deslizar la carátula
para cambiar de canción, temas de color según la
carátula, aleatorio inteligente que no repite artista
seguido, fundido suave al pausar/reanudar, reproducción
sin pausa entre canciones con el crossfade en 0
(gapless), widget en la pantalla de inicio y Android
Auto. Sin temporizador para dormir y sin ecualizador
por salida (decisión de Kevin). Además: bloquear
carpetas con huella (permiso nuevo USE_BIOMETRIC),
doble panel en tablet/pantalla ancha, accesos rápidos a
carpetas en la pantalla de inicio y barra lateral de
desplazamiento rápido en listas, con burbuja de fecha
en fotos y videos. Pruebas: Rust 78/78 y Kotlin
388/388, humo de reproducción completo.

**v1.0.7: hotfix de cierre al restaurar posición.**
Diagnóstico real de Kevin en v1.0.6: si la lista quedaba
vacía o encogía justo al restaurar el ancla de scroll,
la app cerraba (getItemId sobre lista vacía). Guarda en
la restauración y en los adaptadores, con prueba de
regresión. Además, cada diagnóstico se guarda también en la
carpeta «Pluma Files Diagnostics» de la raíz del
teléfono (se crea al generar el primer txt), con
fecha/hora y sin sobrescribir. Sin permisos nuevos.

**v1.0.6: inglés, EPUB, ZIP con contraseña, etiquetas
y renombrado en lote.** Cinco mejoras pedidas por Kevin:
(1) la app completa en inglés, con selector
Español/English en Inicio que se guarda para la próxima
apertura (859 textos traducidos); (2) lector EPUB propio
(motor Rust) con capítulos y tamaño de letra ajustable;
(3) «Comprimir en ZIP» puede cifrar con contraseña
AES-256; (4) etiquetas de colores para archivos y
carpetas, con filtro por color en Inicio y guardadas en
el respaldo; (5) renombrado en lote con patrón y
numeración («Foto {n}» → «Foto 1», «Foto 2»…). Sin
permisos nuevos. Pruebas: Rust 78/78 y Kotlin 359/359,
humo de reproducción completo.

**v1.0.5: «Álbumes» ya no se duplica.** En Imágenes y
Videos, con un álbum abierto salían dos pastillas
«Álbumes»; queda una sola, que regresa a la cuadrícula
al tocarla. Sin permisos nuevos. Pruebas: Rust 74/74 y
Kotlin 314/314.

**v1.0.4: hojas sin brinco y swipe de video invertido.**
Corrección de Kevin sobre v1.0.3: al bajar las hojas
lentamente con swipe down brincaban; ahora siguen el
dedo 1:1 sin saltos (coordenadas de pantalla y umbral
de arrastre descontado). En video se invierte el swipe:
izquierda = video siguiente, derecha = anterior. Sin
permisos nuevos. Pruebas: Rust 74/74 y Kotlin 314/314,
humo de reproducción completo.

**v1.0.3: hojas que se bajan con swipe down.** Pedido de
Kevin: menú de archivo, «Ordenar por», Tema, «Comprimir
en ZIP», cola de reproducción y demás hojas promo se
arrastran hacia abajo siguiendo el dedo y se cierran al
bajar un cuarto de su alto (con tope en hojas altas) o
con un arrastre rápido; si no bajan suficiente, regresan
animadas. No roba el scroll interno cuando la lista aún
puede subir, ni toques en botones, opciones o el campo
de nombre. En video, swipe a la izquierda = video
anterior y a la derecha = siguiente (dirección corregida
por Kevin), con indicador breve del nombre; no rompe el
doble toque ±10 s, el borde 2× ni el toque de controles.
Sin permisos nuevos. Pruebas: Rust 74/74 y
Kotlin 313/313, humo de reproducción completo.

**v1.0.2: menús con estilo promo.** Menú de archivo como
hoja inferior redondeada azul marino con miniatura,
nombre y tamaño, iconos turquesa en círculo y Borrar en
rojo suave al final; «Ordenar por» y Tema como tarjetas
con icono, elegida con borde turquesa y check;
«Comprimir en ZIP» como hoja con icono ZIP, campo
redondeado, destino en fila con Cambiar, Cancelar
discreto y Comprimir degradado. Tema claro/oscuro y
accesibilidad. Sin cambios de funciones ni permisos
nuevos. Pruebas: Rust 74/74 y Kotlin 306/306.

**v1.0.1: doble toque ±10 s en video.** Ajuste de
Kevin: regresa el doble toque a izquierda/derecha del
video para retroceder/adelantar 10 s, con indicador
breve «-10 s»/«+10 s» y sin botones ±10. Se conserva
mantener el borde para 2×, los controles transparentes
y el toque corto para mostrar/ocultar; el doble toque
no dispara el 2× ni los controles. Pruebas: Rust
74/74 y Kotlin 304/304, humo de reproducción completo.
Sin permisos nuevos.

**v1.0.0 (lanzamiento): código abierto GPL-3.0.**
Primera versión estable de Pluma Files, probada en uso
real: explorador completo, comprimidos ZIP/RAR/7z con
contraseña, música FLAC con ecualizador DSP en Rust,
crossfade y letra sincronizada, video MKV con controles
transparentes y 2× por borde, lectores de texto/código,
PDF y Office (Word, Excel con tablas modeladas y
PowerPoint), visor/editor de imágenes, duplicados y
mapa de espacio, en unos 4.5 MB, sin anuncios, sin
cuentas y sin internet. El código se publica abierto
bajo GPL-3.0 con el aviso de UnRAR (solo lectura y
extracción de RAR, nunca creación). Sin cambios de
funciones frente a v0.3.42: revisión final completa con
pruebas Rust y Kotlin, humo de reproducción y APK
verificado. Sin permisos nuevos.

**v0.3.42: controles de video como los de música
y transparentes.** Ajustes de Kevin: fuera el doble toque
−10 s/+10 s y los botones −10s/+10s del reproductor de
video. Quedan anterior y siguiente dibujados (icono 34)
a los lados del play/pausa circular degradado grande
(82 dp, icono 38), misma estética e iconos vectoriales
del reproductor de música. Sin panel ni cuadro de fondo:
los controles flotan sobre el video, con solo un
degradado sutil abajo y sombras de texto para
legibilidad sobre video claro; audio y subtítulos sin
pastilla. Se conserva mantener el borde para 2×,
progreso, pantalla completa y pistas de
audio/subtítulos. Pruebas: Rust 74/74 y Kotlin 302/302,
humo de reproducción completo. Sin permisos nuevos.

**v0.3.41: vistas Office fijas + video x2 por
borde.** Ajustes de Kevin: PowerPoint solo vista de
lectura, Excel vista de impresión predeterminada y fija,
Word igual que ya estaba; sin botones Lectura/Impresión
en ninguno. Las tablas modeladas de Excel (estilo de
tabla) ahora se pintan tal cual en lo posible: el parser
Rust lee tableStyleInfo y aplica encabezado con su color,
bandas y bordes al rango, sin pisar rellenos/colores
directos de celda; rellenos, bordes, combinadas y anchos
ya se respetaban. En video fuera el botón/pastilla de
velocidad: tocar y mantener el borde izquierdo o derecho
acelera a 2× con indicador «2×» mientras el dedo esté y
al soltar regresa a velocidad normal; el toque corto en
el borde sigue siendo toque normal y el doble toque
±10 s no se rompe. Pruebas: Rust 74/74 (nueva de tabla
modelada) y Kotlin 302/302 (vista fija por tipo y reglas
del x2 por borde), humo de reproducción completo.
Sin permisos nuevos.

**v0.3.40: actualización por zonas en listas
+ salida de audio.** Punto 1 de la auditoría con
Antigravity, primera zona (solo listas): diff propio
sin librerías por identidad (ruta/clave de álbum) y
contenido visible. Sin cambios no se toca la vista
(antes cada reconciliación repintaba y recargaba
miniaturas); solo contenido se rellenan las filas
visibles afectadas sin notify, conservando scroll,
selección, foco de búsqueda y teclado; estructural
(entra/sale/se mueve) avisa como siempre con el ancla
por ruta de v0.3.2. Adaptadores con ids estables por
ruta en vez de por índice. Aplica en categorías,
carpetas, álbumes, pestañas, Recientes, Grandes,
Favoritos, Papelera, comprimidos y resultados de
búsqueda. Además, pedido de Kevin: bajo el botón
Ecualizador, indicador de salida de audio con icono
dibujado y texto claro (Bluetooth con su nombre si
Android lo da, audífonos con cable/USB, altavoz del
teléfono), actualizado en vivo al conectar o
desconectar, sin permisos nuevos; si el nombre
Bluetooth exigiera permiso, muestra solo «Bluetooth».
Pruebas de diff/identidad (incluida lista de 30,457)
y de reglas de salida. Pruebas: Rust 73/73 y
Kotlin 299/299, humo de reproducción completo.
Sin permisos nuevos.

**v0.3.39: limitador lookahead sin multibanda.**
Corrección de fondo aprobada por Kevin tras el análisis
externo que trajo: fuera la compresión multibanda
Linkwitz-Riley de v0.3.28–0.3.38, donde la energía de
los medios decidía la ganancia de graves/agudos y la
música masterizada perdía dinámica, cuerpo y
separación. Ahora una sola ganancia enlazada estéreo
con anticipación (lookahead ~1.5 ms): la señal se
retrasa en un anillo y la ganancia baja suave antes de
que el pico salga, solo ante picos que saturarían.
Sin picos, ganancia 1 exacta: en plano, EQ encendido
es idéntico a apagado en forma de onda (solo el
retardo). Sin normalización ni compensación general.
Los preajustes suaves de v0.3.38 se quedan: restaurar
los refuerzos viejos volvería a pedir reducción de
ganancia constante sobre señal caliente (Rock ya sube
el RMS ~+4 dB); su carácter se conserva y el espectro
cambia claro frente a plano, probado. Además, tocar
un preajuste enciende el EQ (Kevin reportó en v0.3.38
que se activaba pero no se escuchaba el efecto; con el
EQ apagado el preajuste no sonaba) y hay prueba de
aplicar en vivo encendiendo/apagando a mitad de
canción sin que la mezcla quede pegada en bypass.
Física honesta: refuerzo extremo de graves sobre
señal caliente baja la ganancia total ante picos y
los medios bajan con ella; es el precio de no
deformar el tono por bandas ni saturar. Pruebas:
Rust 73/73 y Kotlin 289/289, humo de reproducción
completo. Sin permisos nuevos.

**v0.3.35: volumen completo restaurado.**
Kevin notó las canciones más bajas desde la versión
anterior y preguntó por un normalizador: no había
(solo limitador) y decidió que nada de normalizador.
Causas corregidas: (1) el duck de otra app (volumen a
0.25) podía quedarse pegado —al pausar se abandona el
foco manual y el aviso de foco recuperado que lo
restauraba ya nunca llegaba, así que todo sonaba a un
cuarto de volumen—; ahora pausar, parar, perder el
foco, abrir cola nueva o reanudar sin foco manual
restaura 1.0 siempre, cancelar el empalme restaura el
volumen completo hubiera empalme o no, pausar a mitad
de empalme lo cancela y deja la actual a 1.0, y al
terminar el empalme la que entra queda en 1.0, nunca
con el volumen parcial (reglas puras `VolumeRules` en
el humo de reproducción); (2) el limitador por bandas
recortaba graves/agudos con techo 0.75 en casi toda
canción masterizada, bajando el volumen percibido
desde v0.3.28: techos en 0.92, el techo blando final
protege igual y la voz sigue intacta. Prueba Rust RMS:
en plano con limitador no se pierde volumen frente al
bypass. Pruebas: Rust 68/68 y Kotlin 284/284, humo de
reproducción completo. Sin permisos nuevos.

**v0.3.34: paquete seguro de la auditoría con
Antigravity.** Tres puntos: (7) aviso de espacio libre
antes de extraer ZIP/RAR/7z y de copiar/mover lotes
grandes —se comprueba el destino con StatFs contra el
tamaño total estimado (extraer: suma sin comprimir del
listado; copiar/mover: total recursivo con tope) y si
no cabe sale diálogo en español con las cifras y cuánto
falta, sin empezar a medias; mover dentro del mismo
volumen es renombrar y no pide espacio; comprimir
también avisa con estimación por arriba y deja intentar
de todos modos porque el ZIP suele encoger—; (16)
barrido de temporales huérfanos al arrancar: solo el
cacheDir propio, entradas de primer nivel con más de un
día, nunca la caché de portadas vigente ni archivos de
Kevin, en segundo plano; (12) cifras del diagnóstico
más legibles para compartir (miles con separador y
segundos junto a los ms), listas para medir arranque,
escaneo y memoria reales del Motorola. Reglas puras
`SpaceRules` y `TempSweepRules` probadas en JVM.
Pruebas: Rust 67/67 y Kotlin 279/279. Sin permisos
nuevos.

**v0.3.33: coordinador de reproducción.** Punto 1 de la
auditoría con Gemini y skills, sin cambio visible. El
motor salió de `Music.kt` (2,698 líneas) a
`PlaybackCoordinator.kt` (pieza sin pantalla: cola,
orden aleatorio, crossfade, foco de audio y reintentos,
movido tal cual); `Music.kt` queda con la pantalla y el
servicio, que solo pintan y ejecutan. Decisiones puras
nuevas en `PlaybackModel.kt` (`PlaybackCoordinatorRules`:
tick del empalme, dueño del foco, acción ante error y
relevo del crossfade), cableadas en el coordinador y
probadas en JVM. Comportamiento idéntico a v0.3.32:
apertura con un solo reproductor, orden aleatorio solo
tras cargar con guarda `shuffleOrderFits`, reserva
fresco sin foco propio ni procesador EQ compartido,
siguiente preparada en silencio y, si el empalme falla,
la música sigue. Humo de reproducción de v0.3.32
completo antes de entregar. Pruebas: Rust 67/67 y
Kotlin 271/271. Sin permisos nuevos.

**v0.3.32: paquete seguro de la auditoría con Gemini y
skills.** Kevin eligió aplicar el paquete seguro
(puntos 2 + 11 + 12 + 16), sin cambio visible salvo
rendimiento. (2) Búsqueda en sitio a su zona
`SearchScreens.kt` (378 líneas, funciones de extensión,
movido tal cual): MainActivity 1,861 → 1,565 líneas.
(11) Escaneo perezoso con reglas puras `ScanPolicy`:
el índice Rust ya no se construye al abrir; solo al
buscar en todo el teléfono (al terminar, la búsqueda se
relanza sola sin cerrar el teclado), entrar a
Recientes/Grandes o arrastrar para actualizar
(force). Conteos y categorías siguen de MediaStore,
auto-actualización intacta, y una vez pedido el índice
se mantiene al día como siempre; copiar/mover/borrar
sin índice en uso ya no dispara escaneo completo.
(12) Medición ligera en el txt de diagnóstico
compartible (`PlumaPerf`): arranque en frío hasta el
primer pintado, tiempo/tamaño del primer escaneo y
heap, una entrada por proceso, sin aviso pendiente ni
rutas. Medido aquí con índice sintético JVM (no es el
Motorola): 30,457 elementos ≈ 5.4 MB heap, 45,678 ≈
8.3 MB, 100,000 ≈ 18.0 MB. (16) Humo de reproducción:
bloque verificable en `run-kotlin-tests.sh` y regla en
README para toda entrega que toque Music.kt (apertura
cola 247/1,119, orden aleatorio tras cargar, empalme,
reintento único, procesador EQ contrario). Pruebas:
Rust 67/67 y Kotlin 262/262 (14 de escaneo perezoso, 4
de medición, 5 de humo). Sin permisos nuevos.

# Pluma Files — v0.3.31

**v0.3.31: letra sin líneas codificadas.** Kevin confirmó
que la música ya suena («Ándale ahora sí») y mandó captura
de «EoO» (Bad Bunny): la letra sincronizada alternaba la
línea cantada en español con su traducción codificada en
Base64 (`SSBsaWtl...=`, `V2UncmUg...`). El parser detecta
la línea Base64 completa (token largo sin espacios,
alfabeto y relleno válidos, decodifica a UTF-8 imprimible
con letras; sin dígito/relleno/símbolo se trata como
palabra legítima) y nunca muestra la cadena codificada:
con letra limpia presente se descarta como traducción
alternada; si toda la letra viene codificada, se muestra
decodificada. Aplica en `.lrc`, incrustada y SYLT, con o
sin tiempo de línea. Pruebas: Rust 67/67 y Kotlin 239/239
(4 regresiones con los ejemplos de la captura, solo
Base64 decodificado y palabra legítima conservada). Además, Kevin reportó que
las canciones se paran cuando debería entrar la otra con
el crossfade: el reproductor que salía quedaba de reserva
con manejo de foco propio; en el siguiente empalme pedía
el foco, se lo quitaba al foco manual que cubre al que
suena y el oyente pausaba ambos. Ahora el que sale se
suelta al terminar el empalme, el de reserva nace fresco
sin foco propio y con el procesador EQ contrario al del
que suena (nunca el mismo en dos reproductores), la
siguiente se prepara en silencio ~8 s antes para entrar
sin pausa de buffer, y si el de reserva falla se suelta,
el crossfade se apaga en la sesión y la actual sigue
hasta pasar a la siguiente sin pararse. Sin permisos
nuevos.

# Pluma Files — v0.3.30

**v0.3.30: causa raíz del silencio.** Kevin reportó que
v0.3.29 seguía sin reproducir ninguna canción, mismo
aviso en la lista. Diff completo v0.3.27→v0.3.28→v0.3.29
y bytecode de Media3 1.8.0: `ExoPlayerImpl.setShuffleOrder`
comprueba `shuffleOrder.length == mediaSourceHolderSnapshots.size()`
con `Assertions.checkArgument`. La apertura llamaba
`setShuffleOrder(247)` antes de `setMediaItems`, con 0
items cargados: `IllegalArgumentException` síncrona en
`playQueue`, atrapada por el aviso genérico de la lista.
El reintento de v0.3.29 solo escucha `PlaybackException`
asíncrono, así que nunca se disparaba. El mismo orden
invertido estaba en el reproductor de reserva y en el
reintento. Arreglo: apertura idéntica a v0.3.27 (un
reproductor, foco vía ExoPlayer, sin foco manual al
abrir ni al reanudar salvo que suene el reproductor que
nació sin foco tras un empalme); orden aleatorio tras
cargar items y protegido, si falla se apaga el crossfade
en la sesión y la canción suena; tick del crossfade
blindado con diagnóstico. Crossfade solo nace con la
actual ya sonando. Sin permisos nuevos. Compartir diagnóstico adjunta el
archivo pluma-diagnostico.txt como adjunto (sin
EXTRA_TEXT, que hacía que WhatsApp ignorara el archivo).
Pruebas: Rust 67/67 y Kotlin 233/233.

# Pluma Files — v0.3.29

**v0.3.29: la música vuelve a sonar.** Kevin reportó que
en v0.3.28 ninguna canción o audio se podía reproducir.
Causa: la apertura cargaba los dos reproductores del
crossfade y el foco de audio manual decidía si la
canción arrancaba; esa ruta nueva bloqueaba la pedida.
Arreglo de raíz con red de seguridad: abrir vuelve a un
solo reproductor con su foco vía ExoPlayer (ruta probada
de v0.3.27); el de reserva se crea y se carga recién al
empalmar, ya sonando la actual, todo protegido: si
falla, el crossfade se apaga en la sesión y la actual
sigue con su cola completa. Si la ruta con crossfade
falla al reproducir, reintento automático una sola vez
con un reproductor y sin empalme antes de avisar; el
aviso final dice la causa en español con código de
Media3 y queda en el diagnóstico compartible sin rutas
personales. Mover el ajuste de crossfade lo rearma.
Pruebas: Rust 67/67 y Kotlin 226/226 (6 nuevas de la
red de seguridad). Sin permisos nuevos.

# Pluma Files — Historial completo

Historial de versiones y notas largas de cada entrega.
El README corto con lo vigente está en `README.md`.
Desde v0.3.18 este archivo guarda todo lo anterior tal cual
se entregó (punto 10 de la auditoría).

---

# Pluma Files — v0.3.28

**v0.3.28 (nuevo): graves sin bajar el volumen, letra
sin marcas y crossfade.** Causa raíz del volumen que
bajaba al subir graves: el limitador de banda ancha
agachaba todo con su envolvente cuando los graves
empujaban los picos (medios a -5.5 dB medidos con música
sintética). Limitador nuevo por bandas con cruces
Linkwitz-Riley de 4º orden (graves <160 Hz, medios,
agudos >3.5 kHz): solo graves y agudos tienen ganancia
de limitación, los medios pasan intactos con
compensación acotada solo cuando hay refuerzo, techo
blando final con codo en 0.97 y sin compensación
automática que baje el volumen general. Prueba RMS nueva:
graves 0→100% y bandas bajas +12 no bajan el RMS total
ni agachan los medios más de ~1 dB y sí refuerzan 55 Hz;
agudos igual en 6 kHz. Botón de lírica de 56 a 46 dp.
Limpieza general de marcas en la letra: `[bg: Ooh]`,
`background:`/`coro:`, cualquier prefijo técnico entre
corchetes con dos puntos, tiempos `[mm:ss]` pegados,
`v1:`/`v2:`, metadatos `[ti:]`/`[ar:]`/`[by:]`,
romanización `[x-...]` y HTML/XML con entidades; quedan
el texto cantado y secciones legibles como `[Coro]`.
Crossfade tipo Poweramp: 0 (apagado) a 10 s, 3 s por
defecto, ajuste en la pantalla del ecualizador,
persistido y en el respaldo exportable. Dos
reproductores ExoPlayer se turnan con volúmenes de
potencia constante (coseno/seno), cada uno con su
procesador de ecualizador Rust y el mismo orden
aleatorio; respeta aleatorio, bucle de una/toda,
segundo plano, mini-reproductor, letra y MediaSession,
y el salto manual va directo. Foco de audio manual, uno
solo para los dos reproductores, con pausa/duck como
antes. Pruebas: Rust 67/67 y Kotlin 220/220.

---

# Pluma Files — v0.3.17

Primer MVP real del explorador de archivos **Pluma Files**: lo de la
maqueta aprobada, funcionando con tus archivos de verdad.
Motor en **Rust** (listar, escanear, copiar, mover, papelera) y pantalla
en **Kotlin**.

Eslogan: *«Navega, ligero como una pluma»*

## Qué trae esta versión

**v0.3.38: preajustes y barra de Graves sin
aplanar.** Kevin oía que al activar el EQ con
preajustes se aplanaba todo y que la barra de Graves
no aumentaba los bajos, los aplanaba. Dos causas:
(1) la ganancia de suma del limitador (v0.3.37)
frenaba graves/agudos de forma sostenida con
envolvente de 150 ms, comprimiendo la dinámica
aunque no hubiera pico real; (2) los preajustes
apilaban refuerzos de bandas anchas (Graves+ subía
el RMS +11 dB sobre señal caliente) y el limitador
tenía que aplastar el resto. Arreglo sin
normalizador y sin bajar el volumen: limitador
transparente (techos de banda 0.95/0.96 solo en
picos reales, ataque suavizado de ~0.25 ms en vez
de instantáneo, liberación de 90 ms y recorte de
suma solo en el instante exacto en que la señal
pasaría de 0.99, sin memoria), preajustes con
refuerzos más suaves conservando su carácter (el
guardado viejo migra solo a la versión nueva;
Personalizado y ajustes tocados a mano no se tocan).
Pruebas nuevas: dinámica y factor de cresta por
preajuste con señal caliente y envolvente musical
(≥80% de la dinámica del bypass, ≥70% en los
extremos de graves, pico ≤0 dBFS, sin recorte y RMS
sin bajar) y barra Graves/Agudos 0→50→100% con
energía de banda clara y progresiva sin desplomar
la cresta. Pruebas: Rust 72/72 y Kotlin 289/289,
humo de reproducción completo. Sin permisos nuevos.

**v0.3.37: bajos sin saturar con el EQ encendido.**
Kevin reportó bajos saturados con el ecualizador
activado, aun con graves en 0. Causa: el ataque de
1 ms del limitador por bandas dejaba pasar las
crestas de graves y caían en el techo blando de
0.99, que las aplastaba; la compensación de medios
(+3.8 dB) empujaba la suma contra ese techo; y en
plano la recombinación de cruces creaba crestas
nuevas. Arreglo sin bajar el volumen general ni
normalizador: ataque instantáneo en la banda de
graves/agudos con liberación musical, techo de
graves 0.89 y agudos 0.92 solo en picos, sin
compensación de medios, techo blando con rodilla
0.97 más ancha, y en plano/solo cortes el limitador
por bandas no toca la señal (transparente). Prueba
nueva de distorsión: graves reforzados con señal
caliente, pico ≤0 dBFS y armónicos de recorte muy
por debajo del fundamental; en plano, salida igual
a la entrada. Pruebas: Rust 70/70 y Kotlin
287/287, humo de reproducción completo. Sin
permisos nuevos.

**v0.3.36: EQ encendido ya no suena más bajo.**
Kevin confirmó en v0.3.35: con el ecualizador apagado
suena fuerte, encendido suena bajo. Auditoría de
ganancia etapa por etapa: preamp 0 dB = x1, bandas y
tono en 0 = identidad, ancho 100 y balance 0 =
identidad, cruces del limitador recombinan planos
(±0.02 dB) y la conversión 16 bits es simétrica. La
pérdida real era la compensación automática de los
preajustes: Rock/Pop/Jazz y demás traían preamp
-2/-3 dB guardado, así que todo sonaba más bajo que
en bypass. Ahora ningún preajuste baja el preamp
(todos en 0, reforzar refuerza) y el ajuste guardado
de un preajuste viejo migra solo a 0; Personalizado
no se toca. Además el limitador por bandas sube sus
techos de 0.92 a 0.99 y el techo blando final de 0.97
a 0.99: solo actúa en picos reales cerca de 0 dBFS.
Regla con prueba obligatoria: EQ encendido en plano
suena igual que apagado (RMS a menos de ~0.1 dB del
bypass, señal caliente) y con refuerzos no baja el
volumen percibido. Sin normalizador, como pidió
Kevin. Pruebas: Rust 68/68 y Kotlin 287/287, humo de
reproducción completo. Sin permisos nuevos.

**v0.3.17 (nuevo): PowerPoint ya no sale en blanco y hojas
horizontales completas.** La diapositiva de prueba salía
como hoja blanca con la imagen diminuta en la esquina: sus
formas no traen posición propia (la heredan del diseño) y
quedaban en 0×0. Ahora Pluma hereda la geometría de los
marcadores del diseño (slideLayout) y, si el archivo no trae
posiciones, acomoda título arriba, cuerpo debajo e imagen a
la derecha, todo dentro del lienzo; el texto se lee también
sobre fondos oscuros. En **Word**, la vista de impresión es
predeterminada y fija: ya no hay botones Lectura/Impresión
(Excel y PowerPoint conservan su alternancia). Las hojas
verticales y horizontales se ajustan completas al espacio
disponible, centradas y sin recorte en ningún borde,
respetando su proporción; un documento que mezcla secciones
verticales y horizontales muestra cada hoja con la suya, y
la orientación declarada manda aunque el archivo traiga el
ancho/alto sin intercambiar. El zoom de pellizco sigue para
acercar. Excel apaisado y diapositiva 16:9 también caben
completos. Pruebas: Rust 55/55 (nuevas: PowerPoint sin
posiciones y Word horizontal con secciones mezcladas) y
Kotlin 151/151 (ajuste de hoja completa). Sin permisos
nuevos.

En el teléfono: instala encima sin desinstalar, abre el
PowerPoint de prueba y las 3 diapositivas deben verse con
título, texto e imagen; abre tu Word horizontal y la hoja
completa debe caber en pantalla, pellizca para acercar.

**v0.3.16: vista de impresión Office y cero
emoticones como iconos.** El lector Office ahora alterna
entre **Lectura** (tarjetas cómodas, A−/A+) e **Impresión**
(la hoja como es), recuerda la elección por tipo de archivo
y abre en Impresión por defecto. Impresión es solo lectura,
con la hoja siempre en papel claro sobre fondo neutro y
**zoom de pellizco en los tres formatos**: pellizcar de 1×
a 4× anclado a los dedos, arrastrar para recorrer y doble
toque para alternar 1×/2.5×, sin perder la página, hoja o
diapositiva actual. **Word:** tamaño de página y márgenes
del documento, alineación izquierda/centro/derecha/
justificado, tamaños y colores de fuente, títulos, listas,
tablas con anchos de columna, celdas combinadas y relleno,
imágenes en su tamaño y saltos de página como hojas
separadas con número al pie. **Excel:** la hoja como página
vertical o apaisada según su configuración y tamaño de
papel, anchos de columna y altos de fila del archivo,
celdas combinadas, alineación, negritas, tamaños, colores,
rellenos y bordes de los estilos, área de impresión si está
definida y sin las letras/números de la rejilla de la app;
si la hoja es más ancha que la página se encoge uniforme,
sin deformarse. **PowerPoint:** una diapositiva por
pantalla a su proporción real (16:9 o 4:3), con fondo y
formas, textos e imágenes en las posiciones y tamaños del
archivo, y Anterior/Siguiente fuera del zoom. La búsqueda
con resaltado sigue funcionando en ambas vistas y salta a
la coincidencia dentro del zoom; compartir y «Abrir con
otra app» igual que antes. Es una aproximación fiel con el
parser propio en Rust extendido (estilos, sección, rejilla
de tabla, estilos Excel, formas de diapositiva), no el
motor de Microsoft Office: no promete pixel-perfect y
gráficos/formas complejas pueden verse simplificados.
Además, **auditoría completa de emoticones** pedida por
Kevin: ningún icono de acción de la app es ya un emoticón.
Categorías, accesos, encabezados, lupa de búsqueda,
álbumes, favoritos, selección, menús, papelera, duplicados,
mapa de espacio, reproductores de música y video, editor,
galería, lectores de texto/PDF y Office, diálogos y avisos
usan iconos dibujados propios (PromoIconView, con 27 iconos
nuevos: lupa, carpeta, película, documento, descarga,
paquete, reloj, copiar, mapa, teléfono, sol, luna,
cuadrícula, ordenar, más, actualizar, palomita, candado,
audífonos, subtítulos, pantalla completa, archivo, tabla,
presentación, álbum, aviso y flechas) o texto claro, con la
misma accesibilidad en español y áreas táctiles de 48dp.
Fueron unos 160 sitios en 10 archivos. Pruebas Rust de
maquetación nuevas (página/márgenes/alineación/salto,
combinadas/anchos/estilos/área de impresión y diapositiva
16:9/posiciones/fondo: 53/53 en total) y Kotlin de zoom,
paginación y columnas (147/147). Sin permisos nuevos. La
APK pasa de 4,771,883 a 4,878,379 bytes (+106,496, unos
104 KB).

En el teléfono: instala encima sin desinstalar, abre tu
Word real y debe verse como hoja impresa; pellizca para
acercar y toca dos veces para ampliar. Prueba también el
Excel y el PowerPoint de prueba, y alterna a Lectura para
comparar. De paso revisa Inicio, categorías y
reproductores: ya no hay emoticones como iconos.

**v0.3.15: lector Office propio ligero.**
Word, Excel y PowerPoint modernos (.docx, .xlsx, .pptx) se
abren dentro de Pluma, solo lectura, con parser propio en
Rust: esos formatos son ZIP + XML, así que se reutiliza el
motor de comprimidos que ya traía la app y un lector XML
mínimo propio, sin Apache POI ni librerías pesadas (que
habrían sumado varios MB). Tocar el archivo en carpetas,
Documentos, búsqueda o Recientes abre el lector; el menú ⋮
trae «Leer aquí» y «Abrir con otra app», y dentro hay
compartir, búsqueda con resaltado y conteo, y A−/A+.
**Word:** títulos por nivel, negritas, itálicas,
subrayado, listas con viñetas, tablas con desplazamiento
lateral e imágenes incrustadas. **Excel:** pestañas por
hoja, rejilla con letras de columna y números de fila,
primera fila destacada, anchos de columna del archivo,
valores de texto, número, fecha, moneda y porcentaje
básicos; las fórmulas muestran el valor guardado en el
archivo (no se recalculan). **PowerPoint:** diapositivas
en orden como tarjetas con título, texto e imágenes, y
botones Anterior/Siguiente. Tema claro/oscuro estilo
promo y accesibilidad en español. Seguridad: límites de
tamaño y descompresión contra zip bombs, rutas internas
validadas para que ninguna parte salga del paquete ni a la
red, y sin internet. Archivos protegidos con contraseña o
dañados avisan claro en español con salida a otra app; los
formatos viejos .doc/.xls/.ppt todavía no se leen aquí y
avisan «formato antiguo, abre con otra app». No es
Microsoft Office: la maquetación exacta (columnas,
encabezados, formas, gráficos) no se reproduce; se lee el
contenido. Pruebas Rust nuevas del parser (8: Word, Excel,
PowerPoint, formato antiguo/protegido, dañado, zip bomb,
rutas que intentan salir, entidades XML y bordes de
números Excel) y Kotlin de integración. Sin permisos
nuevos. La APK pasa de 4,595,755 a 4,771,883 bytes
(+176,128, unos 172 KB: dentro de la meta de 150–400 KB
que se estimó antes de programarlo).

En el teléfono: instala encima sin desinstalar y abre los
tres archivos de prueba que van junto a la APK
(`pluma-prueba-word.docx`, `pluma-prueba-excel.xlsx`,
`pluma-prueba-powerpoint.pptx`); luego prueba con un
documento tuyo real desde Documentos.

**v0.3.14: aviso falso de letra corregido.** En
la captura de Kevin en v0.3.13, Instant Crush mostraba la
letra limpia sobre la carátula traslúcida pero abajo salía
«Esta canción no trae letra». La causa era una carrera: al
abrir o cambiar de canción, Pluma buscaba la letra antes de
que ExoPlayer terminara de leer las etiquetas y ese «aún no
sé» se trataba como «no trae», disparando el aviso; cuando
la letra aparecía, el toast viejo seguía vivo encima. Ahora
hay tres estados —letra encontrada, etiquetas aún
pendientes y de verdad sin letra— y el aviso solo sale en
el último, una sola vez por canción, y se cancela en cuanto
la letra aparece o cambia la canción. Si la letra existe
pero la primera línea empieza después (Instant Crush entra
a los 26 s), no hay aviso: la primera línea se ve atenuada
y mientras se leen las etiquetas se muestra un «♪»
discreto. Con lírica activa al cambiar de canción no se
arrastra el aviso de la anterior ni se duplica. Pruebas
Kotlin de regresión con ese caso. Sin permisos nuevos.

En el teléfono: abre Instant Crush, pulsa el micrófono
desde el inicio y la letra debe salir sin el aviso de abajo.

**v0.3.13: volteo que regresa y letra por
palabra.** Dos arreglos tras las capturas de Kevin en
v0.3.12. **Volteo:** pulsar la carátula mostraba los datos,
pero pulsar de nuevo no regresaba: la cara de datos es un
panel desplazable (ScrollView) que se tragaba el toque para
desplazar y el clic del marco nunca llegaba. Ahora la cara
de datos recibe el toque igual que la carátula —toque
corto sin arrastrar voltea, arrastrar sigue desplazando
los datos—, igual sobre la letra (toque fuera de una línea
la apaga y vuelve a la carátula; tocar una línea sigue
saltando a ese tiempo), y el estado no se queda pegado si
la animación se interrumpe, si se enciende la letra a mitad
de volteo o si cambia la canción. **Letra mejorada:** los
FLAC de Kevin traen letra con marcas por palabra/sílaba
`<00:18.215>Ça <00:18.421>y …` y prefijos de voz `v1:` por
línea, y se mostraban crudos. El parser ahora reconoce las
marcas `<mm:ss.mmm>` dentro de la línea, las quita del
texto visible —las sílabas partidas se juntan:
`nou<v>el` se lee «nouvel»—, quita los prefijos
`v1:`/`v2:`, usa el primer tiempo como tiempo de línea y
resalta la palabra/sílaba que va sonando en blanco sobre
turquesa traslúcido, al ritmo dentro de la línea. Vale
para letra incrustada Vorbis/USLT, SYLT y archivo `.lrc`
junto a la canción, con o sin marca de línea entre
corchetes. Pruebas Kotlin nuevas con los ejemplos reales
de las capturas. Sin permisos nuevos.

En el teléfono: abre una canción, pulsa la carátula para
ver los datos y pulsa otra vez para regresar; con el botón
de micrófono la letra debe salir limpia, sin marcas ni
`v1:`, con la palabra actual resaltada.

**v0.3.12: solo la barra de progreso.** En la
captura de Kevin en v0.3.11 el diseño ya abría y las
pastillas ya no estaban, pero el pulgar en 0:00 seguía
cortado a la mitad en el borde izquierdo: el respiro de
v0.3.11 compensaba sacando la barra con márgenes negativos
hacia el padding del contenedor, y el padre la recortaba
justo en el inicio de la pista. Ahora arreglo directo:
padding horizontal real dentro de la barra (15 dp = radio
del pulgar 11 + anillo 3 + 1 de respiro, cuenta comprobada
en las pruebas Kotlin para densidades 1 a 3.5), sin
márgenes negativos, barra entera dentro de su contenedor
alineada con título y tiempos —los tiempos se alinean con
los extremos de la pista—, pulgar completo en 0% y 100%,
tramo turquesa desde el inicio y arrastre preciso a los
extremos. Igual en el reproductor de video, que comparte
la pieza. Sin funciones nuevas ni permisos nuevos.

Además, a pedido de Kevin en la misma versión, el
reproductor de música suma tres cosas. **Volteo de datos:**
pulsar la carátula la voltea (animación flip) y muestra
título, artista, álbum, año, género, pista, formato y
calidad (bits, kHz, kbps, canales), tamaño y duración desde
las etiquetas del archivo; pulsar de nuevo regresa a la
carátula y los datos que falten se omiten, sin inventar.
**Lírica:** botón circular con micrófono dibujado a la
derecha del título/artista/álbum; al pulsarlo la carátula
se oscurece traslúcida y la letra sale encima al ritmo de
la música, línea actual resaltada en turquesa y grande,
anterior/siguiente atenuadas, avance sincronizado y tocar
una línea salta a ese tiempo. Fuentes sin internet:
archivo `.lrc` junto a la canción con el mismo nombre,
letra incrustada sincronizada SYLT en MP3 y letra plana
incrustada (Vorbis `LYRICS` en FLAC/OGG, USLT en MP3, con
tiempos estilo LRC si los trae); sin tiempos se muestra
completa desplazable y si no hay letra avisa «Esta canción
no trae letra» y la carátula vuelve a normal. El botón
alterna encendido/apagado con estado accesible y al cambiar
de canción se actualizan datos y letra conservando el modo.
**Cola de reproducción:** botón de lista junto al bucle que
abre un panel inferior redondeado estilo promo con las
canciones en su orden, artista y duración leídos en segundo
plano, la que suena resaltada en turquesa y tocar una salta
a ella; con aleatorio activo el panel indica que el orden
de reproducción varía. Parser `.lrc`/SYLT y etiquetas en
Kotlin ligero (`SongLyrics.kt`) con pruebas, sin librerías
nuevas.

En el teléfono: abre una canción; en 0:00 el pulgar debe
verse entero, sin corte en el borde, y al final igual.
Pulsa la carátula para ver sus datos, el botón circular de
micrófono para la letra y el de lista junto al bucle para
la cola.

**v0.3.11: causa raíz del reproductor corregida
con el diagnóstico real de Kevin.** El txt compartido desde
v0.3.10 dio el error exacto: `NullPointerException` en
`PhoneWindow.getInsetsController`, sección «barras del
sistema», al construir `MusicActivity`. Se pedía
`window.insetsController` antes de `setContentView`, cuando
la ventana todavía no tenía decoración; en su Motorola eso
no devuelve null, truena. En v0.3.7 cerraba la app, en
v0.3.9 caía a modo simple y en v0.3.10 la sección protegida
lo atrapó y el diseño abrió con ajuste. Ahora las barras se
aplican **después de `setContentView`**, programadas con
`decorView.post`, y todo acceso pasa por
`safeInsetsController()` en `PromoStyle.kt`, que comprueba
con `peekDecorView()` que la decoración exista antes de
tocar el controlador. El mismo patrón quedó revisado en
todas las pantallas: principal, video (incluida pantalla
completa), música y su modo simple, visor, editor y
lectores de texto/PDF. El diagnóstico y las secciones
protegidas se conservan como red, pero ya no deben
dispararse por esta causa. Sin permisos nuevos.

Además, a pedido de Kevin con el diseño ya abriendo:
**barra de progreso arreglada** — el pulgar quedaba cortado
a la mitad en el borde izquierdo al inicio; ahora la barra
lleva respiro horizontal de un radio de pulgar compensado
con márgenes, la pista queda alineada con título y tiempos,
el pulgar entero se ve en 0% y 100% y el tramo turquesa
reproducido se ve desde el primer segundo y al arrastrar
(pista dibujada a mano en `PromoStyle.kt`, compartida con
el reproductor de video). Y en música se quitaron las
pastillas «1×» de velocidad y «Abrir con otra app»,
reequilibrando el espacio; el video conserva velocidad,
audio y subtítulos. La salida a otra app sigue disponible
si una canción da error de códec.

En el teléfono: abre una canción; debe salir el diseño
promo completo, sin aviso de ajuste ni modo simple, con el
pulgar del progreso entero y sin pastillas bajo los
controles.

**v0.3.10: el reproductor ya no cae a modo simple
sin decir por qué.** En v0.3.9 la red de seguridad funcionó
(«El reproductor se abrió en modo simple» en el Motorola de
Kevin), pero el diseño promo seguía fallando al construirse
en su teléfono y el modo simple no puede ser la solución.
Investigación: se comparó v0.3.6 (funcionaba) contra v0.3.7
(se cerraba) y se revisó el dex del APK v0.3.9 — casts,
LayoutParams, iconos, progreso con capas, insets y
contenedor con scroll se ven correctos y usan APIs
estándar; sin emulador ni dispositivo aquí no se pudo
reproducir el fallo exacto. Por eso la construcción ahora
va **por secciones protegidas**: barras del sistema,
iconos, esquinas de la portada, progreso, contenedor con
desplazamiento e insets se defienden solos; si una pieza
falla en el teléfono entra su respaldo simple (símbolo de
texto, tinte de progreso de v0.3.6, cuerpo sin scroll) y
**el diseño completo abre igual**. Cada fallo queda
anotado en `pluma-diagnostico.txt` (carpeta propia de la
app) con sección, tipo de error y primeras líneas de la
pila, y la app ofrece **Compartir diagnóstico** para
mandarlo y corregir la causa con datos. Si ni por
secciones se pudiera construir, el modo simple sigue como
última red, ahora diciendo el tipo de error y con botón
para compartir el diagnóstico. El progreso con capas
también quedó protegido en el reproductor de video.
Sin funciones nuevas ni permisos nuevos.

**v0.3.9: álbumes y música arreglados.** Kevin
reportó con capturas en v0.3.8: (1) la cuadrícula de
álbumes de Imágenes y Videos salía con tarjetas vacías
oscuras, sin portada, sin nombre ni conteo, y con botón ▶
en todas, también en Imágenes; (2) al abrir una canción o
audio la app se cerraba.

- **Álbumes:** causa raíz encontrada — al llenar cada
  tarjeta, el botón ▶ (desde v0.3.7 un contenedor con el
  icono dibujado) se leía como si fuera un texto
  (`as TextView`), eso lanzaba `ClassCastException`, el
  error se tragaba y el llenado se abortaba antes de poner
  portada, nombre y conteo, dejando el ▶ visible por
  defecto. Arreglado: se lee como vista genérica, los
  textos se ponen primero (aunque la portada falle, la
  tarjeta dice qué álbum es), la portada va protegida y el
  ▶ solo sale en Videos (`Catalog.albumShowsPlay`, con
  pruebas de regresión).
- **Música:** apertura blindada de punta a punta. Tocar una
  canción ya no puede cerrar Pluma: si el motor falla,
  aviso en español; si la pantalla del reproductor falla,
  se abre en modo simple (título, reproducir/pausar,
  volver) y la música sigue sonando con el
  mini-reproductor. El servicio en primer plano ahora
  entra siempre a primer plano antes de parar (no hacerlo
  tras `startForegroundService` tumba el proceso en
  Android), la portada incrustada se decodifica reducida a
  ≤512 px (antes a tamaño completo, también viajando en la
  notificación) y el dibujo de iconos va protegido.
- Sin funciones nuevas ni permisos nuevos.

**v0.3.8: hotfix de etiqueta de versión.** Kevin
instaló la v0.3.7 y el pie de Inicio decía «Pluma Files
0.3.5»: la cadena visible quedó sin actualizar desde v0.3.5
aunque el versionCode sí subió. Ahora la versión mostrada
sale del `versionName` del paquete instalado
(`appVersionName` en `FileUtils.kt`), la única fuente puesta
al ensamblar, así no puede volver a quedarse atrasada. Sin
otros cambios: todo lo de v0.3.7 sigue igual.

**v0.3.7: ajuste del reproductor de música tras la
capturas de Kevin («se ve feo así», «Galería también, iconos
muy pequeños» y «Editar igual, iconos muy pequeños»).**
Música, mini-reproductor, visor de imágenes y editor; el
video no se toca.

- **Encabezado ya no se encima** con la barra de estado:
  «Reproduciendo / Canción N de M» y la flecha de volver
  llevan el mismo inset que las pantallas buenas (padding
  estimado + inset real), y la barra de navegación no tapa
  las pastillas de abajo.
- **Iconos dibujados por código, sin emoji:** pausa,
  reproducir, anterior, siguiente, aleatorio y repetir (con
  su «1» al repetir una) son vectores propios blancos y
  turquesa (`PromoIconView` en `PromoStyle.kt`). En el
  Motorola los emoji ⏸/🔀/🔁 se pintaban en cuadrito gris.
  El mini-reproductor usa los mismos iconos, incluida la
  nota musical cuando no hay portada.
- **Progreso visible:** pista gruesa redondeada, parte
  reproducida con degradado turquesa→azul, pulgar blanco
  grande con anillo turquesa y tiempos más legibles (el
  transcurrido en negrita).
- **Composición equilibrada:** la portada se dimensiona
  según la pantalla y el alto sobrante se reparte con
  espaciadores (respiro arriba y abajo), sin el hueco
  muerto inferior de la captura; en pantallas bajas sigue
  habiendo scroll. Las pastillas de velocidad y «Abrir con
  otra app» llevan relleno de panel a juego.
- Tema claro/oscuro, accesibilidad (etiquetas que dicen el
  estado: «Aleatorio activado», «Repetir esta canción»…),
  cola, segundo plano, notificación y foco de audio
  intactos. Sin librerías nuevas.

- **Galería:** en el visor, el panel inferior (Editar,
  Compartir, Fondo, Girar, Info, Borrar) lleva iconos
  dibujados de 27 dp con etiquetas legibles y áreas táctiles
  de 68 dp; el encabezado (nombre, «N de M», corazón y menú)
  va sólido azul marino con el inset de barra de estado
  reforzado, sin transparentar la foto ni lo de detrás, y
  corazón/menú/volver son iconos dibujados de 27-28 dp. En
  álbumes de Videos el ▶ de la portada es un círculo con
  icono dibujado y el ⋮ de cada fila también.
- **Editor:** Recortar/Pluma/Difuminar/Pixelar con iconos
  dibujados de 27 dp y áreas de 68 dp; deshacer/rehacer y
  menú del encabezado vectoriales, sin emoji en cuadrito; el
  subtítulo se acorta a «Se guarda una copia» para que se lea
  completo; los 9 colores de la pluma caben en el ancho de
  la pantalla (círculos dibujados con borde, anillo turquesa
  en el elegido y nombre en accesibilidad). Guardar se
  conserva como estaba.

En el teléfono: abre una canción y comprueba que el título
ya no se encima con la hora, que pausa/aleatorio/repetir se
ven como iconos limpios, que la barra de progreso se ve
turquesa y que no queda el hueco vacío de abajo. Abre una
foto y revisa iconos grandes abajo y encabezado sólido.
Edita una foto y revisa herramientas, deshacer/rehacer,
subtítulo completo y los 9 colores sin corte.

**v0.3.6: rediseño visual estilo promo en
reproductores, editor y galería.** Kevin vio las imágenes
promocionales y pidió ese aspecto en la app real: «se ve más
bonito el reproductor y el editor que pusiste en tus
imágenes», y después también la galería. Es solo piel nueva,
sin funciones nuevas ni librerías: degradados y esquinas
dibujados con código Android en una pieza común,
`PromoStyle.kt` (azul marino oscuro, acentos turquesa/cian,
controles grandes y redondeados).

- **Música:** fondo azul marino degradado, «Reproduciendo» con
  la cola en turquesa, portada grande con esquinas suaves,
  título/artista como la promo, progreso turquesa con tiempo
  transcurrido y restante, play/pausa circular grande con
  degradado turquesa→azul, aleatorio/repetir con pastilla
  cuando están activos y velocidad/abrir en pastillas. El
  **mini-reproductor** va a juego: degradado marino, portada
  redondeada y play circular turquesa.
- **Video:** panel inferior redondeado azul marino
  translúcido, progreso turquesa con tiempos, play circular
  grande con degradado, anterior/siguiente y ±10 s, y
  velocidad/audio/subtítulos en pastillas; encabezado con
  degradado que se funde con el video. Los controles se
  ocultan igual que antes.
- **Editor:** encabezado con nombre de la foto y **Guardar**
  destacado con degradado, panel inferior redondeado con
  barra de herramientas de icono y etiqueta (Recortar, Pluma,
  Difuminar, Pixelar; la activa con borde turquesa), opciones
  en pastillas y color elegido con anillo turquesa. Recorte,
  pluma, difuminar, pixelar, deshacer/rehacer intactos.
- **Galería:** visor a pantalla completa con encabezado en
  degradado marino, contador turquesa, favorito y panel
  inferior redondeado de acciones (Editar, Compartir, Fondo,
  Girar, Info, Borrar); cuadrícula de Imágenes con foto
  protagonista redondeada en tarjeta a juego y selección con
  borde turquesa; álbumes de Imágenes/Videos con portadas
  redondeadas, tarjeta con borde fino y ▶ con degradado;
  pestañas por carpeta y fila Álbumes/Lista en pastillas
  promo. Zoom, deslizar, GIF animado, ICO, selección
  múltiple y ancla de scroll intactos.

**Tema:** se respeta claro/oscuro/sistema. En oscuro es el
azul marino de la promo; en claro, la misma piel en versión
clara (fondo azulado casi blanco, paneles blancos, turquesa
más oscuro para que se lea) en música, editor y galería. Solo
van oscuros siempre los controles sobre video y foto (visor
y lienzo del editor) y el mini-reproductor, como el
encabezado de la app. Accesibilidad conservada: etiquetas en
español y áreas táctiles de 44 dp o más.

**v0.3.5: buscador de duplicados + mapa de
espacio.** Kevin eligió estas dos herramientas; Pluma no va
a Play Store. En **Inicio → Accesos** aparecen
**«👯 Duplicados»** y **«🗺️ Mapa de espacio»**.

**Duplicados:** el motor Rust agrupa primero por tamaño,
descarta con una huella de muestra (inicio, mitad y final) y
solo confirma con **SHA-256 completo en streaming** los
candidatos que siguen empatados, sin cargar archivos
completos en memoria. Hay progreso y **Cancelar**; si se
cancela no se muestran resultados parciales. Se excluyen la
papelera, `.thumbnails`, `Android/data`, `Android/obb`,
enlaces y archivos vacíos, y un enlace duro cuenta una sola
vez. Los resultados van por grupo, ordenados por **espacio
recuperable**, con miniatura o icono, nombre, tamaño, fecha y
carpeta de cada copia. Tocar una copia la abre según su tipo.
Solo se mueve a la **papelera** lo que Kevin marque con la
casilla y confirme; nunca hay borrado automático ni
permanente. Si marca la última copia de un grupo, Pluma avisa
antes de marcarla y la confirmación final repite la
advertencia. Al terminar se puede **deshacer** como con
cualquier borrado a papelera.

**Mapa de espacio:** muestra las carpetas y archivos
principales de una carpeta por tamaño, con **barra
proporcional**, porcentaje, conteo de archivos y tiempo
relativo. Tocar una carpeta entra a ver sus subcarpetas y
archivos grandes; volver conserva la posición de la lista.
El cálculo Rust va en segundo plano con progreso y
**Cancelar**, y el resultado se guarda en caché de sesión por
dos minutos (↻ fuerza recálculo). No sigue enlaces a
carpetas ni cuenta dos veces el mismo inodo. `Android/data`
y `Android/obb` aparecen como **protegidas por Android**,
sin tamaño, en vez de fallar. La papelera de Pluma sí se
mide y abre la Papelera normal. Sin permisos nuevos, sin
listas completas en el Intent y con los números de Rust
pasando por `RustSafe`.

Pruebas: Rust sube a **42** (SHA-256, duplicados exactos,
exclusiones, enlaces, cancelación y mapa con carpetas
protegidas) y Kotlin a **68** (protección al marcar todas las
copias, carpeta relativa, bytes marcados y porcentajes del
mapa). En el teléfono: entra a Duplicados, espera el
resultado, marca una copia y confirma que va a papelera con
Deshacer; entra al Mapa, baja a la carpeta más pesada y
vuelve sin perder tu lugar.

**v0.3.4: pulido interno, primera zona de
arquitectura.** Kevin eligió «seguir puliendo por dentro».
Sin cambios visibles ni funciones nuevas: misma pantalla,
mismo comportamiento. La primera rebanada es el **catálogo**
(punto 2 de la auditoría): las listas y conteos de
categorías salieron de la pantalla principal a su propia
pieza, `Catalog.kt` — la definición de las seis categorías,
el conteo rápido de MediaStore, la lista instantánea, la
lista del escaneo Rust que reconcilia, el filtro de
miniaturas `.thumbnails`, las pestañas por carpeta, el
cálculo de álbumes y el orden. Antes todo eso vivía dentro
de `MainActivity.kt` (4,307 líneas) y los bugs de conteos
(«2 elementos», «0 elementos») nacían de que las tres
fuentes se desincronizaban en sitios distintos; ahora las
tres viven en un solo lugar y la pantalla solo pinta y
guarda el estado de navegación. Es código **movido tal
cual**, sin reescribir la lógica, conservando ancla de
scroll, entrega de listas en memoria, frontera RustSafe,
accesibilidad, álbumes, favoritos y auto-actualización.
La pieza nueva no guarda estado propio, así que se prueba
en JVM sin teléfono: las pruebas Kotlin suben de 40 a 55
(conteos sin miniaturas, Descargas solo directos, pestañas
con carpetas homónimas, álbumes Todas/Favoritos y portada,
orden por nombre/fecha/tamaño). Siguiente zona sugerida:
partir la pantalla principal por áreas (Inicio, lista,
selección), una por versión.

**v0.3.3: paquete seguro de la auditoría (puntos 3,
4, 9, 14 y 17).** Kevin pidió «todo lo seguro» en una versión
y que se testeara el APK ya construido. Sin partir la pantalla
principal ni catálogo único todavía. Lo que trae:
(3) **Frontera Kotlin↔Rust blindada:** todo número que viene
de Rust (UInt/ULong de UniFFI) pasa por la envoltura
`RustSafe` antes de formatearse o entrar a una API de Java —
esa fue la causa del cierre al abrir texto en v0.2.4— y las
listas entre pantallas viajan siempre en memoria
(`ListHandoff`), nunca en el Intent (causa del cierre del
visor en v0.2.8). **Primeras pruebas Kotlin** en JVM
(`app/src/test/…/PlumaUnitTest.kt`, se corren con
`./run-kotlin-tests.sh`): frontera, accesibilidad, tiempo
relativo, ancla de scroll y lista de 30 mil en memoria.
(4) **Accesibilidad:** botones e iconos principales con
etiqueta en español para TalkBack (encabezados, búsqueda,
selección, álbumes, favoritos, visor, editor, reproductores,
lector, mini-reproductor) y áreas táctiles de 44–48 dp sin
cambiar el diseño.
(9) **Logo e iconos en WebP** (calidad 90): de 326 KB en PNG
a 47 KB, ahorro de unos 279 KB en recursos.
(14) **Miniaturas desde MediaStore** (`loadThumbnail`): la
miniatura que Android ya tiene hecha, en álbumes, cuadrícula
y listas, con respaldo a la decodificación de siempre si el
archivo no está indexado o Android falla; ICO y SVG siguen
su ruta propia.
(17) **Caché de portadas de álbum en disco**, acotada a
~8 MB / 300 archivos con poda de las más viejas; la clave
incluye fecha y tamaño, así que si la foto de portada cambia
se regenera sola.
Sin permisos nuevos ni funciones nuevas: es la misma app,
más ligera y más difícil de cerrar por accidente.

**v0.3.2: la lista recuerda dónde estabas.** Kevin
reportó que al seleccionar varios archivos o al volver de
visualizar uno, la lista se regresaba hasta el primer archivo.
Causa: cada cambio de pantalla reconstruye la lista desde cero
y la nueva nacía arriba del todo, sin guardar la posición.
Ahora, antes de reconstruir, Pluma guarda un **ancla por ruta**
(el archivo visible de arriba, con una ventana de vecinos) por
cada lista, y al pintar la lista nueva la restaura buscando
esa ruta. Aplica en categorías, álbumes y dentro de un álbum,
carpetas, búsqueda, Recientes, Archivos grandes, Favoritos,
Papelera y comprimidos, en lista y en cuadrícula: entrar y
salir de la **selección múltiple** (toque largo, marcar,
desmarcar, cancelar con ✕ o atrás) ya no mueve la lista;
volver del **visor de imágenes** deja la lista en la foto
actual, aunque hayas avanzado deslizando a otra; igual al
volver del **reproductor de video**, del de **música**, del
**lector de texto/PDF**, del **editor** (en la copia guardada
si guardaste una), de **Detalles**, del **instalador de APK**
y de compartir con otra app. Si aparecen archivos nuevos
arriba (auto-actualización o reconciliación del escaneo), la
lista sigue a tu archivo; si tu archivo ya no existe
(borrado o movido), quedas en el **vecino más cercano**, no al
principio. Regresar de una carpeta o de un álbum también
vuelve a donde estabas en la lista anterior. Cambiar de
pestaña de carpeta sigue arrancando arriba de esa carpeta, a
propósito. Sin permisos nuevos y sin listas completas en el
Intent: el ancla viaja en memoria, como todo lo demás.

**v0.3.1: álbumes en Imágenes y Videos +
favoritos.** Al entrar a **Imágenes** o a **Videos** ya no sale
la lista completa de golpe: sale una **cuadrícula de álbumes de
3 columnas**, como la galería. Cada álbum es una carpeta con su
**portada** (la foto o el video más reciente de esa carpeta;
en Videos con su **▶** encima), el **nombre de la carpeta** y
debajo el **conteo** («123 fotos · hace 2 días», con tiempo
relativo). El primer álbum es **«Todas»** en Imágenes y
**«Todos»** en Videos, con el total. No hay álbum Papelera
(ya está en Inicio). **Orden de los álbumes: actividad
reciente primero** —la carpeta cuya portada es más nueva va
arriba; si empatan, la de más archivos y luego por nombre—.
Si dos carpetas se llaman igual, un sufijo corto con la
carpeta padre las distingue («Camera · DCIM»), sin rutas
completas en pantalla. Tocar un álbum abre sus fotos/videos
con el nombre del álbum en el encabezado, en cuadrícula o
lista según tu vista de siempre; la flecha **←** y el botón
**«← Álbumes»** vuelven a la cuadrícula. Dentro del álbum todo
trabaja sobre esa lista: búsqueda local, selección múltiple,
compartir, menú **⋮**, visor de imágenes con editor y
reproductor de video con siguiente/anterior dentro del álbum.
Arriba va el alternador **«🗂 Álbumes | ☰ Todas/Todos en
lista»**: en modo lista vuelve la vista anterior con sus
pestañas por carpeta de la v0.2.7 (en **Audio** las pestañas
siguen como estaban), y **la elección se recuerda por
categoría** —puedes dejar Imágenes en álbumes y Videos en
lista, o al revés—. Los álbumes cargan al instante desde el
índice de Android (MediaStore), se reconcilian con el escaneo
Rust y se ponen al día solos (portadas, conteos y orden) al
aparecer archivos nuevos; las miniaturas de `.thumbnails`
siguen fuera, el ICO sigue dentro de Imágenes y las portadas
son miniaturas muestreadas con caché, sin decodificar
originales completos, para que la cuadrícula vaya fluida con
decenas de miles de imágenes. La lista del visor/reproductor
sigue viajando en memoria (`ListHandoff`), nunca en el Intent.

Y **favoritos que se ponen al inicio:** marca cualquier
archivo con **⋮ → «🤍 Marcar como favorito»** en cualquier
lista (categorías, carpetas, búsqueda, Recientes, Archivos
grandes, dentro de un álbum) o con el **corazón del visor de
imágenes** (❤️ lleno si ya es favorito, 🤍 vacío si no; tocarlo
marca o desmarca). Los favoritos se guardan **localmente en el
teléfono**, sobreviven cierres y actualizaciones encima, y en
las listas se distinguen con un **❤️** discreto junto al
nombre. En **Inicio**, si hay al menos uno, aparece la sección
**«❤️ Favoritos» al principio, antes de Categorías**, con su
conteo; tocarla abre la lista de favoritos con selección
múltiple, compartir, búsqueda local y abrir según el tipo
(video, música, lector, PDF, APK, ZIP/RAR/7z, imagen), tiempo
relativo y sin rutas en los subtítulos. Además, si hay fotos
favoritas aparece el álbum **«❤️ Favoritos»** en Imágenes
justo después de «Todas», y si hay videos favoritos el álbum
**«❤️ Favoritos»** en Videos después de «Todos», con portada
del favorito más reciente y su conteo. Si un archivo favorito
ya no existe, su marca se limpia sola al cargar (solo la
marca, nunca se borra ningún archivo). **Renombrar o mover**
desde Pluma conserva el favorito en su ruta nueva (también si
renombras/mueves la carpeta que lo contiene; si al mover ya
había un archivo con ese nombre y queda «nombre (1)», el
favorito sigue a ese). Copiar no marca la copia: el favorito
sigue siendo el original. Sin permisos nuevos.

**v0.3.0: soporte 7z + visor ICO.** Tocar un `.7z`
lo abre **como carpeta**, igual que ZIP/RAR: listar el
contenido, entrar a sus carpetas, **Extraer aquí** o **en
carpeta nueva** con progreso, sin sobrescribir nunca
(«nombre (1)») y con protección contra rutas peligrosas
(`../`, absolutas y enlaces no se extraen). Si trae
**contraseña** (AES-256), la pide con el mismo diálogo de
ZIP/RAR, incluidos los **nombres cifrados**; si es incorrecta
avisa y reintenta sin extraer nada a medias. Motor Rust con
la crate `sevenz-rust2` 0.28 (Apache-2.0, Rust puro, solo
AES-256 además de LZMA/LZMA2/BCJ/Delta): un 7z con métodos
raros que Pluma no trae (BZIP2/PPMD/ZSTD) avisa claro en
español y ofrece abrirlo con otra app. Como RAR, es **solo
lectura/extracción**: crear 7z no; para comprimir sigue
estando ZIP. Archivo de prueba:
`pluma-prueba-7z-contrasena.7z` (contraseña **pluma123**,
nombres cifrados, trae un txt y el logo).

Y **visor ICO:** tocar un `.ico` lo abre en el visor de
imágenes mostrando el **tamaño más grande** que traiga el
icono (parseo propio y ligero en Kotlin: entradas PNG o
BMP/DIB clásico con su máscara de transparencia, sin
librerías), con zoom, compartir, fondo de pantalla y
**ℹ️ Info** con los tamaños disponibles en el icono. El ICO
entra también en la categoría **Imágenes** (el escaneo Rust
lo cuenta y lista; el conteo instantáneo de MediaStore puede
no traerlo y se empareja al reconciliar) y con miniatura en
las listas. No se edita en Pluma (el editor lo avisa). El
SVG sigue abriéndose con otra app: Kevin pidió solo ICO.
Archivo de prueba: `pluma-prueba-icono.ico` (16 a 256 px).
Sin permisos nuevos.

**v0.2.9: arreglo urgente del visor + editor de
imágenes.** Kevin reportó «Pluma Files continúa fallando» al
abrir imágenes webp/jpg/png en el visor v0.2.8. Causa raíz:
la galería viajaba completa en el Intent (rutas + nombres de
las **30,457** imágenes de su categoría ≈ **4.5-5.7 MiB** en
parcel), muy por encima del límite Binder de Android
(~1 MiB): `TransactionTooLargeException` al abrir, con
cualquier formato. Arreglo: la lista ahora se entrega **en
memoria del mismo proceso** (`ListHandoff`) y el Intent solo
lleva el índice; lo mismo se aplicó al reproductor de video,
que compartía el patrón. Abrir el visor además quedó con
captura de error y aviso en español en vez de cierre. El
editor nuevo no hereda la causa: su Intent solo lleva la
ruta y el nombre de una imagen.

Y **editor de imágenes:** Desde el visor
(botón **✏️ Editar**) o el menú **⋮ → Editar aquí** de una
imagen se abre el editor dentro de Pluma, con cuatro
herramientas: **✂️ Recortar** (marco con esquinas y lados
arrastrables, proporciones **Libre / 1:1 / 4:3 / 16:9**,
aplicar o cancelar), **✏️ Pluma** para dibujar a mano alzada
con colores básicos y grosor ajustable, **💨 Difuminar** y
**🧩 Pixelar** con pincel de grosor ajustable, pensados para
tapar datos sensibles en capturas antes de compartirlas: el
efecto se aplica sobre los píxeles reales de la copia que se
guarda (reducción fuerte de la zona pintada), no sobre la
vista previa, así el dato queda tapado de verdad en el
archivo. **↩️ Deshacer** por pasos (y **↪️ rehacer**),
**Reiniciar a la original** con confirmación desde **⋮**, y
salir con cambios sin guardar pide confirmación. **Guardar
siempre crea una copia nueva junto a la original**
(«nombre-editada.jpg», y si ya existe, «nombre-editada
(1).jpg»): la original nunca se toca ni se sobrescribe nada.
PNG se guarda PNG y WebP se guarda WebP; JPG y lo demás sale
JPG de calidad alta (95). En GIF/HEIC/AVIF/BMP se edita el
primer cuadro y la copia sale JPG, con aviso. Al guardar
avisa dónde quedó y ofrece **Compartir** o **Abrir**. La
orientación EXIF se hornea en la copia para que se vea
derecha en cualquier app. Sin librerías pesadas
(`Canvas`/`Bitmap` de Android, muestreo a ≤3072 px por lado
y ≤12 megapíxeles para fotos enormes) y sin permisos nuevos.

**v0.2.8: visor de imágenes completo.** Tocar una imagen
(JPG, PNG, WebP, GIF, HEIC/HEIF, BMP o AVIF si el teléfono lo
decodifica) en **Imágenes**, una carpeta, búsqueda o **Recientes**
la abre a **pantalla completa dentro de Pluma**, con fondo negro y
contador «3 de 120». **Desliza** a izquierda/derecha para pasar a
la foto siguiente o anterior **de la lista donde estabas** (la
categoría, la pestaña de carpeta activa, la carpeta o los
resultados de búsqueda), con las vecinas precargadas. **Pellizco**
y **doble toque** para zoom; ampliada, arrastrar mueve la foto, y
sin ampliar, arrastrar de lado cambia de foto. Toque simple para
ocultar/mostrar los controles. Los **GIF y WebP animados se
animan**. Si la foto trae orientación **EXIF**, se muestra
derecha sola, y el botón **🔄 Girar** la gira en pantalla sin
modificar el archivo. **ℹ️ Info** muestra dimensiones, tamaño,
fecha, y si el archivo los trae, cámara/modelo, fecha de captura
y ubicación EXIF. Desde el visor puedes **compartir**, **ponerla
de fondo de pantalla**, **borrarla a la papelera** (con
confirmación; pasas a la siguiente foto) y abrirla con otra app
desde **⋮**, que también conserva Detalles y todo lo demás en la
lista. Sin librerías pesadas: decodifica Android
(`BitmapFactory`/`ImageDecoder`) con muestreo según la pantalla,
así una foto de 50 MP no se carga completa en memoria; Rust sigue
haciendo el listado. Si un formato no se puede decodificar en
este teléfono, avisa en español y ofrece «Abrir con otra app»,
nunca pantalla muda. El SVG se abre con otra app, porque Android
no lo decodifica como foto. Sin internet ni permisos nuevos.

**v0.2.7: pestañas por carpeta en Imágenes, Videos y
Audio, como Files de Google.** Al entrar a esas tres categorías,
bajo el cuadro de búsqueda va una fila de pestañas desplazable:
**«Todo»** más una por cada carpeta que contenga ese tipo de
contenido (Camera, Download, Instagram, sptiflac…), con su
conteo y ordenadas por cantidad. Tocar una pestaña filtra la
lista a esa carpeta sin salir de la categoría; la activa se marca
con el color de la app y **«Todo»** vuelve a mostrar todo. Todo
lo demás trabaja sobre la lista filtrada: búsqueda local dentro
de la pestaña, selección múltiple y compartir, y la cola del
reproductor de música/video. Orden y vista lista/cuadrícula se
conservan al cambiar de pestaña. Las pestañas salen de la misma
lista que ya cargaba al instante (MediaStore) y se ponen al día
solas cuando el escaneo Rust reconcilia o aparece un archivo
nuevo; si la carpeta activa desaparece, vuelve a «Todo» solo.
Solo se ve el nombre de la carpeta, sin rutas (si dos carpetas
se llaman igual, un sufijo corto con la carpeta padre las
distingue). Sin permisos nuevos.

**v0.2.6: arreglo del lector de texto + sin rutas en
las listas.** Kevin reportó que al abrir un `.txt` (y cualquier
texto/código; el PDF sí abría) la app se cerraba. Causa raíz:
el subtítulo del lector pasaba los conteos de líneas/palabras
(tipo `UInt` de Kotlin, que **no** es un `Number` de Java) a
`NumberFormat.format(...)`, que lanzaba
`IllegalArgumentException: Cannot format given Object as a
Number` sin capturar en el hilo de pantalla, justo después de
cargar el archivo. Reproducido fuera del teléfono con el mismo
código. Arreglo: convertir a `Long` antes de formatear, y de
paso el lector quedó endurecido: cualquier fallo al abrir o
mostrar un texto (y también el PDF) ahora muestra aviso en
español con «Abrir con otra app» en vez de cerrar Pluma.

Y **sin rutas en las listas**: A petición de
Kevin, el subtítulo de cada archivo ya **no muestra su ruta**
(antes «4.0 MB · hace 1 min · /Download»): ahora es solo
**«tamaño · tiempo relativo»** en categorías, carpetas,
búsqueda, **Recientes**, **Archivos grandes** y cuadrícula, y
**«Carpeta · tiempo»** en carpetas y en el selector de
destino. La **Papelera** tampoco muestra de dónde se borró en
la lista («Borrado hace 2 horas» y ya). La ruta completa sigue
donde sirve: en **⋮ → Detalles** y, en la papelera, en el menú
de restaurar («Estaba en: …»). El encabezado de cada carpeta y
el «Guardar en:» al comprimir siguen indicando dónde estás,
porque es navegación, no subtítulo de archivo. Sin permisos
nuevos.

**v0.2.5: tiempo de modificación en todos los archivos,
como Files de Google.** Cada archivo muestra ahora en su subtítulo
cuándo se modificó, en español y relativo: «recién» (menos de un
minuto), «hace X min», «hace 1 hora», «hace X horas», «ayer»,
«hace X días» y, de una semana en adelante, fecha corta
(«12 dic 2026»). Va en **todas las listas**: categorías, carpetas,
búsqueda, **Recientes**, **Archivos grandes** y la vista en
cuadrícula; en la **Papelera** dice cuándo se borró («Borrado
hace 2 horas · Estaba en /Download»). El orden es tamaño · tiempo ·
ruta (p. ej. «4.0 MB · recién · /Download») y si la pantalla es
angosta se recorta la ruta, nunca el tiempo. Las carpetas también
lo muestran («Carpeta · hace 3 días»). La fecha exacta con hora
sigue en **⋮ → Detalles**, y ordenar por fecha funciona como
siempre. Dentro de un ZIP/RAR las entradas no traen fecha, así
que ahí se sigue viendo solo el tamaño. Sin permisos nuevos.

**v0.2.4: lector interno de texto/código y PDF.** Tocar un
archivo de texto o código (`.txt`, `.md`, `.json`, `.xml`,
`.html`, `.css`, `.js`, `.kt`, `.java`, `.rs`, `.py`, `.c`,
`.cpp`, `.cs`, `.log`, `.csv`, `.ini`, `.yaml`, `.toml`, `.sh` y
más) lo abre **dentro de Pluma** en un lector de **solo lectura**
(no edita ni arriesga tus archivos). El **motor Rust** lee y
decodifica el archivo: detecta la codificación (**UTF-8**,
**UTF-16** y **Latin-1** de los .txt viejos en español), cuenta
líneas y palabras (se ven en el subtítulo), pone un límite
sensato de 2 MB cargados en archivos enormes —con aviso claro si
se recorta— y busca dentro del documento con coincidencias
resaltadas, conteo «3/12» y saltos ↑/↓ entre ellas. El código se
ve en letra monoespaciada con **números de línea** y **resaltado
de sintaxis** ligero (palabras clave, cadenas, comentarios y
números), sin librería pesada; el Markdown se ve en **vista
legible** (títulos, negritas, cursivas, listas, citas y bloques
de código) y desde **⋮** puedes alternar a texto crudo y al
ajuste de línea. Botones **A−/A+** para el tamaño de letra (se
recuerda), tema claro/oscuro según la app, texto seleccionable
para copiar, y **Compartir** / **Abrir con otra app** en el menú.
Si el archivo parece binario disfrazado de texto, avisa en
español y ofrece otra app, nunca garabatos mudos.

Y tocar un **PDF** también lo abre dentro de Pluma, con el motor
de PDF que ya trae Android (`PdfRenderer`, sin librería pesada):
páginas en desplazamiento vertical, **zoom con pellizco** y
**doble toque** (1× ↔ 2.5×), botón **🔢** para ir a una página,
subtítulo «Página 3 de 120» y **recuerda la última página** de
cada archivo para continuar donde ibas. Compartir y «Abrir con
otra app» en **⋮**. Un PDF con contraseña o dañado da aviso
claro en español con salida a otra app. Sin internet ni permisos
nuevos.

**v0.2.3: reproductor de música interno.** Tocar un audio
(**FLAC**, MP3, AAC/M4A, OGG/Opus, WAV) en la categoría **Audio**,
en una carpeta, en búsqueda o en **Recientes** lo reproduce
**dentro de Pluma Files**, reutilizando el mismo ExoPlayer
(Media3) del video, así que la APK casi no crece. La pantalla del
reproductor muestra la **portada incrustada** si el archivo la
trae (o una nota 🎵), título, artista y álbum desde los
metadatos, y controles en español: reproducir/pausar,
siguiente/anterior, barra de progreso con tiempos, **aleatorio**,
**repetir** (apagado / toda la cola / esta canción) y velocidad.
La **cola** es la lista donde estabas —la categoría Audio
completa o la carpeta— en el orden visible, y al terminar una
canción sigue la siguiente. Suena **en segundo plano de verdad**:
con la pantalla apagada o usando otra app, con controles en la
**notificación** y la pantalla de bloqueo (MediaSession), pausa
al desconectar los audífonos, y al volver a Pluma aparece un
**mini-reproductor** abajo para pausar, saltar o regresar a la
pantalla completa sin perder la cola. Solo una reproducción a la
vez: abrir un video pausa la música. El menú **⋮** conserva
**Abrir con otra app**, Compartir y todo lo demás. Si un códec no
se puede decodificar (p. ej. WMA), avisa en español y ofrece
abrir con otra app, nunca silencio mudo. **Permisos nuevos, solo
los necesarios:** `FOREGROUND_SERVICE` y
`FOREGROUND_SERVICE_MEDIA_PLAYBACK` para que la música siga en
segundo plano, y `POST_NOTIFICATIONS` (Android 13+) para mostrar
la notificación con controles; este último se pide en contexto al
reproducir la primera canción y, si no lo concedes, la música
suena igual pero sin aviso visible. Sin internet, como siempre.

**v0.2.2: las categorías abren al instante.** Antes, los
conteos del Inicio ya salían al instante (v0.1.9), pero al entrar a
una categoría la lista esperaba a que Rust escaneara todo el
almacenamiento: en frío, **Videos** se quedaba en «0 elementos /
Escaneando tu almacenamiento por primera vez…». Ahora la lista de
cada categoría (**Imágenes, Videos, Audio, Documentos, Descargas y
APK**) sale directamente del **índice de Android (MediaStore)**,
con la misma fuente que su conteo y excluyendo las miniaturas
`.thumbnails` igual que en la v0.1.11, así que al tocar la
categoría los archivos ya están, con miniaturas, orden, selección,
compartir, reproductor e instalador funcionando igual. El escaneo
Rust sigue corriendo en segundo plano para la búsqueda en todo el
almacenamiento, **Recientes** y **Archivos grandes**, y cuando
termina **reconcilia** la categoría que estés viendo: si su lista
difiere (archivos que Android no ha indexado o en carpetas
`.nomedia`), se actualiza en su sitio, sin parpadeo y sin perder
el scroll ni la selección. El subtítulo muestra el conteo real
desde el inicio, nunca «0 elementos» mientras carga si ya se
conoce el conteo. Si el índice de Android fallara, se cae al
comportamiento anterior con aviso claro en español. Detalle:
**Descargas** ahora es categoría como las demás (archivos directos
en `Download/`, igual que su conteo); las subcarpetas de
`Download` se siguen viendo desde **Almacenamiento interno →
Download**. Sin permisos nuevos.

**Y además, auto-actualización al aparecer un archivo nuevo
(v0.2.2):** si la ventana visible es una **categoría**, una
**carpeta**, **Recientes** o **Archivos grandes**, la lista se
refresca sola cuando Android avisa que su índice cambió —por
ejemplo al compilar o copiar un APK nuevo a `Download` estando
Pluma abierta en la categoría **APK**—, sin cerrar la app, sin
perder el scroll ni la selección, y con los conteos del Inicio
también al día. Ya no hay que cerrar y reabrir para ver el archivo
nuevo. Para no gastar batería ni refrescar en bucle: el aviso
lleva **debounce de 1.5 s** (espera a que dejen de llegar cambios)
y el re-escaneo Rust de fondo —que recoge lo que Android no haya
indexado— tiene freno de **10 s** entre re-escaneos automáticos
(30 s en Inicio), programado para cuando el freno expire, así el
archivo nuevo aparece en segundos. Al volver a Pluma desde otra
app también se pone al día lo visible. Ojo: un archivo nuevo en
una carpeta que Android no indexa (`.nomedia`) puede no disparar
el aviso; aparece en el siguiente re-escaneo o al volver a la app.

**v0.2.1: tocar un APK abre el instalador de Android.**
En carpetas, categoría **APK**, búsqueda o **Recientes**, tocar un
`.apk` (o menú **⋮ → Instalar**) abre directamente el instalador
del sistema, sin pasar por el selector «Abrir con…». El menú ⋮
conserva Compartir, Comprimir, Copiar, Mover, Renombrar, Detalles
y Borrar. Para esto la app declara un permiso nuevo,
`REQUEST_INSTALL_PACKAGES`, que sirve **solo** para abrir el
instalador con el APK que tú toques: Pluma Files no instala nada
por su cuenta ni en segundo plano. La primera vez, Android además
pide permitir «instalar apps desconocidas» para Pluma Files: la app
lo explica en español, te lleva a la pantalla exacta de Ajustes y,
al regresar con el permiso activado, el instalador se abre solo sin
tocar el APK otra vez. Si el APK está dañado o no es válido, avisa
en español antes de abrir nada; si el teléfono no tuviera
instalador, también lo dice en vez de quedarse muda. Sigue sin
internet, sin cuentas y sin anuncios.


**v0.2.0: reproductor de video interno con ExoPlayer
(Media3).** Tocar un video (MP4, **MKV**, WebM, MOV, 3GP, TS…) lo
reproduce **dentro de Pluma Files**, sin salir a otra app; el menú
**⋮** conserva **Abrir con otra app**. Controles en español:
reproducir/pausar, barra de progreso con tiempos, pantalla completa
con rotación, doble toque a los lados para ±10 s, velocidad
(0.5×–2×), **pista de audio** y **subtítulos** cuando el MKV los
trae, y siguiente/anterior dentro de la lista donde estabas
(carpeta o categoría). Recuerda la posición de cada video para
continuar donde ibas. Si un códec no se puede decodificar, avisa en
español y ofrece abrir con otra app, nunca pantalla negra muda.
Solo archivos locales: sin internet y sin permisos nuevos. Solo va
el núcleo de ExoPlayer (sin media3-ui, sin dash/hls/rtsp ni
decodificadores por software; controles propios), y la APK se
recorta con R8 en la ruta manual: quedó en **4.0 MB**, incluso
menos que los 5.4 MB de la v0.1.12, porque el recorte también
quitó código sin usar de la app y de Kotlin/JNA.

**v0.1.12: elegir dónde guardar el ZIP al comprimir.**
Antes, desde una categoría o búsqueda, el ZIP se guardaba en la
carpeta del primer archivo seleccionado sin avisar (sorprendió a
Kevin). Ahora el diálogo **Comprimir en ZIP** muestra el nombre
editable y la **carpeta destino** («Guardar en: …») con botón
**Cambiar carpeta…**, que abre el mismo selector de destino de
copiar/mover (con crear carpeta y subir de nivel); al tocar
**Guardar aquí** se vuelve al diálogo con el nuevo destino y el
nombre que ya habías escrito, y al confirmar el ZIP se crea ahí.
Destino inicial: la carpeta actual si estás en una carpeta; desde
categoría/búsqueda, la del primer archivo, pero ya visible y
cambiable. Cancelar el selector vuelve al diálogo sin perder nada.
Nunca sobrescribe: si ya existe un ZIP con ese nombre se guarda
como «nombre (1).zip», y el aviso final dice dónde quedó. Aplica a
selección múltiple y al menú ⋮ de un archivo.

**v0.1.11: sin miniaturas en las categorías.** Las
carpetas `.thumbnails` (miniaturas que genera Android, p. ej.
`/Pictures/.thumbnails` y `/Movies/.thumbnails`) ya no cuentan ni
aparecen en **Imágenes, Videos, Audio, Documentos, Descargas y
APK**, ni en **Recientes** y **Archivos grandes**: en el Motorola de
Kevin inflaban Imágenes a 37579 con archivos que no son fotos
suyas. El filtro va en las dos rutas para que conteo y lista
coincidan: conteos rápidos de MediaStore (filtro por
`relative_path`) y escaneo Rust de respaldo (salta esas carpetas,
con test nuevo). La **búsqueda en todo el almacenamiento** también
las excluye, porque usa ese mismo índice escaneado; es ruido, no
archivos buscables. La **navegación por carpetas no se toca**: si
entras a mano a una carpeta `.thumbnails`, la ves normal con su
contenido. Los conteos guardados por versiones anteriores (con
miniaturas) se descartan al actualizar y se recalculan solos.

**v0.1.10: dos correcciones de las capturas de Kevin**
buscando «molotov» en Audio. (1) El subtítulo de categorías,
Recientes, Archivos grandes y Papelera ya muestra el **conteo real
de la lista mostrada**: antes el encabezado se dibujaba antes de que
la lista cargara y heredaba el número de la pantalla anterior (Audio
decía «2 elementos», los de la búsqueda previa, con ~1119 en la
lista). Mientras carga muestra el conteo del Inicio o «Cargando…»,
nunca el de otra ventana. (2) La **búsqueda sin marcar** «Buscar en
todo el almacenamiento» ahora busca **dentro de la ventana actual**
(categoría, Recientes, Archivos grandes, Papelera, resultados o
carpeta): antes en categorías buscaba en la raíz y no encontraba lo
que la propia lista mostraba. El aviso sin resultados en categoría
dice «Sin resultados aquí», y los resultados locales se subtitulan
«Resultados en esta ventana». La casilla marcada sigue buscando en
todo el almacenamiento, y ahora solo viene marcada en Inicio.

**v0.1.9: conteos de categorías al instante.** Los conteos
del Inicio ya no esperan a que Rust escanee todo el almacenamiento:
salen del **índice de Android (MediaStore)** —Imágenes, Videos y
Audio de sus colecciones; Documentos y APK por tipo MIME en
MediaStore.Files; Descargas como archivos directos en `Download/`—
y de una **caché guardada** de la última vez, así al abrir en frío
los números ya están. Se refrescan en segundo plano (al volver al
Inicio y cuando Android avisa que su índice cambió) sin bloquear la
pantalla. El escaneo Rust sigue corriendo detrás para búsqueda,
Recientes y Archivos grandes, y cuando termina **sus conteos
mandan**, porque coinciden con la lista que se abre al tocar cada
categoría. Sin permisos nuevos: con «Acceso a todos los archivos»
MediaStore responde completo. Ojo: el conteo rápido puede diferir
un poco del escaneo (MediaStore no ve archivos sin indexar, en
carpetas `.nomedia` o con tipos raros como `.md`/`.json` según cómo
los haya clasificado Android); si difiere, se corrige solo cuando el
escaneo termina.

**v0.1.8: nuevo eslogan elegido por Kevin:**
«Navega, ligero como una pluma» (antes «Tus archivos, ligeros como
una pluma»), en el encabezado del Inicio, la pantalla de permiso,
la maqueta y el plan técnico. Sin cambios de funciones.

**v0.1.7: aclaración del logo.** El **borde blanco** es solo
para el logo **dentro** de la app (encabezado e Inicio), para que
resalte sobre el azul oscuro. El **icono de la app** (launcher) queda
**sin borde blanco**, conservando el recorte sin esquinas blancas.
Sin cambios de funciones.

**v0.1.6: más ajustes visuales pedidos por Kevin.** Los iconos
de arriba (lista/cuadrícula, orden, ＋, refrescar, tema, papelera,
volver) van más grandes y con área táctil cómoda de 48dp. El **cuadro
de búsqueda** «🔍 Buscar archivos…» ya no es solo del Inicio: está bajo
el encabezado en **carpetas, categorías, Recientes, Archivos grandes,
Papelera y resultados de búsqueda**, buscando en el contexto de cada
ventana igual que hacía la lupa; la lupa suelta del encabezado se quitó
en todas. El **logo** ya no muestra las esquinas blancas (recortado con
transparencia real) y lleva un **borde blanco fino** para resaltar sobre
el encabezado oscuro (en la v0.1.6 también fue al icono de la app;
la v0.1.7 lo dejó solo dentro de la app). Sin cambios de funciones.

**v0.1.5: ajustes visuales pedidos por Kevin.** Los botones de
extraer de un comprimido ahora van parejos (misma altura y ancho, texto
centrado: **Extraer aquí** / **En carpeta nueva**), igual que los botones
del selector de destino al copiar/mover. En el Inicio hay un **cuadro de
búsqueda** visible («🔍 Buscar archivos…») arriba de la tarjeta de
almacenamiento; al tocarlo se abre la búsqueda de siempre. La lupa suelta
del encabezado del Inicio se quitó por redundante (en carpetas sigue);
refrescar (↻) y tema (☀️/🌙) se quedan. Sin cambios de funciones.

**v0.1.4: contraseña para ZIP y RAR.** Si un comprimido trae
contraseña, al abrirlo o extraerlo la app la pide con un diálogo
(con opción de mostrarla), reintenta si es incorrecta («Contraseña
incorrecta, inténtalo de nuevo») y se puede cancelar. La contraseña
solo vive en memoria durante la sesión: no se guarda en disco.
Soporta ZIP con ZipCrypto y con AES, y RAR4/RAR5 con contraseña,
incluidos los que traen los nombres de archivo cifrados.

**v0.1.3 (corrección urgente): la app vuelve a abrir.** La v0.1.2 se
cerraba al abrir en el teléfono: el motor Rust con RAR necesitaba la
librería C++ del NDK (libc++) y no iba enlazada, así que Android no
podía cargar el motor. Ahora va enlazada dentro del propio motor
(estática) y, por si algo nativo fallara en el futuro, la app avisa en
pantalla en vez de cerrarse. Sin cambios de funciones respecto a la
v0.1.2. **Si instalaste la v0.1.2, instala esta encima y listo.**

**v0.1.2: archivos ZIP y RAR.**
- Tocar un `.zip` o `.rar` lo **abre como carpeta**: ves su contenido
  (carpetas internas, nombres y tamaños) sin extraer nada.
- Botones **Extraer aquí** y **En carpeta nueva** (también en el
  menú ⋮ del archivo), con progreso «Extrayendo X de Y». Nunca sobrescribe:
  si el nombre ya existe se guarda como «nombre (1)», igual que al copiar.
  Las rutas peligrosas dentro del comprimido (`../`) se rechazan: nada se
  escribe fuera de la carpeta destino.
- **Comprimir en ZIP**: selecciona archivos/carpetas (toque largo) y toca
  **Comprimir**, o usa el menú ⋮ de un elemento. El ZIP se crea en la
  carpeta actual con el nombre que pongas.
- RAR es solo lectura/extracción (crear RAR es formato propietario, no se
  puede). Compartir y Detalles del `.zip`/`.rar` siguen como antes.
- Comprimidos **con contraseña**: desde la v0.1.4 se abren pidiendo la
  contraseña (ver arriba).

**v0.1.1 (corrección):** el encabezado ya no se encima con la barra de
estado en ninguna pantalla.


- **Inicio** con logo, barra de almacenamiento interno (usado/total real),
  categorías **Imágenes, Videos, Audio, Documentos, Descargas y APK** con
  conteos reales, y accesos a **Recientes**, **Archivos grandes**,
  **Papelera** y **Almacenamiento interno**.
- **Navegación por carpetas reales** con migas de pan, vista en **lista o
  cuadrícula** (botón ▦/☰), orden por **nombre, fecha o tamaño** (botón ⇅)
  y miniaturas de imágenes y videos.
- **Búsqueda** por nombre en la carpeta actual o en **todo el
  almacenamiento** (cuadro «Buscar archivos…» bajo el encabezado en
  Inicio, carpetas, categorías, Recientes, Archivos grandes, Papelera
  y resultados; el índice se construye en segundo plano al
  abrir la app y se refresca tras cada operación o con el botón ↻).
- **Selección múltiple** con toque largo (o menú ⋮ de cada archivo):
  **compartir**, copiar, mover, renombrar, detalles y borrar.
- **Compartir** uno o varios archivos con el menú de Android (WhatsApp,
  correo, etc.), con URIs seguras `content://` y tipos correctos.
  Las carpetas no se comparten; la app avisa si quedaron fuera.
- **Abrir archivos** con la app correspondiente; vista previa dentro de
  Pluma Files para imágenes y texto.
- **Crear carpeta** (botón ＋), **copiar/mover** con selector de destino
  (si el nombre ya existe, se guarda como «nombre (1)», nunca sobrescribe).
- **Papelera propia** (carpeta oculta `.PlumaTrash`): borrar manda ahí,
  con botón **Deshacer**; desde la Papelera se puede **restaurar** a su
  carpeta original o **borrar para siempre** (siempre con confirmación).
- **Recientes** (100 más recientes) y **Archivos grandes** (100 más
  pesados), reales, del índice en segundo plano.
- **Tema claro/oscuro** (botón ☀️/🌙 en Inicio: sistema, claro u oscuro).
- **Sin internet, sin cuentas, sin anuncios, sin rastreo.** Permisos:
  «Acceso a todos los archivos» (con pantalla de explicación en
  español) y, desde la v0.2.1, `REQUEST_INSTALL_PACKAGES` solo para
  abrir el instalador del sistema cuando tocas un APK.
- Todo el trabajo pesado corre **fuera del hilo de pantalla**: la app no
  se congela listando, escaneando ni copiando; las operaciones largas
  muestran indicador de progreso.

Requiere Android 11 o más nuevo y procesador arm64 (casi todo teléfono
actual, incluido el Motorola Edge 60 Pro).

## Cómo instalar (Kevin)

1. Descarga `pluma-files-v0.3.3.apk` en el teléfono. Ojo: el archivo debe
   terminar en **.apk**; si se descarga sin extensión, renómbralo
   agregándole `.apk` al final.
2. Tócala para instalar. Va firmada con la **misma llave debug** que la
   v0.1.0 y la v0.0.2-fase0, así que se instala **encima**, sin desinstalar, y el
   permiso ya concedido se conserva.
3. Abre **Pluma Files**: debe entrar directo al Inicio, con los
   conteos de categorías visibles al instante (v0.1.9), al
   entrar a **Audio** el subtítulo con su conteo real (v0.1.10) y
   en **Imágenes** ya sin archivos de `.thumbnails` (v0.1.11; el
   conteo baja respecto a los 37579 de antes). Al comprimir, el
   diálogo muestra dónde se guardará el ZIP y deja cambiarlo
   (v0.1.12), el reproductor interno al tocar un video (v0.2.0),
   el instalador al tocar un APK (v0.2.1) y las categorías que
   abren al instante sin esperar el escaneo (v0.2.2) y el
   reproductor de música al tocar un audio (v0.2.3) y el lector
   interno al tocar un texto, código o PDF (v0.2.4) y el tiempo
   relativo («recién», «hace 3 horas»…) junto a cada archivo
   (v0.2.5), ya sin rutas en los subtítulos (v0.2.6) y con
   pestañas por carpeta en Imágenes, Videos y Audio (v0.2.7) y
   el visor de imágenes completo al tocar una foto (v0.2.8) y
   el editor de imágenes con recorte, pluma y
   difuminar/pixelar (v0.2.9), el 7z como carpeta y el visor
   ICO (v0.3.0) y los álbumes en Imágenes/Videos con favoritos
   al inicio (v0.3.1), la lista que recuerda dónde estabas
   (v0.3.2) y el paquete seguro de la auditoría: accesibilidad,
   iconos WebP y miniaturas desde MediaStore (v0.3.3).

La APK va firmada con una llave **debug de la máquina de píxel**, solo
para probar. No es la firma de tienda; la versión de publicación se
firmará con tu keystore, como siempre.

## Cómo probar cada función (en este orden)

000000000000000. **Paquete seguro (v0.3.3):** abre **Imágenes**
   y **Videos** en álbumes y en cuadrícula: las portadas y
   miniaturas deben aparecer igual o más rápido que antes, sin
   huecos ni fotos cambiadas; baja rápido y regresa arriba.
   Abre una foto, un video, una canción, un txt y un PDF:
   todo debe abrir como siempre (la frontera nueva no cambia
   nada visible). Mira el **icono de Pluma** en tu pantalla de
   inicio y el logo dentro de la app: deben verse igual que
   antes, sin borde blanco nuevo ni pixelado. Si tienes
   TalkBack, actívalo un momento y toca los botones de arriba
   (volver, cuadrícula/lista, ordenar), una categoría y un
   álbum: debe decirte qué es cada cosa en español.

00000000000000. **La lista recuerda tu lugar (v0.3.2):** en
   **Imágenes** (o en una carpeta larga) baja bastante, hasta
   fotos de hace meses. Mantén presionada una para entrar a
   **selección múltiple**: la lista debe quedarse donde
   estabas, sin brincar arriba. Marca y desmarca varias,
   cancela con **✕** o con atrás: sigues en el mismo archivo.
   Toca una foto para abrir el **visor**, desliza varias fotos
   adelante y regresa: la lista debe quedar en la última foto
   que viste, no en la primera ni en la que abriste. Repite
   con un **video** (avanza al siguiente y regresa), una
   **canción**, un **txt/PDF** y un **APK** (entra al
   instalador y regresa sin instalar). Entra a un **álbum**,
   baja, regresa a la cuadrícula de álbumes: debe quedar en
   ese álbum. Con Pluma abierta en una lista, descarga o
   copia un archivo nuevo de ese tipo: aparece arriba sin
   moverte de tu archivo. Por último, borra a la papelera el
   archivo donde estabas parado: debes quedar en el vecino
   siguiente, no al principio.
0000000000000. **Álbumes y favoritos (v0.3.1):** entra a
   **Imágenes**: debe salir la cuadrícula de álbumes de 3
   columnas, primero **«Todas»** con el total y luego tus
   carpetas con portada, nombre y conteo, ordenadas por
   actividad reciente (la carpeta con la foto más nueva,
   arriba). Toca un álbum (p. ej. Camera): se abren solo sus
   fotos, con el nombre del álbum arriba; desliza en el visor
   y comprueba que se queda dentro del álbum, busca algo con
   el cuadro de búsqueda y vuelve con **←** o **«← Álbumes»**.
   Marca una foto con **⋮ → «🤍 Marcar como favorito»** y otra
   desde el **corazón 🤍 del visor** (debe llenarse ❤️): al
   volver a álbumes debe aparecer **«❤️ Favoritos»** después
   de «Todas», y en **Inicio** la sección **«❤️ Favoritos» al
   principio**, antes de Categorías; ábrela y comparte o abre
   desde ahí. Haz lo mismo en **Videos**: álbumes con **▶** en
   la portada, primero **«Todos»**, un video favorito debe
   crear su álbum **«❤️ Favoritos»** y el reproductor debe
   pasar al siguiente video del álbum. Prueba el alternador
   **«☰ Todas/Todos en lista»**: vuelve la lista con pestañas
   por carpeta; cierra y reabre Pluma y comprueba que recuerda
   tu elección en cada categoría. Por último, renombra un
   favorito desde Pluma: debe seguir marcado ❤️ con su nombre
   nuevo.
000000000000. **7z e ICO (v0.3.0):** descarga
   `pluma-prueba-7z-contrasena.7z` y tócalo en **Descargas**:
   debe pedir la contraseña antes de mostrar nada (nombres
   cifrados); escribe una mala primero (avisa «Contraseña
   incorrecta») y luego **pluma123**: se abre como carpeta
   con `hola-pluma.txt` y `pluma-logo.png`. Toca **Extraer
   aquí**: deben salir los dos archivos junto al 7z, sin
   sobrescribir si ya existían («nombre (1)»). Si tienes un
   `.7z` tuyo sin contraseña, ábrelo igual. Luego descarga
   `pluma-prueba-icono.ico` y tócalo: debe verse el logo a
   pantalla completa en el visor; haz pellizco para zoom y
   toca **ℹ️ Info**: debe listar los tamaños del icono
   (16×16 a 256×256). En **Imágenes** el icono también
   aparece con su miniatura.
00000000000. **Editor de imágenes (v0.2.9):** abre una foto en
   el visor y toca **✏️ Editar** (o **⋮ → Editar aquí** en la
   lista). Prueba **✂️ Recortar**: arrastra esquinas y lados,
   cambia entre Libre/1:1/4:3/16:9 y **✓ Aplicar recorte**.
   Con **✏️ Pluma** dibuja algo, cambia color y grosor. Con
   **💨 Difuminar** y **🧩 Pixelar** pinta sobre un texto de
   una captura: debe dejar de leerse. Prueba **↩️/↪️** y
   **⋮ → Reiniciar a la original**. Toca **Guardar**: debe
   avisar «Copia guardada ✓» con el nombre «…-editada» junto
   a la original, sin tocarla; ábrela o compártela desde el
   aviso y comprueba que lo difuminado/pixelado sigue tapado
   en el archivo. Sal con cambios sin guardar: debe pedir
   confirmación.
0000000000. **Visor de imágenes (v0.2.8):** entra a **Imágenes** y
   toca una foto: debe abrir a pantalla completa con su nombre
   y el contador «N de total». Desliza a izquierda y derecha:
   pasas a la foto siguiente/anterior de la lista. Entra a una
   pestaña de carpeta (p. ej. Camera) y desliza: debe quedarse
   dentro de esa carpeta. Prueba **pellizco** para acercar,
   arrastrar ampliada para moverte, **doble toque** para
   acercar/alejar y toque simple para ocultar los controles.
   Si tienes un GIF, debe animarse. Toca **ℹ️ Info**: dimensiones,
   tamaño y fecha (y cámara/ubicación si la foto los trae).
   Prueba **🔄 Girar**, **📤 Compartir** y **🖼️ Fondo**. Con una
   foto de prueba que no te importe, **🗑️ Borrar**: pide
   confirmación, va a la papelera y pasas a la siguiente foto;
   luego restáurala desde la Papelera para comprobar.
000000000. **Pestañas por carpeta (v0.2.7):** entra a **Videos**:
   bajo el buscador deben verse las pestañas «Todo» y tus
   carpetas con video (Camera, Download, Instagram…), cada una
   con su conteo. Toca una: la lista se filtra a esa carpeta y
   el subtítulo dice cuántos hay ahí; toca **«Todo»** para
   volver. Repite en **Imágenes** y en **Audio** (ahí debe
   salir tu carpeta de FLAC); en Audio, dentro de una pestaña,
   toca una canción y comprueba que siguiente/anterior se
   quedan en esa carpeta, y busca un nombre sin marcar «todo
   el almacenamiento»: debe buscar solo en la pestaña activa.
   Cambia a cuadrícula y de orden dentro de una pestaña: se
   conserva el filtro. Con Pluma abierta en una pestaña, copia
   o descarga un archivo nuevo de ese tipo: la pestaña y su
   conteo se ponen al día solos.
00000000. **Lector de texto arreglado + sin rutas (v0.2.6):**
   primero abre un `.txt` cualquiera: debe abrir dentro de
   Pluma con su subtítulo de líneas/palabras, **sin cerrarse**
   (ese era el fallo). Repite con un `.md`, un `.json` y un
   código (`.kt`/`.html`). Luego entra a la entra a la
   categoría **APK**: cada APK debe decir solo su tamaño y su
   tiempo («4.0 MB · hace 1 min»), **sin** «· /Download» al
   final. Revisa lo mismo en **Imágenes**, **Recientes**,
   **Archivos grandes**, buscando algo y en cuadrícula. En la
   **Papelera** solo debe decir «Borrado hace…», sin «Estaba
   en…»; esa ruta sigue en **⋮ → Detalles** y en el menú de
   restaurar.
0000000. **Tiempo de modificación (v0.2.5):** entra a la
   categoría **APK**: cada APK debe decir su tamaño, su tiempo
   («recién» en el que acabas de descargar, «hace 1 hora»,
   «hace 3 horas»…) y su carpeta, como en Files de Google.
   Revisa lo mismo en una carpeta, en **Recientes**, en
   **Archivos grandes**, buscando algo y en la vista en
   cuadrícula (ahí va tamaño · tiempo, sin ruta). Borra un
   archivo de prueba y entra a la **Papelera**: debe decir
   «Borrado recién · Estaba en …». En **⋮ → Detalles** sigue la
   fecha exacta con hora.
000000. **Lector de texto/código y PDF (v0.2.4):** en
   **Documentos** o en una carpeta toca un `.txt` o un `.md`:
   debe abrirse dentro de Pluma (el Markdown en vista legible;
   **⋮ → Ver texto crudo** para el original con números de
   línea). Toca un archivo de código (`.kt`, `.html`, `.json` o
   el que tengas): monoespaciada, números de línea y colores de
   sintaxis; desplaza de lado si las líneas son largas o activa
   **⋮ → Ajuste de línea**. Prueba **A−/A+**, sal y vuelve a
   entrar: el tamaño se recuerda. Toca **🔍**, busca una palabra
   que se repita: deben resaltarse las coincidencias con conteo
   «1/N» y saltar con **↓/↑**; cierra con **✕**. Si tienes un
   `.txt` viejo en español (Latin-1) o un `.log` grande, ábrelo:
   los acentos deben verse bien y el subtítulo dice líneas,
   palabras y codificación. Luego toca un **PDF**: páginas al
   desplazar, **pellizco** para zoom, **doble toque** para
   acercar/alejar, **🔢** para ir a una página; sal a la mitad y
   vuelve a abrirlo: debe continuar en tu página. Si tienes un
   PDF con contraseña, debe avisar en español y ofrecer otra
   app. En ambos lectores prueba **⋮ → Compartir** y **Abrir con
   otra app**.
00000. **Música (v0.2.3):** entra a **Audio** y toca un **FLAC**
   de Molotov (o busca «molotov» y toca una): debe sonar dentro de
   Pluma con su portada, título y artista. La primera vez Android
   puede pedir permiso de notificaciones: concédelo para ver los
   controles en la notificación. Prueba pausa, siguiente/anterior,
   mover la barra de progreso, aleatorio 🔀, repetir 🔁/🔂 y la
   velocidad. Sin pausar, **apaga la pantalla**: debe seguir
   sonando; enciéndela y pausa/salta desde la notificación o la
   pantalla de bloqueo. Abre otra app (WhatsApp) con la música
   puesta: sigue. Regresa a Pluma y navega a otra carpeta: abajo
   debe verse el **mini-reproductor** con pausa, siguiente y ✕;
   tócalo para volver a la pantalla completa. Desconecta los
   audífonos sonando: debe pausarse sola. Abre un video con la
   música puesta: la música se pausa. Al terminar una canción
   sigue la siguiente de la lista. Si tienes un **WMA** u otro
   formato raro, debe avisar en español y ofrecer otra app.
000. **Categorías al instante (v0.2.2):** cierra la app por
   completo (quítala de recientes) y ábrela en frío. Sin esperar
   nada, entra directo a **Videos**: la lista debe aparecer al
   instante con su conteo real en el subtítulo, sin el mensaje
   «Escaneando tu almacenamiento por primera vez…» ni «0
   elementos». Repite en frío con **Imágenes** (la más grande),
   **Audio**, **Documentos**, **Descargas** y **APK**. Dentro de
   una categoría prueba tocar un archivo (video → reproductor,
   APK → instalador), selección múltiple y compartir: todo igual
   que antes. Si te quedas unos segundos en la categoría, cuando
   el escaneo de fondo termine la lista puede ajustarse sola si
   había archivos sin indexar, sin saltar el scroll.
0000. **Auto-actualización (v0.2.2):** deja Pluma abierta en la
   categoría **APK**, baja un poco la lista (para notar si salta
   el scroll) y, sin cerrar Pluma, compila o copia un APK nuevo a
   `Download` (por ejemplo el de Asiste, o copia uno existente con
   otro nombre). En unos segundos el APK nuevo debe **aparecer
   solo** en la lista, sin que el scroll salte ni se pierda una
   selección que tuvieras. Vuelve al Inicio: el conteo de **APK**
   debe haber subido solo. Repite dejando Pluma en la carpeta
   **Download** y en **Recientes**. Si copias muchos archivos de
   golpe, la lista se actualiza una vez que terminan de llegar,
   no archivo por archivo.

00. **Instalar un APK (v0.2.1):** entra a la categoría **APK** (o a
   **Download**) y toca un `.apk` que ya tengas, por ejemplo una
   versión anterior de Pluma Files. La primera vez debe salir el
   aviso en español para permitir instalar desde Pluma Files: toca
   **Ir a Ajustes**, activa «Permitir desde esta fuente» y regresa;
   el instalador de Android debe abrirse solo (puedes cancelar la
   instalación ahí). Toca el mismo APK otra vez: ahora el
   instalador debe abrir directo. Prueba también **⋮ → Instalar**, y
   si tienes un archivo `.apk` dañado o renombrado que no sea APK,
   debe avisar «APK dañado o no válido» sin abrir nada.

0. **Reproductor interno (v0.2.0):** entra a **Videos** y toca un
   video: debe reproducirse dentro de Pluma. Prueba pausa, barra de
   progreso, doble toque a la derecha/izquierda (±10 s), velocidad,
   pantalla completa (⛶) y siguiente/anterior. Si tienes un **MKV**
   (ideal con subtítulos o varios audios), ábrelo y prueba
   **🎧 Audio** y **💬 Subtítulos**. Sal a la mitad, vuelve a abrir
   el mismo video: debe continuar donde ibas («Continuando donde
   ibas»). El menú **⋮ → Abrir con otra app** sigue ahí por si un
   códec raro no abre aquí.
1. **Elegir destino del ZIP (v0.1.12):** en **Imágenes** selecciona
   2-3 archivos, toca **Comprimir**: el diálogo debe mostrar
   «Guardar en: …». Toca **Cambiar carpeta…**, entra a **Download**
   (o crea una carpeta), toca **Guardar aquí** y confirma con
   **Comprimir**: el aviso debe decir que quedó en Download y el
   ZIP debe estar ahí. Repite desde el menú **⋮ → Comprimir en
   ZIP** de un archivo, y prueba cancelar el selector: debe volver
   al diálogo con el destino anterior. Si repites el mismo nombre,
   se guarda como «nombre (1).zip», sin sobrescribir.
2. **Imágenes sin miniaturas (v0.1.11):** entra a **Imágenes** y
   comprueba que ya no aparecen archivos de `/Pictures/.thumbnails`
   ni `/Movies/.thumbnails`, y que el conteo del Inicio coincide
   con el subtítulo de la lista (será menor que los 37579 de
   antes). En **Almacenamiento interno → Pictures** la carpeta
   `.thumbnails` sigue visible si entras a mano.
3. **Inicio y Audio (correcciones v0.1.10):** cierra la app por
   completo y ábrela en frío: los conteos de categorías deben verse
   **al instante**. Entra a **Audio**: el subtítulo debe decir su
   conteo real (~1119), no el de otra pantalla. Ahí mismo busca
   «molotov» **sin marcar** «Buscar en todo el almacenamiento»:
   deben salir los 2 FLAC de Molotov de tu música. Repite marcando
   la casilla: mismos resultados, subtítulo «Resultados en todo el
   almacenamiento». (Referencia v0.1.8 en tu Motorola: Imágenes
   37564, Videos 960, Audio 1119, Documentos 784, Descargas 178,
   APK 26; pueden variar un poco al principio por el índice de
   Android y emparejarse solos en unos segundos.)
4. **Carpetas:** entra a **Almacenamiento interno → DCIM → Camera**.
   Prueba lista/cuadrícula (▦), orden por fecha (⇅) y las migas de pan.
5. **Compartir (lo nuevo):** en Camera, toque largo en una foto,
   selecciona 2 o 3 y toca **Compartir** → mándalas a un chat de
   WhatsApp o a tu correo. También prueba el menú **⋮ → Compartir**
   de un solo archivo, y compartir un FLAC de tu carpeta de música.
6. **Buscar:** toca el cuadro «Buscar archivos…» arriba de la tarjeta de
   almacenamiento en Inicio, busca parte del nombre de una canción con
   «Buscar en todo el almacenamiento» activado. El mismo cuadro está
   bajo el encabezado en carpetas, categorías, Recientes, Archivos
   grandes y Papelera.
7. **Copiar/mover/renombrar:** crea una carpeta de prueba con ＋,
   copia un archivo ahí, renómbralo, muévelo de vuelta.
8. **Papelera:** borra el archivo de prueba, toca **Deshacer** y
   comprueba que volvió. Bórralo otra vez y restáuralo desde
   **Inicio → Papelera**. Al final, vacía la papelera si quieres.
9. **Recientes y grandes:** entra a ambos accesos y confirma que los
   archivos tienen sentido.
10. **Tema:** ☀️/🌙 en Inicio, prueba oscuro y claro.
11. **Vista previa:** toca una imagen y un archivo de texto.
12. **ZIP/RAR:** toca un `.zip` y un `.rar` para verlos como carpeta;
    extrae uno «aquí» y otro «en carpeta nueva». Luego selecciona 2-3
    archivos, toca **Comprimir**, y abre el ZIP creado para comprobarlo.
13. **Contraseña:** abre un ZIP o RAR con contraseña que tengas: debe
    pedirla, aceptar la correcta, y si pones una mala debe decir
    «Contraseña incorrecta» y dejarte reintentar. Prueba también
    extraer directo desde el menú ⋮ sin abrirlo antes.

Si algo falla, manda captura tal cual y dime en qué paso.

## Limitaciones honestas de la v0.3.3

- **Paquete seguro sin probar aún en el teléfono (v0.3.3).**
  Se verificó aquí: pruebas Kotlin en JVM, tests Rust,
  badging/permisos/firma/zipalign del APK final, dex y
  manifiesto. En esta máquina no hay emulador ni KVM, así que
  el arranque y la navegación reales los confirma Kevin en su
  Motorola. Las miniaturas de MediaStore dependen de que
  Android haya indexado el archivo; si no, Pluma decodifica
  como antes. La caché de portadas vive en la caché de la app
  (Android puede borrarla si falta espacio; se regenera sola).

- **Álbumes y favoritos sin probar aún en el teléfono
  (v0.3.1).** Los álbumes se arman en Kotlin agrupando la
  lista que ya traían MediaStore/escaneo Rust (sin motor
  nuevo): con 30 mil imágenes agrupar es rápido y las
  portadas son miniaturas muestreadas con caché, pero la
  fluidez real de la cuadrícula y que el orden por actividad
  reciente te convenza lo confirma Kevin en su Motorola. La
  vista de álbumes y la de Favoritos van con captura de error
  y aviso en español en vez de cierre. Los favoritos se
  guardan por ruta en las preferencias locales: si mueves o
  renombras un favorito **desde otra app**, Pluma no se entera
  y la marca se limpia sola al cargar (el archivo no se toca);
  desde Pluma sí se conserva. Si mandas un favorito a la
  papelera y abres Favoritos o reinicias la app antes de
  restaurarlo, la marca se limpia igual; deshacer al momento
  sí la conserva. El álbum «Favoritos» solo aparece si hay
  favoritos de ese tipo (fotos en Imágenes, videos en
  Videos); un favorito de otro tipo (PDF, APK…) vive en la
  lista de Favoritos de Inicio.
- **7z e ICO sin probar aún en el teléfono (v0.3.0).**

- **7z e ICO sin probar aún en el teléfono (v0.3.0).** El 7z
  se lee/extrae con `sevenz-rust2` 0.28 (Apache-2.0) solo con
  LZMA/LZMA2/BCJ/Delta y AES-256: un 7z creado con BZIP2,
  PPMD o ZSTD (raros; 7-Zip usa LZMA2 por defecto) avisa en
  español y se abre con otra app. No se crea 7z, como RAR.
  La verificación de contraseña lee la primera entrada si
  pesa hasta 32 MB; si es enorme, se confirma al extraer.
  Tests Rust con 7z generado en el propio test: sin
  contraseña, con contraseña y nombres visibles, con nombres
  cifrados y con ruta peligrosa. El ICO se parsea en Kotlin
  (PNG o BMP/DIB 1/4/8/16/24/32 bpp con máscara AND) y se
  muestra el tamaño mayor; no se edita. La confirmación es
  de Kevin con los archivos de prueba en su Motorola.

- **Editor de imágenes, sin probar aún en el teléfono
  (v0.2.9).** Trabaja sobre una copia en memoria con
  muestreo a ≤3072 px por lado y ≤12 megapíxeles: una foto
  enorme se guarda a ese tamaño máximo, no a su resolución
  completa (se ve igual en pantalla y al compartir; si
  necesitas el original intacto, sigue ahí sin tocar). El
  deshacer guarda hasta 12 pasos. GIF/HEIC/AVIF/BMP se
  editan desde el primer cuadro y la copia sale JPG. No hay
  selector de carpeta al guardar en esta versión: la copia
  queda junto a la original, como se documentó. La
  confirmación es de Kevin en su Motorola: recorte con
  proporciones, pluma, difuminar/pixelar sobre un texto y
  comprobar que en la copia guardada no se lee, deshacer/
  rehacer y salir sin guardar.

- **Visor de imágenes: cerraba al abrir en v0.2.8,
  corregido en v0.2.9.** La galería completa viajaba en el
  Intent y reventaba el límite Binder con 30,457 fotos;
  ahora se entrega en memoria y el Intent solo lleva el
  índice (igual en el reproductor de video). Pendiente la
  confirmación de Kevin abriendo webp/jpg/png desde
  Imágenes. Decodifica Android con muestreo Decodifica Android con muestreo a ~2048 px por
  lado (máx. ~6 megapíxeles en memoria, vecinas precargadas,
  máximo 3 decodificadas): el zoom máximo es 5× sobre esa
  versión muestreada, no sobre el original completo. HEIC/AVIF
  dependen de que el teléfono los decodifique; si no, aviso en
  español con «Abrir con otra app». El SVG se abre con otra
  app. Girar es solo visual: no modifica el archivo. La
  confirmación es de Kevin en su Motorola: deslizar dentro de
  una pestaña, zoom/pellizco, GIF animado, Info/EXIF, fondo de
  pantalla y borrar a la papelera pasando a la siguiente.
- **Pestañas por carpeta, sin probar aún en el teléfono
  (v0.2.7).** Salen de la lista de la categoría (MediaStore al
  instante + reconciliación Rust), así que una carpeta con
  contenido solo sin indexar puede aparecer un instante después,
  cuando el escaneo termina. La confirmación es de Kevin en
  Videos/Imágenes/Audio comparando con Files: pestañas, conteos,
  filtro, búsqueda local y cola dentro de la pestaña.
- **Arreglo del lector de texto, sin probar aún en el
  teléfono (v0.2.6).** La causa (conteos `UInt` pasados a
  `NumberFormat`, que no los acepta como número) está
  reproducida y corregida aquí, y el lector ahora captura
  cualquier fallo al abrir/mostrar y avisa en español en vez
  de cerrar. La confirmación es de Kevin abriendo un `.txt`,
  un `.md` y un código en su Motorola.
- **Sin rutas en listas, sin probar aún en el teléfono
  (v0.2.6).** El cambio es solo de subtítulo: ninguna lista
  muestra la ruta del archivo; la ruta completa sigue en
  Detalles y en el menú de restaurar de la Papelera. La
  confirmación visual es de Kevin en su Motorola.
- **Tiempo relativo confirmado en el teléfono (v0.2.5).**
  Kevin lo vio en la categoría APK («hace 1 min», «hace
  8 min», «hace 1 hora»…) en su captura del 2026-12-15.
  El formato («recién», «hace X min/horas/días», «ayer», fecha
  corta desde una semana) está probado con casos calculados; la
  confirmación visual es de Kevin comparando con Files en su
  Motorola. Dentro de un ZIP/RAR no hay fecha por entrada, así
  que ahí solo se ve el tamaño.
- **Lector de texto/PDF sin probar aún en el teléfono
  (v0.2.4).** El motor Rust de texto (codificación UTF-8/UTF-16/
  Latin-1, límite de 2 MB con recorte en salto de línea, conteos
  y búsqueda con línea/columna) trae tests propios; la
  confirmación es de Kevin abriendo un código, un Markdown y un
  PDF reales en su Motorola. Es **solo lectura** a propósito: no
  edita archivos. El resaltado de sintaxis es ligero (un paso de
  regex, sin librería) y se apaga en textos de más de 250 000
  caracteres para no frenar la pantalla; la búsqueda resalta
  hasta 1000 coincidencias. El PDF usa `PdfRenderer` de Android:
  no abre PDF con contraseña (avisa y ofrece otra app) y el zoom
  máximo es 4× con renderizado por página visible.
- **Reproductor de música sin probar aún en el teléfono
  (v0.2.3).** Reutiliza el núcleo ExoPlayer/Media3 1.8.0 ya
  integrado (sin módulos nuevos: la MediaSession y la
  notificación son de la plataforma Android), así que el
  crecimiento es mínimo. La confirmación es de Kevin con un FLAC
  real: portada/metadatos, segundo plano con pantalla apagada,
  controles en notificación y mini-reproductor. Códecs sin
  decodificación en el teléfono (p. ej. WMA) dan aviso en español
  con «Abrir con otra app», a propósito sin decodificadores por
  software. Si se niega el permiso de notificaciones, la música
  suena igual pero Android no muestra los controles. Para Play
  Store, el servicio en primer plano `mediaPlayback` exigirá su
  declaración en Play Console, como los demás permisos.

- **Categorías al instante sin probar aún en el teléfono
  (v0.2.2).** La lista sale de MediaStore con la misma selección
  que el conteo rápido; la confirmación en frío es de Kevin en su
  Motorola. Como el conteo rápido, la lista inicial puede diferir
  un poco del escaneo (archivos sin indexar, `.nomedia`, tipos
  clasificados distinto por Android como `.md`/`.json` o `.svg`):
  al terminar el escaneo Rust, la categoría se reconcilia sola en
  su sitio. **Recientes** y **Archivos grandes** siguen saliendo
  del índice escaneado, así que en frío pueden tardar unos
  segundos la primera vez. La auto-actualización depende de que
  Android avise del cambio en su índice: un archivo en carpeta
  `.nomedia` o de tipo que Android no indexa puede tardar hasta
  el siguiente re-escaneo con freno o hasta volver a la app; y
  si un archivo se borra desde otra app, puede verse un instante
  de más hasta que el re-escaneo reconcilia.
- **Instalador de APK sin probar aún en el teléfono (v0.2.1).** El
  flujo sigue la ruta estándar de Android (intent `ACTION_VIEW` con
  MIME `application/vnd.android.package-archive`, URI segura del
  proveedor propio y permiso de lectura temporal) y la guía de
  «instalar apps desconocidas» con reintento al volver de Ajustes;
  la confirmación es de Kevin en su Motorola. Ojo: para publicar en
  Google Play, el permiso `REQUEST_INSTALL_PACKAGES` también exige
  declaración y justificación en Play Console, igual que el de
  acceso a todos los archivos.
- **Reproductor sin probar aún en el teléfono.** ExoPlayer
  (Media3 1.8.0, solo el núcleo) se integró en la ruta manual
  descargando los AAR oficiales de Google/Maven Central con
  verificación SHA-1 (`fetch-media3.sh` los baja; con Gradle no
  hace falta) y recortando con R8 sin ofuscar. La confirmación de
  que un MKV real reproduce con sus pistas es de Kevin en su
  Motorola. Códecs que el teléfono no decodifica por hardware
  (p. ej. algunos DTS/TrueHD o video exótico) darán aviso en
  español con opción de abrir con otra app: no hay decodificadores
  por software a propósito, para no inflar la app.
- **Pantalla en Kotlin con vistas, sin Jetpack Compose.** El plan era
  Compose, pero en la máquina de píxel el daemon de Gradle muere por RAM
  y la APK se ensambla con la ruta manual (aapt2 + kotlinc + d8), que no
  soporta Compose sin inflar el proceso. El aspecto sigue la maqueta
  (azul marino del logo, tarjetas, categorías), pero no es Compose.
  Migrar a Compose queda para cuando se compile con Gradle en tu PC.
- La v0.1.4 quedó confirmada en el Motorola de Kevin (2026-12-15):
  abre, el encabezado ya no se encima, la contraseña RAR incorrecta se
  rechaza con aviso y con la correcta abre el contenido, y el logo salió
  del ZIP de prueba con contraseña. De esa prueba salieron los dos
  ajustes visuales de la v0.1.5 (botones de extraer parejos y cuadro de
  búsqueda en Inicio) y de la v0.1.6 (iconos de arriba más grandes,
  cuadro de búsqueda en todas las ventanas y logo sin esquinas blancas
  con borde blanco) y la v0.1.7 (borde blanco solo en el logo interno,
  icono de la app sin borde), aún sin confirmar en el teléfono. Pendiente de su
  prueba: compartir archivos (confirmado por Kevin el 2026-12-15:
  compartió una foto de Imágenes a WhatsApp sin problema; la
  v0.1.10 quedó aprobada en su Motorola, con búsqueda local/global
  y conteos corregidos). ZIP/RAR y contraseña además están
  verificados con tests (crear/listar/extraer, colisión de nombres, zip
  slip, RAR real, ZIP AES y ZipCrypto, RAR con nombres cifrados).
- ZIP con métodos raros (bzip2, lzma, zstd dentro del ZIP) no se extrae:
  solo store/deflate, que es lo que usa casi todo. RAR sí va completo
  (RAR4/RAR5, sólido, multivolumen) vía la librería UnRAR de RARLAB.
- Licencias nuevas: crate `zip` MIT; crate `unrar` MIT/Apache, con el
  código UnRAR de RARLAB bajo su licencia (permite manejar RAR, no
  crearlos).
- El índice de búsqueda/categorías vive **en memoria**: al cerrar la app
  se vuelve a escanear al abrir (en segundo plano, sin congelar). Los
  conteos del Inicio ya no esperan ese escaneo (v0.1.9: MediaStore +
  caché guardada), pero el conteo rápido puede diferir un poco del
  escaneo si Android no ha indexado algo o clasifica distinto un tipo
  (`.md`, `.json`, carpetas `.nomedia`); el escaneo lo corrige al
  terminar.
- Compartir carpetas no se puede (Android comparte archivos); tampoco
  hay todavía duplicados ni doble panel: eso es Fase 2.
- Android protege `Android/data` y `Android/obb` de otras apps: esas
  carpetas muestran aviso de que no se pudieron abrir. Es normal.
- El progreso de copia es indeterminado (no muestra porcentaje).
- Solo arm64 y Android 11+. La firma es debug, no de tienda.

## Cómo está hecho

| Pieza | Tecnología | Versión |
|---|---|---|
| Pantalla | Kotlin (vistas, sin Compose en v0.1) | 2.3.20 |
| Motor | Rust (+ crates zip/unrar) | 1.100.1 |
| Puente Rust ↔ Kotlin | UniFFI (Mozilla) + JNA | 0.33.0 / 5.19.1 |
| Compilar Rust para Android | cargo-ndk + NDK | 4.1.2 / 28.2.13676358 |
| Proyecto Android | Gradle + Android Gradle Plugin | 8.14.3 / 8.13.1 |
| Reproductor de video | ExoPlayer (Media3, solo núcleo) | 1.8.0 |
| Android | compile/target 35, mínimo 30 (Android 11) | — |

Estructura:

```
v0.1/
├── app/src/main/java/com/plumafiles/app/
│   ├── MainActivity.kt     ← pantallas y navegación
│   ├── PlayerActivity.kt   ← reproductor de video (ExoPlayer)
│   ├── Music.kt            ← reproductor de música + servicio
│   ├── Reader.kt           ← lector texto/código (Rust) y PDF
│   ├── ImageViewer.kt      ← visor de imágenes (zoom, EXIF)
│   ├── ImageEditor.kt      ← editor (recorte, pluma, difuminar/pixelar)
│   ├── FileUtils.kt        ← compartir, abrir, tipos, formatos
│   └── PlumaProvider.kt    ← URIs seguras para compartir/abrir
├── app/src/main/java/uniffi/pluma_core/pluma_core.kt  ← puente generado (no editar)
├── app/src/main/jniLibs/arm64-v8a/libpluma_core.so    ← motor Rust compilado
├── rust/pluma-core/                                   ← código fuente Rust
├── build-rust.sh                                      ← regenera .so y puente
└── fetch-media3.sh                                    ← baja Media3 (ruta manual)
```

El `.so` y el puente Kotlin ya van dentro del proyecto, así que compilar
la app **no** requiere tener Rust instalado.

## Cómo compilar (si algún día quieres, en tu PC)

1. Descomprime el ZIP en una carpeta nueva.
2. Abre la carpeta con **Android Studio** y deja que sincronice Gradle
   (descarga dependencias la primera vez; necesita internet solo para eso).
3. Menú **Build → Build App Bundle(s) / APK(s) → Build APK(s)**.
   La APK queda en `app/build/outputs/apk/debug/`.

Solo si cambias el código Rust necesitas además Rust + cargo-ndk + NDK
y correr `./build-rust.sh` (en Windows, los mismos comandos desde
`rust/pluma-core`; píxel te guía paso a paso llegado el caso).

## Historial

- **v0.3.27:** ecualizador corregido tras prueba real de
  Kevin en su Motorola («el balance lo muevo todo hacia
  un lado o el otro y se sigue escuchando al centro»,
  «preamp y apenas se nota»). Causa raíz: la salida
  float encendida hacía que `DefaultAudioSink` de
  Media3 excluyera el `AudioProcessor` del usuario de
  la cadena para PCM de alta resolución (FLAC 24 bits),
  así que el motor Rust nunca recibía el audio en esos
  archivos. Arreglo: salida float apagada a propósito;
  cadena conversor a 16 bits → ecualizador Rust, que
  ahora procesa siempre. Revisión completa del EQ
  (cadena, parámetros en vivo, balance, preamp, bandas,
  tono, ancho, limitador, preajustes, bypass y
  persistencia): bandas Q 1.05 → 0.85, techo del
  limitador 0.89 → 0.97 para proteger solo picos,
  preajustes aplicando tono/estéreo al instante sin
  recrear la pantalla y estado real del motor visible
  en el encabezado del ecualizador. Pruebas nuevas:
  balance extremo silencia el otro canal con ancho
  0/100/200 y ganancia RMS del preamp +6/+12 dB con y
  sin limitador. Gemini consultado: 402 sin cuota. Sin
  skill de DSP/audio en el catálogo; no se instaló
  nada. Controles: lírica a la esquina superior
  derecha de la carátula, cola junto al título y cinco
  controles centrados. Rust 66/66, Kotlin 206/206.
- **v0.3.26:** ecualizador con motor propio en Rust,
  pull-to-refresh y búsqueda en línea, pedidos por Kevin.
  Botón de ecualizador bajo los controles del reproductor
  y pantalla estilo promo con Poweramp como referencia de
  funciones: preamp, 10 bandas (31 Hz–16 kHz, ±12 dB),
  graves/agudos, balance, ancho estéreo, límite
  anti-saturación, curva en vivo con la misma matemática
  RBJ del motor, preajustes (Plano, Rock, Pop, Jazz,
  Clásica, Electrónica, Hip hop, Graves+, Agudos+, Vocal,
  Acústica) y personalizado persistido y en el respaldo.
  DSP propio en `eq.rs` sobre el PCM de ExoPlayer vía
  AudioProcessor y JNI directo sin copias: biquads,
  float, suavizado sin clics, limitador suave con techo
  blando (nunca pasa de 0 dBFS), bypass idéntico, todo
  PCM (8/16/24/32 bits y float) y paso directo sin tocar
  para lo que no sea PCM; salida float para FLAC 24 bits.
  Arrastrar hacia abajo desde arriba actualiza Inicio,
  categorías, carpetas, álbumes, Recientes, Grandes,
  Favoritos, Papelera, Duplicados y Mapa, con indicador
  turquesa «Suelta para actualizar», y el botón de
  refrescar del encabezado desaparece (la acción sigue
  para lector de pantalla). La búsqueda se escribe en el
  recuadro, sin diálogo, resultados en vivo con debounce,
  casilla «Buscar en todo el teléfono» marcada en Inicio
  y desmarcada en el resto, X que limpia/cierra teclado
  sin perder posición. Rust 64/64, Kotlin 204/204.
- **v0.3.25:** arquitectura por zonas, última entrega.
  Zona Comprimidos extraída de MainActivity a
  `ArchiveScreens.kt` (359 líneas, funciones de
  extensión; MainActivity 1,810 → 1,487) sin cambio
  visible: abrir ZIP/RAR/7z como carpeta, diálogo de
  contraseña, extraer aquí/en carpeta nueva con
  progreso, comprimir en ZIP eligiendo destino y nombre,
  detalles de elemento del comprimido. Contraseñas solo
  en memoria de sesión como siempre. Con esto termina el
  plan por zonas: AnalysisScreens (v0.3.20), SafeScreen
  (v0.3.20), HomeScreens (v0.3.21), ListScreens
  (v0.3.22), FileActions (v0.3.23), office.rs partido
  por formato (v0.3.24) y ArchiveScreens (v0.3.25).
  Rust 55/55, Kotlin 182/182.
- **v0.3.24:** Office partido por formato, variante B
  del experimento Harness² aprobado por Kevin. Dos
  variantes en copias separadas con la misma medición:
  A (extracción tal cual, 70 líneas cambiadas) dejaba a
  Excel y PowerPoint importando `hex_color` desde Word;
  B (base común rediseñada, 91 líneas) empató en
  pruebas Rust 55/55, compilación y tamaño del motor
  sin dependencias entre formatos. Kevin eligió B.
  `office.rs` de 3,408 líneas queda en `office.rs`
  (927) + `office_common.rs` (431) + `office_docx.rs`
  (732) + `office_xlsx.rs` (862) + `office_pptx.rs`
  (499); puente UniFFI idéntico, sin cambio visible.
  Queda zona: comprimidos. Rust 55/55, Kotlin 182/182.
- **v0.3.23:** arquitectura por zonas, cuarta entrega.
  Zona Acciones de archivo extraída de MainActivity a
  `FileActions.kt` (833 líneas, funciones de extensión;
  MainActivity 2,587 → 1,810) sin cambio visible:
  copiar/mover con selector de destino, renombrar, crear
  carpeta, papelera con deshacer/restaurar/vaciar y su
  índice, menús por archivo, selección múltiple con su
  barra, compartir, detalles, favoritos, abrir con otra
  app e instalador de APK. El estado sigue en
  MainActivity. Quedan zonas: comprimidos, y partir
  office.rs por formato. Rust 55/55, Kotlin 182/182.
- **v0.3.22:** arquitectura por zonas, tercera entrega.
  Zona Listas/álbumes/pestañas extraída de MainActivity a
  `ListScreens.kt` (1,580 líneas, funciones de extensión;
  MainActivity 4,105 → 2,587) sin cambio visible: filas y
  cuadrícula con miniaturas, pestañas por carpeta, álbumes
  de Imágenes/Videos, encabezado de lista con migas de
  pan, carga de listas y posición recordada (ancla de
  scroll). Los adaptadores de filas y álbumes pasan a
  clases propias que reciben la actividad (una clase
  interna no puede vivir en una función de extensión); el
  selector de destino usa el mismo adaptador de filas.
  Quedan zonas: Acciones de archivo, comprimidos, y partir
  office.rs por formato. Rust 55/55, Kotlin 182/182.
- **v0.3.21:** arquitectura por zonas, segunda entrega.
  Zona Inicio/Accesos/Ajustes extraída de MainActivity a
  `HomeScreens.kt` (537 líneas, funciones de extensión;
  MainActivity 4,596 → 4,105) sin cambio visible: cuerpo
  de Inicio (búsqueda, almacenamiento, favoritos,
  categorías, accesos, pie de versión) y ajustes con
  respaldo exportable y aviso de diagnóstico pendiente.
  El encabezado compartido sigue en MainActivity; en
  MainActivity solo quedan el estado del aviso de
  diagnóstico y el puente onActivityResult con Android.
  Quedan zonas: Listas/álbumes, Acciones de archivo,
  comprimidos, y partir office.rs por formato.
  Rust 55/55, Kotlin 182/182.
- **v0.3.20:** arquitectura por zonas, primera entrega
  (puntos 1 y 2 de la auditoría; Kevin dijo «de una vez» y
  se hace una zona por versión). Zona Duplicados + Mapa de
  espacio extraída de MainActivity a `AnalysisScreens.kt`
  (948 líneas, funciones de extensión; MainActivity
  5,494 → 4,596) sin cambio visible. Pieza «pantalla
  segura» común en `SafeScreen.kt`: video, visor, lector
  texto/PDF, Office, música y mini-reproductor abren por
  ella (lista en memoria, fallo al diagnóstico + aviso en
  español; el lector antes no tenía captura) y las barras
  del sistema de visor/editor/música/Office/video pasan
  por su ayuda protegida. Quedan zonas: Inicio/Accesos/
  Ajustes, Listas/álbumes, Acciones de archivo,
  comprimidos, y partir office.rs por formato.
  Rust 55/55, Kotlin 182/182.
- **v0.3.19:** letra sin marcas de metadatos, tras las
  capturas de Kevin (Hammerhead, Telephone Line, Golden):
  etiquetas LRC de metadatos (`[ti:]`, `[ar:]`, `[al:]`,
  `[by:]`, `[length:]`, `[re:]`, `[ve:]`…) fuera de la letra
  en todas las fuentes (`.lrc`, incrustada plana/sincronizada
  y SYLT; antes se colaban en la plana), `[offset:]` aplicado
  a todos los tiempos y líneas de romanización
  `[x-romanized-words:ms:texto]` sin marca cruda ni duplicar
  la línea limpia equivalente (si solo viene la romanizada,
  texto limpio con su tiempo). Corchetes legítimos de la
  letra (`[Coro]`, `[x2]`) se conservan. Rust 55/55,
  Kotlin 182/182.
- **v0.3.18:** paquete seguro de la auditoría elegido por
  Kevin: diagnóstico general de cierres compartible
  (puntos 4+16), respaldo exportable de favoritos y ajustes
  (5), mostrar/ocultar archivos ocultos (6), motor sin la
  feature `cli` de UniFFI, −342,720 bytes de `.so` (9),
  README corto + este historial aparte (10), medición de
  `opt-level = "z"` sin aplicar: −69,536 bytes más y
  benchmark de escaneo sin pérdida clara (12), y arranque
  en frío verificado perezoso con bandera MusicSession
  (15). APK 4,583,467 bytes, Rust 55/55, Kotlin 171/171.
- **v0.0.1-fase0 / v0.0.2-fase0:** prueba de motor. Mediciones reales en
  el Motorola de Kevin: DCIM/Camera 990 elementos, mediana 161.12 ms tras
  optimizar el listado en paralelo (antes 470.81 ms); música FLAC 247
  elementos, mediana 16.45 ms.
- **v0.1.0:** primer MVP real con todo lo de la maqueta y compartir.
  Probada en el Motorola de Kevin: inicio y conteos reales bien, pero el
  encabezado se encimaba con la barra de estado.
- **v0.1.1:** corrección del encabezado encimado (insets) en todas las
  pantallas. Sin cambios de funciones.
- **v0.1.2:** ZIP y RAR como carpeta, extraer aquí/en carpeta nueva con
  progreso y sin sobrescribir, crear ZIP desde selección. RAR solo
  lectura; contraseñas aún no. **No abría en el teléfono** (libc++ sin
  enlazar en el motor).
- **v0.1.3:** corrección urgente del cierre al abrir: libc++ enlazada
  estática en el motor y aviso en pantalla si algo nativo falla.
- **v0.1.4:** contraseña para ZIP (ZipCrypto y AES) y RAR (incluidos
  nombres cifrados), con diálogo, reintento y sin guardar la contraseña.
  Confirmada en el Motorola de Kevin.
- **v0.1.5:** ajustes visuales pedidos por Kevin: botones de extraer
  parejos (misma altura/ancho) y cuadro de búsqueda visible en Inicio
  arriba de la tarjeta de almacenamiento. Sin cambios de funciones.
- **v0.1.6:** ajustes visuales pedidos por Kevin: iconos del encabezado
  más grandes (área táctil 48dp), cuadro de búsqueda bajo el encabezado
  en carpetas, categorías, Recientes, Archivos grandes, Papelera y
  resultados (sin lupa suelta), y logo recortado sin esquinas blancas
  con borde blanco fino, también en el icono de la app. Sin cambios de
  funciones.
- **v0.1.7:** aclaración de Kevin: el borde blanco del logo es solo
  para el logo dentro de la app; el icono launcher queda sin borde
  (conserva el recorte sin esquinas blancas). Sin cambios de funciones.
- **v0.1.8:** nuevo eslogan elegido por Kevin: «Navega, ligero como
  una pluma». Sin cambios de funciones.
- **v0.1.9:** conteos de categorías al instante vía MediaStore
  (Imágenes/Videos/Audio de sus colecciones; Documentos/APK por MIME
  y Descargas por carpeta en MediaStore.Files) más caché persistente;
  refresco en segundo plano al volver al Inicio y con ContentObserver
  (con freno anti-batería). El escaneo Rust sigue de respaldo y sus
  conteos mandan al terminar. Sin permisos nuevos.
- **v0.1.10:** correcciones de las capturas de Kevin buscando
  «molotov» en Audio: subtítulo de categoría/Recientes/Grandes/
  Papelera con el conteo real de la lista (antes heredaba el de la
  pantalla anterior) y búsqueda local dentro de la ventana actual
  (antes en categorías buscaba en la raíz). Aviso «Sin resultados
  aquí» fuera de carpetas; casilla de todo el almacenamiento solo
  marcada por defecto en Inicio.
- **v0.1.11:** fuera las miniaturas de Android (carpetas
  `.thumbnails`) de listas y conteos de categorías, Recientes y
  Archivos grandes, en MediaStore y en el escaneo Rust (test nuevo);
  la búsqueda global también las excluye por compartir el índice, y
  la navegación por carpetas las sigue mostrando si se entra a
  mano. Conteos guardados de versiones anteriores se descartan.
- **v0.1.12:** elegir carpeta destino al comprimir en ZIP
  (diálogo con destino visible y botón Cambiar carpeta… que reusa
  el selector de copiar/mover; destino inicial carpeta actual o la
  del primer archivo en categoría/búsqueda; cancelar vuelve al
  diálogo; nunca sobrescribe, «nombre (1).zip»).
- **v0.2.0:** reproductor de video interno con ExoPlayer
  (Media3 1.8.0, solo núcleo, sin media3-ui ni dash/hls/rtsp):
  MP4/MKV/WebM/MOV/3GP/TS dentro de la app, controles en español,
  doble toque ±10 s, velocidad, pistas de audio y subtítulos,
  siguiente/anterior en la lista, memoria de posición y error en
  español con «Abrir con otra app». Integración en la ruta manual
  con AAR oficiales verificados por SHA-1 (`fetch-media3.sh`) y
  recorte R8 sin ofuscar: APK de 4.0 MB (antes 5.4 MB).
- **v0.2.1:** tocar un `.apk` (carpetas, categoría APK, búsqueda,
  Recientes o menú ⋮ → Instalar) abre el instalador del sistema
  (intent `ACTION_VIEW`, MIME de paquete Android, URI segura con
  permiso temporal). Permiso nuevo `REQUEST_INSTALL_PACKAGES`,
  solo para el APK que Kevin toque; si falta permitir «instalar
  apps desconocidas» para Pluma Files, guía en español a Ajustes y
  reintenta al volver. APK dañado/no válido se detecta antes con
  `getPackageArchiveInfo` y avisa en español; sin instalador en el
  teléfono, aviso claro en vez de pantalla muda.
- **v0.2.2:** categorías al instante sin esperar el escaneo
  (captura de Kevin: Videos en frío decía «0 elementos /
  Escaneando tu almacenamiento por primera vez…»). Las listas de
  Imágenes/Videos/Audio salen de sus colecciones MediaStore y
  Documentos/APK/Descargas de MediaStore.Files por MIME/carpeta,
  misma fuente que los conteos v0.1.9 y con el filtro
  `.thumbnails` de la v0.1.11; nombre/ruta/tamaño/fecha completos
  para miniaturas, orden, selección, compartir, reproductor e
  instalador. El escaneo Rust sigue detrás para búsqueda global,
  Recientes y Grandes, y al terminar reconcilia la categoría
  visible en su sitio conservando scroll y selección. Subtítulo
  con conteo real desde el inicio; si MediaStore falla o viene
  vacío teniendo conteo, aviso claro y comportamiento anterior.
  Descargas pasa a categoría (archivos directos en `Download/`,
  parejo con su conteo; subcarpetas vía Almacenamiento interno).
  Búsqueda local en categoría también usa MediaStore si el
  escaneo aún no termina.
  Auto-actualización de la ventana visible (categoría, carpeta,
  Recientes, Grandes) al detectar cambios vía ContentObserver
  MediaStore con debounce de 1.5 s: categoría se refresca desde
  MediaStore unido al escaneo conocido, carpeta se re-lista, y un
  re-escaneo Rust con freno (10 s, 30 s en Inicio, programado al
  expirar) reconcilia lo no indexado en su sitio conservando
  scroll y selección; conteos de Inicio al día y persistidos.
  También al volver a la app desde otra. Caso de Kevin: compilar
  el APK de Asiste y verlo aparecer solo en la categoría APK sin
  cerrar Pluma.
- **v0.2.3:** reproductor de música interno reutilizando
  ExoPlayer/Media3 del video (sin módulos nuevos). Tocar un audio
  (FLAC/MP3/AAC-M4A/OGG-Opus/WAV) en Audio, carpeta, búsqueda o
  Recientes lo reproduce dentro de Pluma; cola = lista visible en
  su orden, siguiente automática al terminar. Pantalla con
  portada incrustada o 🎵, título/artista/álbum de metadatos,
  progreso con búsqueda, aleatorio, repetir apagado/todo/una y
  velocidad. Segundo plano con servicio en primer plano
  `mediaPlayback` + MediaSession de la plataforma y notificación
  con controles (anterior/pausar/siguiente/cerrar), foco de audio
  y pausa al desconectar audífonos. Mini-reproductor al navegar
  por la app. Abrir un video pausa la música. Error de códec en
  español con «Abrir con otra app». Permisos nuevos:
  `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MEDIA_PLAYBACK`,
  `POST_NOTIFICATIONS` (pedido en contexto). Sin internet.
- **v0.2.4:** lector interno de texto/código con motor Rust
  nuevo (`text.rs`: detección UTF-8/UTF-16LE/BE/Latin-1 con
  Windows-1252 en el rango alto, límite de carga con recorte en
  salto de línea, conteo de líneas/palabras, búsqueda con
  línea/columna y offsets en caracteres; 9 tests nuevos, 31/31
  en total) y lector de PDF con `PdfRenderer` de Android.
  Tocar texto/código abre lector solo lectura: monoespaciada con
  números de línea, resaltado de sintaxis ligero por regex,
  Markdown legible con alternancia a crudo, ajuste de línea,
  tamaño de letra recordado, búsqueda con resaltado y saltos,
  compartir/abrir con otra app. Tocar un PDF abre visor con
  desplazamiento de páginas, zoom pellizco/doble toque, ir a
  página y memoria de última página; contraseña/dañado avisa en
  español. Menú ⋮: «Leer aquí» + «Abrir con otra app». Sin
  internet ni permisos nuevos.
- **v0.2.5:** tiempo de modificación relativo en español en el
  subtítulo de cada archivo, como Files de Google, pedido por
  Kevin comparando capturas. Formato: «recién» (<1 min), «hace
  X min», «hace 1 hora», «hace X horas», «ayer», «hace X días»
  (2–6) y fecha corta «12 dic 2026» desde una semana, con
  singular/plural correctos. En categorías, búsqueda, Recientes
  y Archivos grandes el subtítulo es tamaño · tiempo · ruta y la
  elipsis corta la ruta al final para no perder el tiempo en
  pantallas angostas; en carpetas tamaño · tiempo (antes fecha
  completa); en cuadrícula tamaño · tiempo sin ruta; las
  carpetas muestran «Carpeta · tiempo» también en el selector de
  destino; la Papelera usa la fecha de borrado guardada en su
  índice («Borrado hace… · Estaba en…», con «Borrado el 12 dic
  2026» para fechas). La fecha exacta sigue en Detalles y el
  orden por fecha no cambia. Dentro de ZIP/RAR no hay fecha por
  entrada: solo tamaño. Sin permisos nuevos.
- **v0.2.6:** arreglo del cierre al abrir texto/código
  (causa: conteos `UInt` de Kotlin pasados a
  `NumberFormat.format`, que lanzaba `IllegalArgumentException`
  sin capturar tras cargar el archivo; el PDF no pasaba por
  ahí y abría bien). Conversión a `Long` + endurecimiento:
  fallos del lector de texto y del PDF avisan en español con
  «Abrir con otra app» en vez de cerrar la app. Y sin rutas
  en los subtítulos de ninguna lista, a
  petición de Kevin con captura («4.0 MB · hace 1 min ·
  /Download»). Subtítulo «tamaño · tiempo relativo» en
  categorías, carpetas, búsqueda, Recientes, Archivos grandes
  y cuadrícula; «Carpeta · tiempo» en carpetas y selector de
  destino; Papelera solo «Borrado hace…». La ruta completa
  sigue en ⋮ → Detalles y en el menú de restaurar. Sin
  permisos nuevos.
- **v0.2.7:** pestañas por carpeta en Imágenes, Videos y
  Audio, como Files de Google, pedidas por Kevin con capturas.
  Fila desplazable bajo el buscador: «Todo» + una pestaña por
  carpeta con ese contenido, con conteo, ordenadas por
  cantidad/recencia y la activa marcada con el color de la
  app. Filtrado en el sitio sobre la lista ya cargada
  (MediaStore al instante, reconciliación Rust y
  auto-actualización ponen pestañas y conteos al día); búsqueda
  local, selección/compartir y cola de música/video sobre la
  lista filtrada; orden y cuadrícula se conservan. Solo nombre
  de carpeta, sin rutas; nombres repetidos con sufijo corto.
  Sin permisos nuevos.
- **v0.2.8:** visor de imágenes completo interno, pedido por
  Kevin. Pantalla completa con contador, deslizar entre las
  fotos de la lista actual (categoría/pestaña/carpeta/búsqueda)
  con vecinas precargadas, zoom con pellizco y doble toque,
  GIF/WebP animado vía `ImageDecoder`, orientación EXIF al
  abrir, botón girar sin tocar el archivo, Info con
  dimensiones/tamaño/fecha/EXIF (cámara, captura, ubicación si
  la trae), compartir, fondo de pantalla y borrar a la
  papelera con confirmación pasando a la siguiente. Menú ⋮ con
  «Ver aquí» y «Abrir con otra app». Decodificación Android con
  muestreo (~2048 px, ~6 MP máx.), sin librerías pesadas ni
  permisos nuevos; error claro en español si un formato no se
  decodifica. SVG con otra app.
- **v0.2.9:** arreglo urgente del visor (cerraba al abrir
  imágenes en v0.2.8: la galería de 30,457 fotos viajaba en
  el Intent, ~4.5-5.7 MiB en parcel contra el límite Binder
  de ~1 MiB, `TransactionTooLargeException`; ahora la lista
  se entrega en memoria con `ListHandoff` y el Intent solo
  lleva el índice, igual en el reproductor de video) +
  editor de imágenes interno, pedido por Kevin:
  recorte con marco arrastrable y proporciones Libre/1:1/
  4:3/16:9, pluma a mano alzada con colores y grosor,
  difuminar y pixelar con pincel sobre los píxeles reales de
  la copia (para tapar datos sensibles en capturas),
  deshacer/rehacer por pasos y reiniciar a la original con
  confirmación. Entrada desde el visor (✏️ Editar) y menú
  ⋮ → «Editar aquí». Guardar siempre crea copia nueva junto
  a la original («nombre-editada.ext», nunca sobrescribe),
  PNG/WebP conservan formato y lo demás sale JPG calidad 95;
  GIF/HEIC/AVIF/BMP desde el primer cuadro como JPG, con
  aviso. Al guardar ofrece compartir/abrir; salir con
  cambios pide confirmación. Canvas/Bitmap de Android sin
  librerías pesadas ni permisos nuevos, muestreo ≤3072 px /
  ≤12 MP y orientación EXIF horneada en la copia.
- **v0.3.0:** soporte 7z en Rust (abrir como carpeta, extraer
  con progreso, AES-256 con contraseña y nombres cifrados,
  sevenz-rust2 0.28 Apache-2.0; solo lectura) y visor ICO
  (parseo propio Kotlin, tamaño mayor, info con tamaños).
- **v0.3.1:** álbumes en Imágenes y Videos (cuadrícula de 3
  columnas, portada más reciente, «Todas»/«Todos» primero,
  orden por actividad reciente, alternador Álbumes/Lista
  recordado por categoría, pestañas de v0.2.7 intactas en modo
  lista y en Audio) + favoritos con corazón (menú ⋮ y visor,
  sección al inicio de Inicio, álbum «❤️ Favoritos» en
  Imágenes y Videos, limpieza automática de marcas muertas y
  favorito conservado al renombrar/mover desde la app).
- **v0.3.2:** la lista recuerda dónde estabas (ancla por ruta
  con ventana de vecinos, restaurada al reconstruir la
  pantalla): selección múltiple, volver del visor/reproductor/
  lector/editor/instalador, auto-actualización y regresar de
  carpeta/álbum ya no brincan al primer archivo; si el archivo
  ancla se borró, vecino más cercano. Lógica probada en JVM
  (11 casos: nuevos arriba, borrado, vecinos, reorden, corta,
  vacía, principio/final).
- **v0.3.3:** paquete seguro de la auditoría (puntos 3, 4, 9,
  14 y 17): frontera Kotlin↔Rust blindada (`RustSafe`,
  listas siempre en memoria) con primeras pruebas Kotlin en
  JVM (`./run-kotlin-tests.sh`), accesibilidad en español en
  botones e iconos principales, logo e iconos PNG→WebP
  (326 KB → 47 KB), miniaturas desde MediaStore
  (`loadThumbnail`) con respaldo a decodificación propia y
  caché de portadas de álbum en disco acotada (~8 MB/300).
- **v0.3.13:** volteo de carátula que regresa (la cara de
  datos, un ScrollView, se tragaba el toque; ahora toque
  corto voltea en ambos sentidos, también con lírica activa
  o al cambiar de canción, sin estado pegado) y letra
  mejorada por palabra/sílaba (`<mm:ss.mmm>` y prefijos
  `v1:`/`v2:` fuera del texto visible, sílabas partidas
  juntas, palabra actual resaltada al ritmo) en letra
  incrustada y `.lrc`, con pruebas de los ejemplos reales.
- **v0.3.14:** aviso falso de letra corregido: «aún
  leyendo etiquetas» ya no se confunde con «sin letra»;
  el aviso solo sale si de verdad no hay letra en ninguna
  fuente, una vez por canción y cancelable al aparecer la
  letra o cambiar de canción; letra que empieza después
  no avisa y el estado pendiente muestra «♪».
- **v0.3.15:** lector Office propio ligero en Rust
  (.docx/.xlsx/.pptx solo lectura: Word con títulos,
  formato, listas, tablas e imágenes; Excel con hojas,
  rejilla, fechas/moneda/porcentaje y fórmulas con valor
  guardado; PowerPoint por diapositivas), búsqueda en el
  documento, límites anti zip-bomb y rutas internas
  validadas, protegidos/dañados con aviso y salida a otra
  app, .doc/.xls/.ppt con aviso de formato antiguo.
  Sin Apache POI ni permisos nuevos.
