//! Lector de texto/código (v0.2.4): Rust lee y decodifica el archivo
//! para la pantalla lectora de Kotlin. Detecta codificación
//! (UTF-8 / UTF-16LE / UTF-16BE / Latin-1), limita cuánto se carga
//! de archivos enormes, cuenta líneas y palabras, y busca dentro
//! del documento devolviendo línea/columna de cada coincidencia.
//! Solo lectura: este módulo nunca escribe en el archivo de el usuario.

use std::fs::File;
use std::io::Read;
use std::path::Path;

use crate::{io_err, PlumaError};

/// Documento de texto listo para mostrar.
#[derive(Debug, Clone, uniffi::Record)]
pub struct TextDocument {
    /// Texto decodificado, con saltos de línea normalizados a `\n`.
    pub text: String,
    /// Codificación detectada: "UTF-8", "UTF-16LE", "UTF-16BE" o "Latin-1".
    pub encoding: String,
    pub line_count: u32,
    pub word_count: u32,
    /// true si el archivo pesaba más que el límite y solo se cargó
    /// el principio (la pantalla avisa y ofrece abrir con otra app).
    pub truncated: bool,
    pub total_bytes: u64,
    pub loaded_bytes: u64,
}

/// Una coincidencia de búsqueda dentro del documento.
/// `start`/`length` van en caracteres (no bytes) sobre el texto
/// devuelto, para que Kotlin pueda pintar el resaltado directo.
#[derive(Debug, Clone, uniffi::Record)]
pub struct TextMatch {
    /// Línea 1-based donde empieza la coincidencia.
    pub line: u32,
    /// Columna 1-based (en caracteres) dentro de esa línea.
    pub column: u32,
    pub start: u32,
    pub length: u32,
}

/// Lee un archivo de texto cargando como máximo `max_bytes`.
/// Si el archivo es más grande, carga el principio, recorta en el
/// último salto de línea completo y marca `truncated`.
#[uniffi::export]
pub fn read_text_file(path: String, max_bytes: u64) -> Result<TextDocument, PlumaError> {
    let p = Path::new(&path);
    let total_bytes = std::fs::metadata(p).map_err(io_err)?.len();
    let limit = max_bytes.max(1024);
    let mut buf = Vec::with_capacity(limit.min(total_bytes) as usize);
    File::open(p)
        .map_err(io_err)?
        .take(limit)
        .read_to_end(&mut buf)
        .map_err(io_err)?;
    let truncated = total_bytes > buf.len() as u64;
    decode_document(buf, total_bytes, truncated)
}

/// Busca `query` en `text`. Sin distinguir mayúsculas salvo que
/// `case_sensitive` sea true. Devuelve como máximo `max_matches`
/// coincidencias (las primeras), sin solapar.
#[uniffi::export]
pub fn search_text(
    text: String,
    query: String,
    case_sensitive: bool,
    max_matches: u32,
) -> Vec<TextMatch> {
    let hay: Vec<char> = text.chars().collect();
    let needle: Vec<char> = query.chars().collect();
    if needle.is_empty() || needle.len() > hay.len() || max_matches == 0 {
        return Vec::new();
    }
    let eq = |a: char, b: char| -> bool {
        if case_sensitive {
            a == b
        } else {
            a.to_lowercase().eq(b.to_lowercase())
        }
    };
    let mut matches = Vec::new();
    let mut line: u32 = 1;
    let mut line_start: usize = 0; // índice en caracteres
    let mut i = 0usize;
    while i + needle.len() <= hay.len() {
        if hay[i] == '\n' {
            line += 1;
            line_start = i + 1;
            i += 1;
            continue;
        }
        let hit = (0..needle.len()).all(|k| eq(hay[i + k], needle[k]));
        if hit {
            matches.push(TextMatch {
                line,
                column: (i - line_start + 1) as u32,
                start: i as u32,
                length: needle.len() as u32,
            });
            if matches.len() as u32 >= max_matches {
                break;
            }
            // Saltar la coincidencia entera, contando sus saltos de
            // línea si la búsqueda los incluía.
            for k in 0..needle.len() {
                if hay[i + k] == '\n' {
                    line += 1;
                    line_start = i + k + 1;
                }
            }
            i += needle.len();
        } else {
            i += 1;
        }
    }
    matches
}

fn decode_document(
    buf: Vec<u8>,
    total_bytes: u64,
    truncated: bool,
) -> Result<TextDocument, PlumaError> {
    let loaded_bytes = buf.len() as u64;
    let (mut text, encoding) = decode_bytes(&buf)?;
    if truncated {
        // No dejar una última línea cortada a la mitad.
        if let Some(pos) = text.rfind('\n') {
            text.truncate(pos + 1);
        }
    }
    let text = text.replace("\r\n", "\n").replace('\r', "\n");
    let line_count = if text.is_empty() {
        0
    } else {
        text.matches('\n').count() as u32 + u32::from(!text.ends_with('\n'))
    };
    let word_count = text.split_whitespace().count() as u32;
    Ok(TextDocument {
        text,
        encoding: encoding.to_string(),
        line_count,
        word_count,
        truncated,
        total_bytes,
        loaded_bytes,
    })
}

fn decode_bytes(buf: &[u8]) -> Result<(String, &'static str), PlumaError> {
    // BOM explícito manda.
    if buf.starts_with(&[0xEF, 0xBB, 0xBF]) {
        return Ok((String::from_utf8_lossy(&buf[3..]).into_owned(), "UTF-8"));
    }
    if buf.starts_with(&[0xFF, 0xFE]) {
        return Ok((decode_utf16(&buf[2..], true), "UTF-16LE"));
    }
    if buf.starts_with(&[0xFE, 0xFF]) {
        return Ok((decode_utf16(&buf[2..], false), "UTF-16BE"));
    }
    // Sin BOM: UTF-16 se delata por los bytes cero en posiciones
    // alternas (texto latino en UTF-16 tiene un cero por carácter).
    if buf.len() >= 4 {
        let pairs = buf.len() / 2;
        let zeros_odd = buf.iter().skip(1).step_by(2).filter(|&&b| b == 0).count();
        let zeros_even = buf.iter().step_by(2).filter(|&&b| b == 0).count();
        if zeros_odd * 2 > pairs && zeros_even == 0 {
            return Ok((decode_utf16(buf, true), "UTF-16LE"));
        }
        if zeros_even * 2 > pairs && zeros_odd == 0 {
            return Ok((decode_utf16(buf, false), "UTF-16BE"));
        }
    }
    match std::str::from_utf8(buf) {
        Ok(s) => {
            if looks_binary(s) {
                Err(binary_error())
            } else {
                Ok((s.to_string(), "UTF-8"))
            }
        }
        Err(e) => {
            // Un corte por límite puede partir un carácter UTF-8 al
            // final: si todo lo demás era válido, no es Latin-1.
            if e.valid_up_to() > 0 && e.error_len().is_none() {
                let s = String::from_utf8_lossy(buf).into_owned();
                if looks_binary(&s) {
                    Err(binary_error())
                } else {
                    Ok((s, "UTF-8"))
                }
            } else {
                // Latin-1 (con el rango 0x80–0x9F como Windows-1252,
                // que es lo que traen los .txt viejos en español:
                // comillas curvas, guion largo, €…).
                let s: String = buf.iter().map(|&b| latin1_char(b)).collect();
                if looks_binary(&s) {
                    Err(binary_error())
                } else {
                    Ok((s, "Latin-1"))
                }
            }
        }
    }
}

fn decode_utf16(buf: &[u8], little_endian: bool) -> String {
    let units: Vec<u16> = buf
        .chunks_exact(2)
        .map(|c| {
            if little_endian {
                u16::from_le_bytes([c[0], c[1]])
            } else {
                u16::from_be_bytes([c[0], c[1]])
            }
        })
        .collect();
    String::from_utf16_lossy(&units)
}

fn latin1_char(b: u8) -> char {
    // Windows-1252 en 0x80–0x9F; el resto es Latin-1 directo.
    match b {
        0x80 => '€',
        0x82 => '‚',
        0x83 => 'ƒ',
        0x84 => '„',
        0x85 => '…',
        0x86 => '†',
        0x87 => '‡',
        0x88 => 'ˆ',
        0x89 => '‰',
        0x8A => 'Š',
        0x8B => '‹',
        0x8C => 'Œ',
        0x8E => 'Ž',
        0x91 => '‘',
        0x92 => '’',
        0x93 => '“',
        0x94 => '”',
        0x95 => '•',
        0x96 => '–',
        0x97 => '—',
        0x98 => '˜',
        0x99 => '™',
        0x9A => 'š',
        0x9B => '›',
        0x9C => 'œ',
        0x9E => 'ž',
        0x9F => 'Ÿ',
        _ => b as char,
    }
}

/// Un binario disfrazado de .txt no se muestra como garabatos:
/// si hay bytes de control raros (fuera de tab/saltos), se avisa.
fn looks_binary(s: &str) -> bool {
    let sample: Vec<char> = s.chars().take(8192).collect();
    if sample.is_empty() {
        return false;
    }
    let controls = sample
        .iter()
        .filter(|&&c| c.is_control() && !matches!(c, '\n' | '\r' | '\t' | '\u{0C}'))
        .count();
    controls * 20 > sample.len() // más del 5 % de controles
}

fn binary_error() -> PlumaError {
    PlumaError::Io {
        detail: "Este archivo parece binario, no texto".to_string(),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::Write;

    fn temp_file(name: &str, bytes: &[u8]) -> String {
        let dir = std::env::temp_dir().join("pluma-text-tests");
        std::fs::create_dir_all(&dir).unwrap();
        let path = dir.join(name);
        let mut f = File::create(&path).unwrap();
        f.write_all(bytes).unwrap();
        path.to_string_lossy().into_owned()
    }

    #[test]
    fn utf8_con_acentos_y_conteos() {
        let path = temp_file("acentos.txt", "Hola el usuario\nCanción de Molotov\n".as_bytes());
        let doc = read_text_file(path, 1_000_000).unwrap();
        assert_eq!(doc.encoding, "UTF-8");
        assert_eq!(doc.line_count, 2);
        assert_eq!(doc.word_count, 5);
        assert!(!doc.truncated);
        assert!(doc.text.contains("Canción"));
    }

    #[test]
    fn utf16le_con_bom() {
        let mut bytes = vec![0xFF, 0xFE];
        for u in "Pluma Files\nligera".encode_utf16() {
            bytes.extend_from_slice(&u.to_le_bytes());
        }
        let path = temp_file("utf16.txt", &bytes);
        let doc = read_text_file(path, 1_000_000).unwrap();
        assert_eq!(doc.encoding, "UTF-16LE");
        assert_eq!(doc.text, "Pluma Files\nligera");
        assert_eq!(doc.line_count, 2);
    }

    #[test]
    fn utf16be_sin_bom_por_heuristicas() {
        let mut bytes = Vec::new();
        for u in "Hola mundo".encode_utf16() {
            bytes.extend_from_slice(&u.to_be_bytes());
        }
        let path = temp_file("utf16be.txt", &bytes);
        let doc = read_text_file(path, 1_000_000).unwrap();
        assert_eq!(doc.encoding, "UTF-16BE");
        assert_eq!(doc.text, "Hola mundo");
    }

    #[test]
    fn latin1_espanol_viejo() {
        // "Canción “vieja” — año" en Windows-1252/Latin-1.
        let bytes: Vec<u8> = vec![
            b'C', b'a', b'n', b'c', b'i', 0xF3, b'n', b' ', 0x93, b'v', b'i', b'e', b'j', b'a',
            0x94, b' ', 0x97, b' ', b'a', 0xF1, b'o',
        ];
        let path = temp_file("latin1.txt", &bytes);
        let doc = read_text_file(path, 1_000_000).unwrap();
        assert_eq!(doc.encoding, "Latin-1");
        assert_eq!(doc.text, "Canción “vieja” — año");
    }

    #[test]
    fn limite_recorta_en_salto_de_linea() {
        let content = "línea uno\nlínea dos\nlínea tres\nlínea cuatro\n";
        let path = temp_file("grande.log", content.as_bytes());
        let doc = read_text_file(path, 1024).unwrap();
        assert!(!doc.truncated); // cabe entero con el mínimo de 1024

        let big = "x".repeat(500) + "\n" + &"y".repeat(500) + "\n" + &"z".repeat(500);
        let path = temp_file("grande2.log", big.as_bytes());
        let doc = read_text_file(path, 1024).unwrap();
        assert!(doc.truncated);
        assert_eq!(doc.total_bytes, big.len() as u64);
        assert!(doc.text.ends_with('\n'));
        assert!(!doc.text.contains('z'));
    }

    #[test]
    fn binario_disfrazado_da_error() {
        let bytes: Vec<u8> = (0u8..=255).cycle().take(2048).collect();
        let path = temp_file("falso.txt", &bytes);
        assert!(read_text_file(path, 1_000_000).is_err());
    }

    #[test]
    fn crlf_se_normaliza() {
        let path = temp_file("windows.txt", b"uno\r\ndos\rtres\n");
        let doc = read_text_file(path, 1_000_000).unwrap();
        assert_eq!(doc.text, "uno\ndos\ntres\n");
        assert_eq!(doc.line_count, 3);
    }

    #[test]
    fn busqueda_linea_y_columna() {
        let text = "Hola el usuario\nla canción de MOLOTOV\notra molotov aquí".to_string();
        let hits = search_text(text, "molotov".to_string(), false, 100);
        assert_eq!(hits.len(), 2);
        assert_eq!((hits[0].line, hits[0].column), (2, 15));
        assert_eq!((hits[1].line, hits[1].column), (3, 6));
        // start/length en caracteres: el corte debe dar el texto.
        let chars: Vec<char> = "Hola el usuario\nla canción de MOLOTOV\notra molotov aquí"
            .chars()
            .collect();
        let s: String = chars[hits[0].start as usize..(hits[0].start + hits[0].length) as usize]
            .iter()
            .collect();
        assert_eq!(s, "MOLOTOV");
    }

    #[test]
    fn busqueda_sensible_y_limite() {
        let text = "Pluma pluma PLUMA pluma".to_string();
        assert_eq!(search_text(text.clone(), "pluma".into(), true, 100).len(), 2);
        assert_eq!(search_text(text.clone(), "pluma".into(), false, 2).len(), 2);
        assert!(search_text(text, "".into(), false, 100).is_empty());
    }
}
