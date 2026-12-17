//! Base comun Office (experimento B): paquete OOXML, XML minimo
//! y ayudantes compartidos por Word/Excel/PowerPoint.
//!
//! Superficie pensada para los tres formatos: `Package` lee partes
//! con topes de seguridad, `Xml` tokeniza sin librerias, `attr` /
//! `attr_prefixed` buscan atributos y `hex_color` / `twips_to_pt` /
//! `align_word` normalizan valores OOXML. Ningun formato depende
//! de otro formato: todo lo compartido vive aqui.
use super::*;
use std::collections::HashMap;
use std::fs::File;
use std::io::Read;

pub(crate) struct Package {
    pub(crate) zip: zip::ZipArchive<File>,
    pub(crate) read_total: u64,
    pub(crate) images_total: u64,
    pub(crate) truncated: bool,
}

impl Package {
    /// Lee una parte interna con tope real de lectura (no basta
    /// fiarse del tamaño declarado en el ZIP).
    pub(crate) fn read_part(&mut self, part: &str, max: u64) -> Option<Vec<u8>> {
        let part = safe_part(part)?;
        let mut entry = self.zip.by_name(&part).ok()?;
        if entry.is_dir() {
            return None;
        }
        let mut buf = Vec::new();
        let read = entry.by_ref().take(max + 1).read_to_end(&mut buf).ok()?;
        if read as u64 > max {
            self.truncated = true;
            return None;
        }
        self.read_total = self.read_total.saturating_add(read as u64);
        if self.read_total > MAX_TOTAL_BYTES {
            self.truncated = true;
            return None;
        }
        Some(buf)
    }

    pub(crate) fn read_xml(&mut self, part: &str) -> Option<String> {
        let bytes = self.read_part(part, MAX_PART_BYTES)?;
        Some(String::from_utf8_lossy(&bytes).into_owned())
    }

    /// Imagen incrustada con topes por imagen y total. Formatos
    /// que Android no decodifica (emf/wmf) se saltan con aviso
    /// de recorte suave vía `truncated` solo si pesaban de más.
    pub(crate) fn read_image(&mut self, part: &str) -> Option<OfficeImage> {
        let lower = part.to_lowercase();
        if !(lower.ends_with(".png")
            || lower.ends_with(".jpg")
            || lower.ends_with(".jpeg")
            || lower.ends_with(".gif")
            || lower.ends_with(".bmp")
            || lower.ends_with(".webp"))
        {
            return None;
        }
        if self.images_total >= MAX_IMAGES_TOTAL {
            self.truncated = true;
            return None;
        }
        let bytes = self.read_part(part, MAX_IMAGE_BYTES)?;
        self.images_total = self.images_total.saturating_add(bytes.len() as u64);
        Some(OfficeImage {
            name: part.rsplit('/').next().unwrap_or(part).to_string(),
            data_base64: base64(&bytes),
        })
    }
}

/// Ruta interna segura: sin `..`, sin raíz, sin barras invertidas
/// raras. Las relaciones OOXML son relativas a su carpeta.
pub(crate) fn safe_part(part: &str) -> Option<String> {
    let normalized = part.replace('\\', "/");
    let mut out: Vec<&str> = Vec::new();
    for seg in normalized.split('/') {
        match seg {
            "" | "." => {}
            ".." => return None,
            s => out.push(s),
        }
    }
    if out.is_empty() {
        None
    } else {
        Some(out.join("/"))
    }
}

/// Resuelve el destino de una relación contra su carpeta base
/// (`word`, `xl`, `ppt/slides`…). Destinos externos (http…) o
/// que intentan salirse devuelven None: sin red, nunca.
pub(crate) fn resolve_target(base_dir: &str, target: &str) -> Option<String> {
    if target.contains("://") || target.starts_with("mailto:") {
        return None;
    }
    let target = target.split('#').next().unwrap_or(target);
    if let Some(abs) = target.strip_prefix('/') {
        return safe_part(abs);
    }
    // Resolver ../ léxicamente contra la base, sin salir del paquete.
    let mut parts: Vec<String> = base_dir
        .split('/')
        .filter(|s| !s.is_empty())
        .map(|s| s.to_string())
        .collect();
    let normalized = target.replace('\\', "/");
    for seg in normalized.split('/') {
        match seg {
            "" | "." => {}
            ".." => {
                parts.pop()?;
            }
            s => parts.push(s.to_string()),
        }
    }
    if parts.is_empty() {
        None
    } else {
        Some(parts.join("/"))
    }
}

/// Relaciones de una parte: Id -> destino ya resuelto.
pub(crate) fn read_rels(pkg: &mut Package, rels_part: &str, base_dir: &str) -> HashMap<String, String> {
    let mut map = HashMap::new();
    if let Some(xml) = pkg.read_xml(rels_part) {
        for ev in Xml::new(&xml) {
            if let Ev::Start { name, attrs, .. } = ev {
                if name == "Relationship" {
                    if let (Some(id), Some(target)) =
                        (attr(&attrs, "Id"), attr(&attrs, "Target"))
                    {
                        if let Some(resolved) = resolve_target(base_dir, target) {
                            map.insert(id.to_string(), resolved);
                        }
                    }
                }
            }
        }
    }
    map
}

pub(crate) fn base64(data: &[u8]) -> String {
    const TABLE: &[u8; 64] =
        b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    let mut out = String::with_capacity(data.len().div_ceil(3) * 4);
    for chunk in data.chunks(3) {
        let b = [
            chunk[0],
            *chunk.get(1).unwrap_or(&0),
            *chunk.get(2).unwrap_or(&0),
        ];
        out.push(TABLE[(b[0] >> 2) as usize] as char);
        out.push(TABLE[(((b[0] & 3) << 4) | (b[1] >> 4)) as usize] as char);
        out.push(if chunk.len() > 1 {
            TABLE[(((b[1] & 15) << 2) | (b[2] >> 6)) as usize] as char
        } else {
            '='
        });
        out.push(if chunk.len() > 2 {
            TABLE[(b[2] & 63) as usize] as char
        } else {
            '='
        });
    }
    out
}


// ================= XML mínimo =================

#[derive(Debug, PartialEq)]
pub(crate) enum Ev {
    Start {
        name: String,
        attrs: Vec<(String, String)>,
        empty: bool,
    },
    End {
        name: String,
    },
    Text(String),
}

/// Tokenizador XML ligero: etiquetas con nombre local (sin
/// prefijo de espacio de nombres), atributos y texto con
/// entidades decodificadas. Suficiente para OOXML y sin
/// dependencias; lo malformado simplemente deja de dar eventos.
pub(crate) struct Xml<'a> {
    s: &'a str,
    pos: usize,
}

impl<'a> Xml<'a> {
    pub(crate) fn new(s: &'a str) -> Self {
        Xml { s, pos: 0 }
    }
}

pub(crate) fn local_name(raw: &str) -> String {
    raw.rsplit(':').next().unwrap_or(raw).to_string()
}

pub(crate) fn decode_entities(text: &str) -> String {
    if !text.contains('&') {
        return text.to_string();
    }
    let mut out = String::with_capacity(text.len());
    let mut rest = text;
    while let Some(i) = rest.find('&') {
        out.push_str(&rest[..i]);
        let tail = &rest[i..];
        let Some(end) = tail.find(';') else {
            out.push_str(tail);
            return out;
        };
        if end > 12 {
            out.push('&');
            rest = &tail[1..];
            continue;
        }
        let ent = &tail[1..end];
        let decoded = match ent {
            "amp" => Some('&'),
            "lt" => Some('<'),
            "gt" => Some('>'),
            "quot" => Some('"'),
            "apos" => Some('\''),
            // Entidades HTML frecuentes en XHTML de EPUB (en XML
            // puro no existen, pero los libros reales las traen).
            _ => named_html_entity(ent).or_else(|| {
                ent.strip_prefix("#x")
                    .or_else(|| ent.strip_prefix("#X"))
                    .and_then(|h| u32::from_str_radix(h, 16).ok())
                    .or_else(|| ent.strip_prefix('#').and_then(|d| d.parse::<u32>().ok()))
                    .and_then(char::from_u32)
            }),
        };
        match decoded {
            Some(c) => out.push(c),
            None => out.push_str(&tail[..=end]),
        }
        rest = &tail[end + 1..];
    }
    out.push_str(rest);
    out
}

/// Entidad HTML con nombre (sin `&` ni `;`), o None si no se conoce.
fn named_html_entity(ent: &str) -> Option<char> {
    // Latin-1 (U+00A0..=U+00FF) en orden: &nbsp; &iexcl; … &yuml;.
    const LATIN1: &[&str] = &[
        "nbsp", "iexcl", "cent", "pound", "curren", "yen", "brvbar", "sect", "uml", "copy",
        "ordf", "laquo", "not", "shy", "reg", "macr", "deg", "plusmn", "sup2", "sup3", "acute",
        "micro", "para", "middot", "cedil", "sup1", "ordm", "raquo", "frac14", "frac12",
        "frac34", "iquest", "Agrave", "Aacute", "Acirc", "Atilde", "Auml", "Aring", "AElig",
        "Ccedil", "Egrave", "Eacute", "Ecirc", "Euml", "Igrave", "Iacute", "Icirc", "Iuml",
        "ETH", "Ntilde", "Ograve", "Oacute", "Ocirc", "Otilde", "Ouml", "times", "Oslash",
        "Ugrave", "Uacute", "Ucirc", "Uuml", "Yacute", "THORN", "szlig", "agrave", "aacute",
        "acirc", "atilde", "auml", "aring", "aelig", "ccedil", "egrave", "eacute", "ecirc",
        "euml", "igrave", "iacute", "icirc", "iuml", "eth", "ntilde", "ograve", "oacute",
        "ocirc", "otilde", "ouml", "divide", "oslash", "ugrave", "uacute", "ucirc", "uuml",
        "yacute", "thorn", "yuml",
    ];
    if let Some(i) = LATIN1.iter().position(|n| *n == ent) {
        return char::from_u32(0xA0 + i as u32);
    }
    let code = match ent {
        "OElig" => 0x152,
        "oelig" => 0x153,
        "Scaron" => 0x160,
        "scaron" => 0x161,
        "Yuml" => 0x178,
        "fnof" => 0x192,
        "circ" => 0x2C6,
        "tilde" => 0x2DC,
        "ensp" => 0x2002,
        "emsp" => 0x2003,
        "thinsp" => 0x2009,
        "zwnj" => 0x200C,
        "zwj" => 0x200D,
        "lrm" => 0x200E,
        "rlm" => 0x200F,
        "ndash" => 0x2013,
        "mdash" => 0x2014,
        "lsquo" => 0x2018,
        "rsquo" => 0x2019,
        "sbquo" => 0x201A,
        "ldquo" => 0x201C,
        "rdquo" => 0x201D,
        "bdquo" => 0x201E,
        "dagger" => 0x2020,
        "Dagger" => 0x2021,
        "bull" => 0x2022,
        "hellip" => 0x2026,
        "permil" => 0x2030,
        "prime" => 0x2032,
        "Prime" => 0x2033,
        "lsaquo" => 0x2039,
        "rsaquo" => 0x203A,
        "euro" => 0x20AC,
        "trade" => 0x2122,
        "minus" => 0x2212,
        "infin" => 0x221E,
        "ne" => 0x2260,
        "le" => 0x2264,
        "ge" => 0x2265,
        _ => return None,
    };
    char::from_u32(code)
}

impl Iterator for Xml<'_> {
    type Item = Ev;

    fn next(&mut self) -> Option<Ev> {
        loop {
            if self.pos >= self.s.len() {
                return None;
            }
            let rest = &self.s[self.pos..];
            if !rest.starts_with('<') {
                let end = rest.find('<').unwrap_or(rest.len());
                self.pos += end;
                let text = decode_entities(&rest[..end]);
                if text.is_empty() {
                    continue;
                }
                return Some(Ev::Text(text));
            }
            // Comentarios, CDATA, declaración y DOCTYPE.
            if let Some(stripped) = rest.strip_prefix("<!--") {
                let end = stripped.find("-->").map(|i| i + 3).unwrap_or(stripped.len());
                self.pos += 4 + end;
                continue;
            }
            if let Some(stripped) = rest.strip_prefix("<![CDATA[") {
                let end = stripped.find("]]>").unwrap_or(stripped.len());
                let text = stripped[..end].to_string();
                self.pos += 9 + end + 3.min(stripped.len().saturating_sub(end));
                if text.is_empty() {
                    continue;
                }
                return Some(Ev::Text(text));
            }
            if rest.starts_with("<?") || rest.starts_with("<!") {
                let end = rest.find('>').map(|i| i + 1).unwrap_or(rest.len());
                self.pos += end;
                continue;
            }
            // Etiqueta: buscar '>' respetando comillas de atributos.
            let mut in_quote: Option<char> = None;
            let mut end = None;
            for (i, c) in rest.char_indices().skip(1) {
                match in_quote {
                    Some(q) => {
                        if c == q {
                            in_quote = None;
                        }
                    }
                    None => match c {
                        '"' | '\'' => in_quote = Some(c),
                        '>' => {
                            end = Some(i);
                            break;
                        }
                        _ => {}
                    },
                }
            }
            let end = end?;
            let inner = &rest[1..end];
            self.pos += end + 1;
            if let Some(name) = inner.strip_prefix('/') {
                return Some(Ev::End {
                    name: local_name(name.trim()),
                });
            }
            let (inner, empty) = match inner.strip_suffix('/') {
                Some(stripped) => (stripped, true),
                None => (inner, false),
            };
            let mut parts = inner.splitn(2, |c: char| c.is_whitespace());
            let raw_name = parts.next().unwrap_or("");
            if raw_name.is_empty() {
                continue;
            }
            let attrs = parse_attrs(parts.next().unwrap_or(""));
            return Some(Ev::Start {
                name: local_name(raw_name),
                attrs,
                empty,
            });
        }
    }
}

pub(crate) fn parse_attrs(s: &str) -> Vec<(String, String)> {
    let mut attrs = Vec::new();
    let bytes = s.as_bytes();
    let mut i = 0;
    while i < bytes.len() {
        while i < bytes.len() && bytes[i].is_ascii_whitespace() {
            i += 1;
        }
        if i >= bytes.len() {
            break;
        }
        let name_start = i;
        while i < bytes.len() && bytes[i] != b'=' && !bytes[i].is_ascii_whitespace() {
            i += 1;
        }
        let raw_name = &s[name_start..i];
        while i < bytes.len() && bytes[i].is_ascii_whitespace() {
            i += 1;
        }
        let mut value = String::new();
        if i < bytes.len() && bytes[i] == b'=' {
            i += 1;
            while i < bytes.len() && bytes[i].is_ascii_whitespace() {
                i += 1;
            }
            if i < bytes.len() && (bytes[i] == b'"' || bytes[i] == b'\'') {
                let quote = bytes[i];
                i += 1;
                let value_start = i;
                while i < bytes.len() && bytes[i] != quote {
                    i += 1;
                }
                value = decode_entities(&s[value_start..i]);
                i = (i + 1).min(bytes.len());
            } else {
                let value_start = i;
                while i < bytes.len() && !bytes[i].is_ascii_whitespace() {
                    i += 1;
                }
                value = decode_entities(&s[value_start..i]);
            }
        }
        if !raw_name.is_empty() {
            // Atributos con prefijo (r:id, r:embed) conservan el
            // nombre completo y también se pueden buscar por local.
            attrs.push((raw_name.to_string(), value));
        }
    }
    attrs
}

/// Atributo con prefijo exacto (`r:id`), sin confundirlo con
/// el `id` numérico que también trae `p:sldId`.
pub(crate) fn attr_prefixed<'a>(attrs: &'a [(String, String)], key: &str) -> Option<&'a str> {
    attrs.iter().find(|(k, _)| k == key).map(|(_, v)| v.as_str())
}

/// Busca un atributo por nombre completo o local (`id` encuentra
/// `r:id`; `embed` encuentra `r:embed`).
pub(crate) fn attr<'a>(attrs: &'a [(String, String)], key: &str) -> Option<&'a str> {
    attrs
        .iter()
        .find(|(k, _)| k == key || k.rsplit(':').next() == Some(key))
        .map(|(_, v)| v.as_str())
}


pub(crate) fn twips_to_pt(v: &str) -> f64 {
    v.parse::<f64>().unwrap_or(0.0) / 20.0
}

pub(crate) fn hex_color(v: &str) -> String {
    let v = v.trim().trim_start_matches('#');
    if v.len() == 6 && v.chars().all(|c| c.is_ascii_hexdigit()) {
        format!("#{}", v.to_uppercase())
    } else if v.len() == 8 && v.chars().all(|c| c.is_ascii_hexdigit()) {
        // AARRGGBB (Excel/PowerPoint) -> #RRGGBB
        format!("#{}", v[2..].to_uppercase())
    } else {
        String::new()
    }
}

pub(crate) fn align_word(v: &str) -> String {
    match v {
        "center" => "center",
        "right" | "end" => "right",
        "both" | "distribute" => "justify",
        "left" | "start" => "left",
        _ => "",
    }
    .to_string()
}

