# Contribuir a Pluma Files

Gracias por querer ayudar. Pluma es ligera a propósito:
cada cambio debe cuidar el tamaño, la velocidad y que
nada se rompa en el teléfono.

## Antes de programar

- Abre un issue contando el fallo o la idea, con
  captura si es visual.
- Sin anuncios, sin cuentas, sin internet, sin rastreo
  y sin permisos nuevos salvo justificación clara.
- Nada de librerías pesadas si se puede hacer con lo
  que ya trae Android o el motor Rust.

## Cambios

- Pantalla en Kotlin por zonas (`ListScreens`,
  `Music`, `Office`…), motor en Rust
  (`rust/pluma-core/src/`).
- Si tocas la música, el humo de reproducción de
  `run-kotlin-tests.sh` debe pasar completo.
- Añade pruebas de la lógica nueva: Rust con
  `cargo test`, Kotlin con `./run-kotlin-tests.sh`.
- Textos de la app en español claro, iconos dibujados,
  nada de emoticones como iconos.

## Licencia de tu aporte

Al contribuir aceptas que tu código se reparta bajo
GPL-3.0, la misma licencia del proyecto.
