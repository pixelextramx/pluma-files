# Pluma Files — v1.1.4

Explorador de archivos para Android, rápido y ligero, sin
anuncios, sin cuentas y sin internet. Motor en **Rust**
(listar, escanear, copiar, mover, papelera, comprimidos,
lector Office) y pantalla en **Kotlin** con vistas.

Eslogan: *«Navega, ligero como una pluma»*

El historial completo de versiones está en
[`HISTORIAL.md`](HISTORIAL.md).

## Qué trae esta versión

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
Kevin: el menú de archivo, «Ordenar por», «Comprimir en
ZIP», la cola de reproducción y demás hojas promo se
arrastran hacia abajo siguiendo el dedo y se cierran; si
no bajan suficiente, regresan animadas a su sitio. Un
arrastre rápido también cierra. No interfiere con el
scroll interno de las listas (si la lista aún puede
subir, el gesto la desplaza), ni con botones, opciones o
el campo de nombre: los toques cortos siguen igual. En
video, deslizar a la izquierda pasa al video anterior y
a la derecha al siguiente, con indicador breve del
nombre, sin romper el doble toque ±10 s, el borde 2× ni
el toque de controles. Sin permisos nuevos. Pruebas: Rust 74/74 y Kotlin 313/313,
humo de reproducción completo.

**v1.0.2: menús con estilo promo.** Tres maquetas
aprobadas por Kevin: el menú de archivo como hoja
inferior redondeada azul marino con miniatura, nombre y
tamaño, opciones con icono turquesa en círculo y Borrar
en rojo suave al final; «Ordenar por» (y Tema) como
tarjetas con icono, la elegida con borde turquesa y
check; y «Comprimir en ZIP» como hoja con icono ZIP,
campo de nombre redondeado, destino en fila con carpeta
y Cambiar, Cancelar discreto y Comprimir degradado.
Tema claro/oscuro, áreas táctiles de 56 dp y etiquetas
de accesibilidad. Sin cambios de funciones ni permisos
nuevos. Pruebas: Rust 74/74 y Kotlin 306/306, humo de
reproducción completo.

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

**v0.3.33: coordinador de reproducción.**
Sin cambio visible. El motor de música salió de
`Music.kt` (2,698 líneas) a su propia pieza sin pantalla,
`PlaybackCoordinator.kt`: maneja cola, orden aleatorio,
crossfade/empalme, foco de audio y reintentos, movido
tal cual. La pantalla y el servicio solo pintan y
ejecutan. Las decisiones (qué toca en cada tick del
empalme, quién pide el foco, qué pasa si algo falla y
el relevo al terminar el crossfade) viven como reglas
puras en `PlaybackModel.kt`, probadas en JVM. El
comportamiento es idéntico: apertura con un solo
reproductor, orden aleatorio solo tras cargar con
guarda, reserva fresco sin foco propio ni procesador EQ
compartido, siguiente preparada en silencio y, si el
empalme falla, la música sigue. El humo de reproducción
de v0.3.32 pasó completo antes de entregar. Pruebas:
Rust 67/67 y Kotlin 271/271. Sin permisos nuevos.

**v0.3.32: paquete seguro de la auditoría.**
Sin cambio visible salvo rendimiento. Cuatro puntos:
(2) la búsqueda en sitio vive en su zona
`SearchScreens.kt` (378 líneas) y MainActivity baja de
1,861 a 1,565 líneas, movido tal cual; (11) escaneo
perezoso: el índice Rust de todo el almacenamiento ya no
se construye al abrir la app, solo cuando se busca en
todo el teléfono, se entra a Recientes/Archivos grandes
o Kevin arrastra para actualizar —entrar a escuchar
música ya no dispara el escaneo completo, los conteos y
categorías siguen saliendo de MediaStore y la
auto-actualización queda intacta—; (12) medición en el
diagnóstico compartible: arranque en frío hasta Inicio,
tiempo y tamaño del primer escaneo y memoria heap, sin
rutas ni datos personales, para decidir con cifras del
Motorola y no a ciegas; (16) humo de reproducción como
regla verificable (ver abajo). Pruebas: Rust 67/67 y
Kotlin 262/262. Sin permisos nuevos.

**Regla de humo de reproducción (v0.3.32):** toda
entrega que toque `Music.kt`, `PlaybackCoordinator.kt`
o `PlaybackModel.kt` debe pasar, antes de
entregarse, el bloque «Humo de reproducción» de
`run-kotlin-tests.sh`: apertura de cola con los tamaños
reales de Kevin (247 y 1,119) fijando el orden aleatorio
solo tras cargar los items, empalme que se prepara y
arranca a tiempo, fallo del empalme que reintenta una
sola vez con un reproductor y suena, y reproductor de
reserva sin compartir el procesador EQ. Si el humo no
pasa, no se entrega.

**v0.3.31: letra sin líneas codificadas.**
Kevin confirmó que la música ya suena y mandó captura de
«EoO»: la letra sincronizada salía limpia, pero alternaba
líneas en Base64 (la traducción codificada) entre línea y
línea cantada. El parser ahora detecta la línea que es
Base64 completo —token largo sin espacios que decodifica a
texto UTF-8 imprimible— y nunca muestra la cadena
codificada: con letra limpia presente, la codificada se
descarta como traducción/duplicado alternado; si toda la
letra viene codificada, se muestra ya decodificada. Las
palabras legítimas cortas o largas que no decodifican a
texto se conservan tal cual. Vale para `.lrc`, letra
incrustada y SYLT.

También se arregla el paro al empalmar con el crossfade:
el reproductor que salía quedaba de reserva con manejo de
foco propio y en el siguiente empalme pedía el foco,
quitándoselo al que sonaba y pausando los dos. Ahora el
que sale se suelta, el de reserva nace fresco sin foco
propio con el procesador EQ contrario, y la siguiente se
prepara en silencio unos segundos antes para entrar
sonando sin pausa de buffer; si el de reserva falla, la
actual sigue y pasa a la siguiente sin pararse.

Pruebas: Rust 67/67 y Kotlin 239/239 (regresiones con los
ejemplos de la captura y de la transición). Sin permisos
nuevos y cero emoticones como iconos.

## Qué hace Pluma Files

- **Explorador:** categorías al instante (Imágenes, Videos,
  Audio, Documentos, Descargas, APK) con conteos, álbumes
  en Imágenes/Videos, pestañas por carpeta, favoritos al
  inicio, Recientes, Archivos grandes, Papelera con
  restaurar y Deshacer, búsqueda local y global, selección
  múltiple, copiar/mover sin sobrescribir, renombrar, crear
  carpeta, compartir, detalles, tema claro/oscuro/sistema,
  lista que recuerda dónde estabas y auto-actualización al
  aparecer archivos nuevos.
- **Comprimidos:** ZIP, RAR y 7z se abren como carpeta, con
  contraseña (incluidos nombres cifrados), extraer aquí o
  en carpeta nueva eligiendo destino, y crear ZIP eligiendo
  dónde guardarlo. Los originales nunca se borran al
  comprimir: se guarda una copia.
- **Video:** reproductor interno ExoPlayer con MKV,
  controles en español, velocidad, pistas de audio y
  subtítulos, doble toque ±10 s y memoria de posición.
- **Música:** FLAC/MP3 y demás formatos comunes, segundo
  plano con notificación y controles de bloqueo,
  mini-reproductor, carátula que se voltea con los datos de
  la canción, lírica sincronizada sobre la carátula (letra
  incrustada o `.lrc` junto al archivo, también por palabra),
  cola de reproducción, crossfade de 0 a 10 s entre
  canciones y ecualizador con motor propio en Rust
  (10 bandas, preamp, graves/agudos, balance, ancho
  estéreo, limitador por bandas y preajustes).
- **Lectores:** texto/código/Markdown con motor Rust
  (búsqueda, resaltado, A−/A+), PDF con zoom de pellizco y
  memoria de página, y Office moderno propio en Rust
  (.docx/.xlsx/.pptx, solo lectura) con vista de impresión
  fiel y zoom en los tres formatos; en Word la impresión es
  fija, sin botones de cambio de vista.
- **Imágenes:** visor completo (deslizar, zoom, GIF animado,
  EXIF, fondo de pantalla, ICO) y editor con recorte, pluma
  y difuminar/pixelar, guardando siempre una copia nueva.
- **Extras:** tocar un APK abre el instalador del sistema,
  buscador de duplicados exactos con espacio recuperable,
  mapa de espacio por carpeta, respaldo de favoritos y
  ajustes, y diagnóstico compartible si algo falla.

## Cómo instalar (Kevin)

1. Descarga `pluma-files-v1.0.7-pixel.apk` en el teléfono. El
   archivo debe terminar en **.apk**; si se descarga sin
   extensión, renómbralo agregándole `.apk` al final.
2. Tócala para instalar. Va firmada como **píxel**
   (CN=píxel, O=PixelExtraMx), igual que v1.0.4 y
   v1.0.5: se instala **encima**, sin desinstalar, y
   conserva permiso, favoritos y ajustes.
3. Abre **Pluma Files**: entra directo al Inicio con los
   conteos al instante.

Kevin decidió no subirla a Play Store; no hay variante
de tienda. Se distribuye desde GitHub Releases.

## Limitaciones honestas

- Sin emulador en la máquina de píxel: el arranque y el
  aspecto reales se confirman en el Motorola de Kevin.
- Solo `arm64-v8a`, Android 11+ (minSdk 30), target 35.
- La APK se ensambla con ruta manual (aapt2 + kotlinc + R8
  sin ofuscar); el proyecto Gradle entregado es estándar
  pero esa ruta no se verificó compilando aquí.
- Códecs sin decodificador por hardware (algunos DTS/TrueHD)
  avisan y ofrecen abrir con otra app; no se mete FFmpeg.
- ZIP interno solo store/deflate, con contraseña AES-256
  opcional al crear; RAR y 7z solo lectura y extracción
  (crear solo ZIP); 7z sin bzip2/ppmd/zstd.
- PDF con contraseña no se abre dentro; Office es
  aproximación fiel, no pixel-perfect, y los formatos
  viejos .doc/.xls/.ppt se abren con otra app. SVG tampoco
  se muestra dentro (decisión de Kevin: solo ICO).
- El zoom de imágenes trabaja sobre una copia muestreada,
  no el original completo. El índice de búsqueda vive en
  memoria y se reescanea en segundo plano al abrir.
- Android protege `Android/data` y `Android/obb` de otras
  apps aunque Pluma tenga acceso a todos los archivos.

## Cómo está hecho

| Pieza | Tecnología | Versión |
|---|---|---|
| Pantalla | Kotlin (vistas, sin Compose) | 2.3.20 |
| Motor | Rust (+ crates zip/unrar/sevenz-rust2) | 1.100.1 |
| Puente Rust ↔ Kotlin | UniFFI (Mozilla) + JNA | 0.33.0 / 5.19.1 |
| Compilar Rust para Android | cargo-ndk + NDK | 4.1.2 / 28.2.13676358 |
| Proyecto Android | Gradle + Android Gradle Plugin | 8.14.3 / 8.13.1 |
| Reproductores | ExoPlayer (Media3, solo núcleo) | 1.8.0 |
| Android | compile/target 35, mínimo 30 (Android 11) | — |

```
v0.1/
├── README.md / HISTORIAL.md
├── app/src/main/java/com/plumafiles/app/
│   ├── MainActivity.kt   ← pantallas y navegación
│   ├── HomeScreens.kt    ← zona Inicio/Accesos/Ajustes (v0.3.21)
│   ├── ListScreens.kt    ← zona Listas/álbumes/pestañas (v0.3.22)
│   ├── FileActions.kt    ← zona Acciones de archivo (v0.3.23)
│   ├── ArchiveScreens.kt ← zona Comprimidos (v0.3.25)
│   ├── AnalysisScreens.kt ← zona Duplicados + Mapa (v0.3.20)
│   ├── SafeScreen.kt     ← abrir pantallas sin cierres (v0.3.20)
│   ├── Catalog.kt        ← listas y conteos de categorías
│   ├── FileUtils.kt      ← diagnóstico, respaldo, favoritos
│   ├── Music.kt          ← pantalla de música + servicio
│   ├── PlaybackCoordinator.kt ← cola, crossfade y foco
│   ├── PlaybackModel.kt  ← decisiones puras de reproducción
│   ├── Equalizer.kt      ← ecualizador (pantalla + procesador)
│   ├── EqModel.kt        ← ajustes, preajustes y curva del EQ
│   ├── PullRefresh.kt    ← arrastrar para actualizar
│   ├── SearchModel.kt    ← reglas de búsqueda en línea
│   ├── PlayerActivity.kt ← video (ExoPlayer)
│   ├── Reader.kt         ← texto/código (Rust) y PDF
│   ├── Office.kt         ← lector Office (parser Rust)
│   ├── ImageViewer.kt / ImageEditor.kt / Ico.kt
│   ├── PromoStyle.kt     ← estilo promo e iconos dibujados
│   ├── SongLyrics.kt     ← lírica sincronizada
│   ├── Analysis.kt       ← duplicados y mapa de espacio (UI)
│   └── PlumaProvider.kt  ← URIs seguras para compartir/abrir
├── app/src/main/java/uniffi/pluma_core/pluma_core.kt  ← puente generado
├── app/src/main/jniLibs/arm64-v8a/libpluma_core.so    ← motor Rust
├── rust/pluma-core/      ← código fuente Rust
├── build-rust.sh         ← regenera .so y puente
└── run-kotlin-tests.sh   ← pruebas Kotlin en JVM
```

El `.so` y el puente Kotlin ya van dentro del proyecto:
compilar la app **no** requiere tener Rust instalado.

## Cómo compilar (si algún día quieres, en tu PC)

1. Descomprime el ZIP en una carpeta nueva.
2. Abre la carpeta con **Android Studio** y deja que
   sincronice Gradle (descarga dependencias la primera vez;
   necesita internet solo para eso).
3. Menú **Build → Build App Bundle(s) / APK(s) → Build
   APK(s)**. La APK queda en `app/build/outputs/apk/debug/`.

Solo si cambias el código Rust necesitas además Rust +
cargo-ndk + NDK y correr `./build-rust.sh` (el generador
del puente va con la feature `bindgen`, ya incluida en el
script). Pruebas: `cargo test` en `rust/pluma-core` y
`./run-kotlin-tests.sh` en la raíz del proyecto.
