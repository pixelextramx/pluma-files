//! Lector EPUB (v1.0.6): abre el libro y devuelve título y capítulos
//! ya en texto limpio para la pantalla de lectura.
//!
//! Un EPUB es un ZIP con XML dentro, así que se reutiliza el crate
//! `zip` que Pluma ya trae y el tokenizador XML mínimo de Office
//! (sin dependencias nuevas). Recorrido: `META-INF/container.xml`
//! apunta al OPF; del OPF salen título (`dc:title`), manifest y
//! spine (orden de lectura); el título de cada capítulo viene del
//! nav de EPUB 3 o del NCX de EPUB 2 si existen, si no del primer
//! encabezado del XHTML, y si tampoco hay, «Capítulo N».
//!
//! Seguridad: topes de tamaño de archivo, número de entradas, tamaño
//! por parte y total descomprimido (zip bombs) y de capítulos; las
//! rutas internas se resuelven sin salir del paquete y nunca se
//! sigue un enlace externo. Un EPUB con DRM (entradas cifradas)
//! avisa claro en español en vez de devolver basura.

use crate::office::office_common::{attr, resolve_target, safe_part, Ev, Xml};
use crate::{display_name, PlumaError};
use std::collections::{HashMap, HashSet};
use std::fs::File;
use std::io::Read;
use std::path::Path;

#[derive(Debug, Clone, uniffi::Record)]
pub struct EpubChapter {
    pub title: String,
    /// Texto limpio: sin etiquetas, entidades decodificadas y
    /// párrafos separados por una línea en blanco.
    pub text: String,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct EpubBook {
    pub title: String,
    pub chapters: Vec<EpubChapter>,
}

const MAX_FILE_BYTES: u64 = 128 * 1024 * 1024;
const MAX_ENTRIES: usize = 8192;
/// container.xml, OPF, nav y NCX: XML de metadatos, nunca enormes.
const MAX_META_BYTES: u64 = 4 * 1024 * 1024;
const MAX_CHAPTER_BYTES: u64 = 16 * 1024 * 1024;
/// Suma de XHTML leído de todos los capítulos.
const MAX_TOTAL_BYTES: u64 = 64 * 1024 * 1024;
const MAX_CHAPTERS: usize = 5000;

fn err(detail: String) -> PlumaError {
    PlumaError::Io { detail }
}

/// Lee una entrada del ZIP con tope real de lectura (no basta
/// fiarse del tamaño declarado). `book` es el nombre visible del
/// EPUB para los mensajes.
fn read_entry(
    zip: &mut zip::ZipArchive<File>,
    name: &str,
    max: u64,
    book: &str,
) -> Result<Vec<u8>, PlumaError> {
    // by_name sin contraseña falla en entradas cifradas; el aviso
    // de DRM se decide mirando la entrada en crudo.
    let cifrada = zip
        .index_for_name(name)
        .and_then(|i| zip.by_index_raw(i).ok())
        .map(|e| e.encrypted())
        .unwrap_or(false);
    if cifrada {
        return Err(err(format!(
            "«{book}» está protegido con DRM o contraseña y no se puede leer"
        )));
    }
    let mut entry = zip.by_name(name).map_err(|_| {
        err(format!(
            "«{book}» está dañado: falta «{name}» dentro del EPUB"
        ))
    })?;
    let mut buf = Vec::new();
    // take(max+1): si pasa del tope se detecta sin cargar de más.
    let read = entry
        .by_ref()
        .take(max + 1)
        .read_to_end(&mut buf)
        .map_err(|_| err(format!("«{book}» está dañado: no se pudo leer «{name}»")))?;
    if read as u64 > max {
        return Err(err(format!(
            "«{book}» es demasiado grande para leerlo como EPUB"
        )));
    }
    Ok(buf)
}

fn read_xml_entry(
    zip: &mut zip::ZipArchive<File>,
    name: &str,
    max: u64,
    book: &str,
) -> Result<String, PlumaError> {
    let bytes = read_entry(zip, name, max, book)?;
    Ok(String::from_utf8_lossy(&bytes).into_owned())
}

/// Decodifica %XX de un href (los EPUB codifican espacios y
/// acentos en las rutas internas). Lo inválido se deja tal cual.
fn percent_decode(s: &str) -> String {
    let bytes = s.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b'%' && i + 2 < bytes.len() {
            let hex = std::str::from_utf8(&bytes[i + 1..i + 3]).unwrap_or("");
            if let Ok(b) = u8::from_str_radix(hex, 16) {
                out.push(b);
                i += 3;
                continue;
            }
        }
        out.push(bytes[i]);
        i += 1;
    }
    String::from_utf8_lossy(&out).into_owned()
}

/// Resuelve un href interno contra la carpeta de quien lo declara
/// (OPF, nav o NCX), sin fragmento y sin salir del paquete.
fn resolve_href(base_dir: &str, href: &str) -> Option<String> {
    let href = href.split('#').next().unwrap_or(href);
    if href.is_empty() {
        return None;
    }
    resolve_target(base_dir, &percent_decode(href))
}

/// Carpeta interna de una ruta del paquete ("" si está en la raíz).
fn dir_of(path: &str) -> &str {
    path.rsplit_once('/').map(|(d, _)| d).unwrap_or("")
}

fn collapse_ws(s: &str) -> String {
    s.split_whitespace().collect::<Vec<_>>().join(" ")
}

struct ManifestItem {
    href: String,
    media_type: String,
    properties: String,
}

struct Opf {
    title: Option<String>,
    manifest: HashMap<String, ManifestItem>,
    /// idrefs del spine en orden de lectura (sin linear="no").
    spine: Vec<String>,
    spine_toc: Option<String>,
}

fn parse_container(xml: &str) -> Option<String> {
    let mut fallback = None;
    for ev in Xml::new(xml) {
        if let Ev::Start { name, attrs, .. } = ev {
            if name == "rootfile" {
                if let Some(full_path) = attr(&attrs, "full-path") {
                    let media = attr(&attrs, "media-type").unwrap_or("");
                    if media.contains("oebps-package") {
                        return safe_part(&percent_decode(full_path));
                    }
                    if fallback.is_none() {
                        fallback = safe_part(&percent_decode(full_path));
                    }
                }
            }
        }
    }
    fallback
}

fn parse_opf(xml: &str) -> Opf {
    let mut opf = Opf {
        title: None,
        manifest: HashMap::new(),
        spine: Vec::new(),
        spine_toc: None,
    };
    // Texto del dc:title que se esté leyendo (puede venir en
    // varios eventos si trae entidades o etiquetas dentro).
    let mut in_title = false;
    let mut title_buf = String::new();
    for ev in Xml::new(xml) {
        match ev {
            Ev::Start { name, attrs, empty } => match name.as_str() {
                "title" if opf.title.is_none() => {
                    in_title = true;
                    title_buf.clear();
                    if empty {
                        in_title = false;
                    }
                }
                "item" => {
                    if let (Some(id), Some(href)) = (attr(&attrs, "id"), attr(&attrs, "href")) {
                        opf.manifest.insert(
                            id.to_string(),
                            ManifestItem {
                                href: href.to_string(),
                                media_type: attr(&attrs, "media-type")
                                    .unwrap_or("")
                                    .to_string(),
                                properties: attr(&attrs, "properties")
                                    .unwrap_or("")
                                    .to_string(),
                            },
                        );
                    }
                }
                "spine" => {
                    opf.spine_toc = attr(&attrs, "toc").map(|s| s.to_string());
                }
                "itemref" => {
                    if attr(&attrs, "linear") != Some("no") {
                        if let Some(idref) = attr(&attrs, "idref") {
                            opf.spine.push(idref.to_string());
                        }
                    }
                }
                _ => {}
            },
            Ev::Text(text) => {
                if in_title {
                    title_buf.push_str(&text);
                }
            }
            Ev::End { name } => {
                if name == "title" && in_title {
                    in_title = false;
                    let title = collapse_ws(&title_buf);
                    if !title.is_empty() {
                        opf.title = Some(title);
                    }
                }
            }
        }
    }
    opf
}

/// Títulos por ruta interna desde el nav de EPUB 3: enlaces del
/// `<nav epub:type="toc">` (si no hay toc marcado, de cualquier nav).
fn parse_nav_toc(xhtml: &str, nav_dir: &str) -> HashMap<String, String> {
    // (ruta, título, venía del nav toc) en orden del documento.
    let mut links: Vec<(String, String, bool)> = Vec::new();
    let mut nav_stack: Vec<bool> = Vec::new(); // ¿es el nav toc?
    let mut current: Option<(String, String)> = None; // (href, texto)
    for ev in Xml::new(xhtml) {
        match ev {
            Ev::Start { name, attrs, empty } => match name.as_str() {
                "nav" => {
                    let is_toc = attr(&attrs, "type")
                        .map(|t| t.split_whitespace().any(|w| w == "toc"))
                        .unwrap_or(false)
                        || attr(&attrs, "role") == Some("doc-toc");
                    nav_stack.push(is_toc);
                    if empty {
                        nav_stack.pop();
                    }
                }
                "a" if !nav_stack.is_empty() => {
                    current = attr(&attrs, "href").map(|h| (h.to_string(), String::new()));
                    if empty {
                        current = None;
                    }
                }
                _ => {}
            },
            Ev::Text(text) => {
                if let Some((_, buf)) = &mut current {
                    buf.push_str(&text);
                }
            }
            Ev::End { name } => match name.as_str() {
                "nav" => {
                    nav_stack.pop();
                }
                "a" => {
                    if let Some((href, buf)) = current.take() {
                        let title = collapse_ws(&buf);
                        if !title.is_empty() {
                            if let Some(path) = resolve_href(nav_dir, &href) {
                                links.push((path, title, nav_stack.iter().any(|t| *t)));
                            }
                        }
                    }
                }
                _ => {}
            },
        }
    }
    let hay_toc = links.iter().any(|(_, _, toc)| *toc);
    let mut map = HashMap::new();
    for (path, title, toc) in links {
        if hay_toc && !toc {
            continue;
        }
        // El primer enlace a un archivo manda: suele ser el título
        // del capítulo y los siguientes, subsecciones con ancla.
        map.entry(path).or_insert(title);
    }
    map
}

/// Títulos por ruta interna desde el NCX de EPUB 2. Si un archivo
/// tiene varios navPoint (capítulo y subsecciones), gana el de
/// menor profundidad: el del capítulo.
fn parse_ncx_toc(xml: &str, ncx_dir: &str) -> HashMap<String, String> {
    struct Frame {
        label: Option<String>,
        src: Option<String>,
    }
    let mut map: HashMap<String, (usize, String)> = HashMap::new();
    let mut stack: Vec<Frame> = Vec::new();
    // Texto del <text> dentro de navLabel del navPoint actual.
    let mut in_label_text = false;
    let mut label_buf = String::new();
    for ev in Xml::new(xml) {
        match ev {
            Ev::Start { name, attrs, .. } => match name.as_str() {
                "navPoint" => stack.push(Frame {
                    label: None,
                    src: None,
                }),
                "text" if !stack.is_empty() => {
                    in_label_text = true;
                    label_buf.clear();
                }
                "content" => {
                    if let (Some(frame), Some(src)) = (stack.last_mut(), attr(&attrs, "src")) {
                        frame.src = Some(src.to_string());
                    }
                }
                _ => {}
            },
            Ev::Text(text) => {
                if in_label_text {
                    label_buf.push_str(&text);
                }
            }
            Ev::End { name } => match name.as_str() {
                "text" if in_label_text => {
                    in_label_text = false;
                    if let Some(frame) = stack.last_mut() {
                        if frame.label.is_none() {
                            let label = collapse_ws(&label_buf);
                            if !label.is_empty() {
                                frame.label = Some(label);
                            }
                        }
                    }
                }
                "navPoint" => {
                    let depth = stack.len();
                    if let Some(frame) = stack.pop() {
                        if let (Some(label), Some(src)) = (frame.label, frame.src) {
                            if let Some(path) = resolve_href(ncx_dir, &src) {
                                let entry = map.entry(path).or_insert((depth, label.clone()));
                                if depth < entry.0 {
                                    *entry = (depth, label);
                                }
                            }
                        }
                    }
                }
                _ => {}
            },
        }
    }
    map.into_iter().map(|(k, (_, v))| (k, v)).collect()
}

/// Etiquetas que separan párrafos en el texto limpio.
fn is_block(name: &str) -> bool {
    matches!(
        name,
        "address"
            | "article"
            | "aside"
            | "blockquote"
            | "div"
            | "dl"
            | "dt"
            | "dd"
            | "fieldset"
            | "figcaption"
            | "figure"
            | "footer"
            | "form"
            | "h1"
            | "h2"
            | "h3"
            | "h4"
            | "h5"
            | "h6"
            | "header"
            | "li"
            | "main"
            | "nav"
            | "ol"
            | "p"
            | "pre"
            | "section"
            | "table"
            | "tr"
            | "ul"
    )
}

/// XHTML de un capítulo a texto limpio + primer encabezado (h1–h6).
/// Párrafos separados por línea en blanco; `<br>` es salto simple.
/// Fuera head/script/style/svg: no son texto del libro.
fn xhtml_to_text(xhtml: &str) -> (String, Option<String>) {
    // Centinela de <br>: el salto simple no debe confundirse con
    // los saltos de línea del propio XHTML fuente.
    const BR: char = '\u{1}';
    let mut raw = String::new();
    let mut skip_depth = 0usize;
    let mut heading: Option<String> = None;
    // (etiqueta, texto) del encabezado que se está leyendo.
    let mut current_heading: Option<(String, String)> = None;
    for ev in Xml::new(xhtml) {
        match ev {
            Ev::Start { name, empty, .. } => {
                if matches!(name.as_str(), "head" | "script" | "style" | "svg") {
                    if !empty {
                        skip_depth += 1;
                    }
                    continue;
                }
                if skip_depth > 0 {
                    continue;
                }
                match name.as_str() {
                    "br" => raw.push(BR),
                    "hr" => raw.push_str("\n\n"),
                    "li" => raw.push_str("\n\n• "),
                    _ if is_block(&name) => raw.push_str("\n\n"),
                    "td" | "th" => raw.push(' '),
                    _ => {}
                }
                if heading.is_none()
                    && current_heading.is_none()
                    && matches!(name.as_str(), "h1" | "h2" | "h3" | "h4" | "h5" | "h6")
                {
                    if empty {
                        heading = Some(String::new());
                    } else {
                        current_heading = Some((name, String::new()));
                    }
                }
            }
            Ev::Text(text) => {
                if skip_depth > 0 {
                    continue;
                }
                if let Some((_, buf)) = &mut current_heading {
                    buf.push_str(&text);
                    buf.push(' ');
                }
                raw.push_str(&text);
            }
            Ev::End { name } => {
                if matches!(name.as_str(), "head" | "script" | "style" | "svg") {
                    skip_depth = skip_depth.saturating_sub(1);
                    continue;
                }
                if skip_depth > 0 {
                    continue;
                }
                if is_block(&name) {
                    raw.push_str("\n\n");
                }
                if let Some((tag, buf)) = &current_heading {
                    if *tag == name {
                        heading = Some(collapse_ws(buf));
                        current_heading = None;
                    }
                }
            }
        }
    }
    // Normalizar: por párrafo, espacios colapsados; los <br>
    // quedan como salto simple dentro del párrafo.
    let mut paragraphs: Vec<String> = Vec::new();
    for para in raw.split("\n\n") {
        let lines: Vec<String> = para
            .split(BR)
            .map(collapse_ws)
            .filter(|l| !l.is_empty())
            .collect();
        if !lines.is_empty() {
            paragraphs.push(lines.join("\n"));
        }
    }
    let heading = heading.filter(|h| !h.is_empty());
    (paragraphs.join("\n\n"), heading)
}

/// Abre un EPUB y devuelve título y capítulos en orden de lectura,
/// ya como texto limpio. Capítulos sin texto (portada, páginas de
/// imagen) se saltan; si no queda ninguno, error claro.
#[uniffi::export]
pub fn epub_open(path: String) -> Result<EpubBook, PlumaError> {
    let path = Path::new(&path);
    let book = display_name(path);
    let meta = std::fs::metadata(path).map_err(|e| {
        err(format!(
            "No se pudo abrir «{book}»: {}",
            crate::describe_io(&e)
        ))
    })?;
    if meta.len() > MAX_FILE_BYTES {
        return Err(err(format!(
            "«{book}» es demasiado grande para leerlo como EPUB (más de {} MB)",
            MAX_FILE_BYTES / (1024 * 1024)
        )));
    }
    let file = File::open(path).map_err(|e| {
        err(format!(
            "No se pudo abrir «{book}»: {}",
            crate::describe_io(&e)
        ))
    })?;
    let mut zip = zip::ZipArchive::new(file)
        .map_err(|_| err(format!("«{book}» no es un EPUB válido")))?;
    if zip.len() > MAX_ENTRIES {
        return Err(err(format!(
            "«{book}» tiene demasiadas entradas para ser un EPUB"
        )));
    }
    // Existencia por nombre desde el índice: `by_name` también
    // falla en entradas cifradas, y esas deben dar el aviso de
    // DRM, no tratarse como si faltaran.
    let entry_names: HashSet<String> = zip
        .file_names()
        .filter_map(|n| n.ok().map(|n| n.into_owned()))
        .collect();

    // container.xml -> OPF.
    if !entry_names.contains("META-INF/container.xml") {
        return Err(err(format!(
            "«{book}» no es un EPUB válido: falta META-INF/container.xml"
        )));
    }
    let container = read_xml_entry(&mut zip, "META-INF/container.xml", MAX_META_BYTES, &book)?;
    let opf_path = parse_container(&container).ok_or_else(|| {
        err(format!(
            "«{book}» no es un EPUB válido: container.xml no apunta a ningún OPF"
        ))
    })?;
    let opf_xml = read_xml_entry(&mut zip, &opf_path, MAX_META_BYTES, &book)?;
    let opf = parse_opf(&opf_xml);
    let opf_dir = dir_of(&opf_path).to_string();

    // Títulos del índice: nav (EPUB 3) manda; NCX (EPUB 2) rellena.
    let mut toc_titles: HashMap<String, String> = HashMap::new();
    let ncx_item = opf
        .spine_toc
        .as_ref()
        .and_then(|id| opf.manifest.get(id))
        .or_else(|| {
            opf.manifest
                .values()
                .find(|i| i.media_type == "application/x-dtbncx+xml")
        });
    if let Some(item) = ncx_item {
        if let Some(ncx_path) = resolve_href(&opf_dir, &item.href) {
            if let Ok(ncx_xml) = read_xml_entry(&mut zip, &ncx_path, MAX_META_BYTES, &book) {
                toc_titles.extend(parse_ncx_toc(&ncx_xml, dir_of(&ncx_path)));
            }
        }
    }
    if let Some(item) = opf
        .manifest
        .values()
        .find(|i| i.properties.split_whitespace().any(|p| p == "nav"))
    {
        if let Some(nav_path) = resolve_href(&opf_dir, &item.href) {
            if let Ok(nav_xml) = read_xml_entry(&mut zip, &nav_path, MAX_META_BYTES, &book) {
                for (path, title) in parse_nav_toc(&nav_xml, dir_of(&nav_path)) {
                    toc_titles.insert(path, title);
                }
            }
        }
    }

    // Capítulos en orden del spine.
    let mut chapters: Vec<EpubChapter> = Vec::new();
    let mut total_bytes: u64 = 0;
    for idref in &opf.spine {
        let Some(item) = opf.manifest.get(idref) else {
            continue;
        };
        let href_lower = item.href.to_lowercase();
        let es_xhtml = item.media_type == "application/xhtml+xml"
            || item.media_type == "text/html"
            || href_lower.ends_with(".xhtml")
            || href_lower.ends_with(".html")
            || href_lower.ends_with(".htm");
        if !es_xhtml {
            continue;
        }
        let Some(chapter_path) = resolve_href(&opf_dir, &item.href) else {
            continue;
        };
        // Un capítulo que falta no tumba el libro entero; si no
        // queda ninguno con texto, abajo sale el error.
        if !entry_names.contains(&chapter_path) {
            continue;
        }
        let xhtml = read_xml_entry(&mut zip, &chapter_path, MAX_CHAPTER_BYTES, &book)?;
        total_bytes = total_bytes.saturating_add(xhtml.len() as u64);
        if total_bytes > MAX_TOTAL_BYTES {
            return Err(err(format!(
                "«{book}» tiene demasiado texto para leerlo como EPUB"
            )));
        }
        let (text, heading) = xhtml_to_text(&xhtml);
        if text.is_empty() {
            continue;
        }
        if chapters.len() >= MAX_CHAPTERS {
            return Err(err(format!(
                "«{book}» tiene demasiados capítulos para leerlo como EPUB"
            )));
        }
        let title = toc_titles
            .get(&chapter_path)
            .cloned()
            .or(heading)
            .unwrap_or_else(|| format!("Capítulo {}", chapters.len() + 1));
        chapters.push(EpubChapter { title, text });
    }
    if chapters.is_empty() {
        return Err(err(format!("No se encontró texto en «{book}»")));
    }

    let title = opf.title.unwrap_or_else(|| {
        path.file_stem()
            .map(|s| s.to_string_lossy().into_owned())
            .unwrap_or_else(|| book.clone())
    });
    Ok(EpubBook { title, chapters })
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::fs;
    use std::io::Write;
    use std::path::PathBuf;

    fn temp_base(tag: &str) -> PathBuf {
        use std::sync::atomic::{AtomicU32, Ordering};
        static COUNTER: AtomicU32 = AtomicU32::new(0);
        let n = COUNTER.fetch_add(1, Ordering::SeqCst);
        let base = std::env::temp_dir().join(format!(
            "pluma-epub-{tag}-{}-{n}",
            std::process::id()
        ));
        let _ = fs::remove_dir_all(&base);
        fs::create_dir_all(&base).unwrap();
        base
    }

    fn s(p: &Path) -> String {
        p.to_string_lossy().into_owned()
    }

    /// EPUB de prueba construido en el propio test, como pide la
    /// tarea: entradas (ruta interna, contenido) en un ZIP.
    fn make_epub(path: &Path, entries: &[(&str, &str)]) {
        let out = File::create(path).unwrap();
        let mut writer = zip::ZipWriter::new(out);
        let stored = zip::write::SimpleFileOptions::default()
            .compression_method(zip::CompressionMethod::Stored);
        let deflated = zip::write::SimpleFileOptions::default()
            .compression_method(zip::CompressionMethod::Deflated);
        for (name, content) in entries {
            // El mimetype va primero y sin comprimir, como manda EPUB.
            let options = if *name == "mimetype" { stored } else { deflated };
            writer.start_file(*name, options).unwrap();
            writer.write_all(content.as_bytes()).unwrap();
        }
        writer.finish().unwrap();
    }

    const CONTAINER: &str = r#"<?xml version="1.0" encoding="UTF-8"?>
<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
  <rootfiles>
    <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
  </rootfiles>
</container>"#;

    #[test]
    fn epub3_nav_encabezado_y_capitulo_n() {
        let base = temp_base("epub3");
        let epub = base.join("libro.epub");
        make_epub(
            &epub,
            &[
                ("mimetype", "application/epub+zip"),
                ("META-INF/container.xml", CONTAINER),
                (
                    "OEBPS/content.opf",
                    r#"<?xml version="1.0" encoding="UTF-8"?>
<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id">
  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
    <dc:identifier id="id">urn:uuid:prueba</dc:identifier>
    <dc:title>El drag&oacute;n de papel &amp; tinta</dc:title>
    <dc:language>es</dc:language>
  </metadata>
  <manifest>
    <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
    <item id="portada" href="portada.xhtml" media-type="application/xhtml+xml"/>
    <item id="c1" href="cap1.xhtml" media-type="application/xhtml+xml"/>
    <item id="c2" href="cap2.xhtml" media-type="application/xhtml+xml"/>
    <item id="c3" href="cap3.xhtml" media-type="application/xhtml+xml"/>
    <item id="css" href="estilo.css" media-type="text/css"/>
  </manifest>
  <spine>
    <itemref idref="portada" linear="no"/>
    <itemref idref="c1"/>
    <itemref idref="c2"/>
    <itemref idref="c3"/>
  </spine>
</package>"#,
                ),
                (
                    "OEBPS/nav.xhtml",
                    r#"<?xml version="1.0" encoding="UTF-8"?>
<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
<head><title>Índice</title></head>
<body>
  <nav epub:type="landmarks"><ol><li><a href="cap2.xhtml">No usar</a></li></ol></nav>
  <nav epub:type="toc"><ol>
    <li><a href="cap1.xhtml">El comienzo (desde el nav)</a>
      <ol><li><a href="cap1.xhtml#parte2">Subsección</a></li></ol></li>
  </ol></nav>
</body></html>"#,
                ),
                (
                    "OEBPS/portada.xhtml",
                    "<html><body><img src=\"portada.jpg\" alt=\"Portada\"/></body></html>",
                ),
                (
                    "OEBPS/cap1.xhtml",
                    r#"<?xml version="1.0" encoding="UTF-8"?>
<html xmlns="http://www.w3.org/1999/xhtml">
<head><title>Capítulo uno</title><style>p { color: red; }</style></head>
<body>
  <h1>Encabezado que no manda</h1>
  <p>Hab&iacute;a una vez un drag&oacute;n&nbsp;morado &mdash; peque&ntilde;o,
     pero valiente &#8212; y con hambre de historias.</p>
  <p>Segundo p&aacute;rrafo con <em>&eacute;nfasis</em> y un salto<br/>de l&iacute;nea.</p>
  <script>alert("no debe salir")</script>
  <ul><li>Primero</li><li>Segundo</li></ul>
</body></html>"#,
                ),
                (
                    "OEBPS/cap2.xhtml",
                    "<html><body><h2>El viaje</h2><p>Salió al amanecer.</p></body></html>",
                ),
                (
                    "OEBPS/cap3.xhtml",
                    "<html><body><p>Sin encabezado ni índice.</p></body></html>",
                ),
                ("OEBPS/estilo.css", "p { margin: 0; }"),
            ],
        );

        let book = epub_open(s(&epub)).unwrap();
        assert_eq!(book.title, "El dragón de papel & tinta");
        // Portada linear="no" fuera; quedan 3 capítulos.
        assert_eq!(book.chapters.len(), 3, "{:?}", book.chapters);
        // Título desde el nav toc (no landmarks ni el encabezado).
        assert_eq!(book.chapters[0].title, "El comienzo (desde el nav)");
        // Sin nav: primer encabezado.
        assert_eq!(book.chapters[1].title, "El viaje");
        // Sin nav ni encabezado: Capítulo N.
        assert_eq!(book.chapters[2].title, "Capítulo 3");

        let text = &book.chapters[0].text;
        assert!(
            text.contains("Había una vez un dragón morado — pequeño, pero valiente — y con hambre de historias."),
            "{text}"
        );
        assert!(text.contains("Segundo párrafo con énfasis y un salto\nde línea."), "{text}");
        assert!(text.contains("• Primero"), "{text}");
        assert!(!text.contains("alert"), "{text}");
        assert!(!text.contains("color"), "{text}");
        // Párrafos separados por línea en blanco, sin etiquetas.
        assert!(text.contains("\n\n"), "{text}");
        assert!(!text.contains('<'), "{text}");
        let _ = fs::remove_dir_all(&base);
    }

    #[test]
    fn epub2_ncx_y_href_codificado() {
        let base = temp_base("epub2");
        let epub = base.join("viejo.epub");
        make_epub(
            &epub,
            &[
                ("mimetype", "application/epub+zip"),
                (
                    "META-INF/container.xml",
                    r#"<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
  <rootfiles><rootfile full-path="content.opf" media-type="application/oebps-package+xml"/></rootfiles>
</container>"#,
                ),
                (
                    "content.opf",
                    r#"<package xmlns="http://www.idpf.org/2007/opf" version="2.0">
  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
    <dc:title>Libro viejo</dc:title>
  </metadata>
  <manifest>
    <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>
    <item id="c1" href="cap%201.xhtml" media-type="application/xhtml+xml"/>
    <item id="c2" href="cap2.xhtml" media-type="application/xhtml+xml"/>
  </manifest>
  <spine toc="ncx">
    <itemref idref="c1"/>
    <itemref idref="c2"/>
  </spine>
</package>"#,
                ),
                (
                    "toc.ncx",
                    r#"<ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1">
  <navMap>
    <navPoint id="n1" playOrder="1">
      <navLabel><text>Uno, desde el NCX</text></navLabel>
      <content src="cap%201.xhtml"/>
      <navPoint id="n1a" playOrder="2">
        <navLabel><text>Subsección que no manda</text></navLabel>
        <content src="cap%201.xhtml#sub"/>
      </navPoint>
    </navPoint>
    <navPoint id="n2" playOrder="3">
      <navLabel><text>Dos, desde el NCX</text></navLabel>
      <content src="cap2.xhtml"/>
    </navPoint>
  </navMap>
</ncx>"#,
                ),
                (
                    "cap 1.xhtml",
                    "<html><body><p>Texto del primero.</p></body></html>",
                ),
                (
                    "cap2.xhtml",
                    "<html><body><p>Texto del segundo.</p></body></html>",
                ),
            ],
        );

        let book = epub_open(s(&epub)).unwrap();
        assert_eq!(book.title, "Libro viejo");
        assert_eq!(book.chapters.len(), 2);
        assert_eq!(book.chapters[0].title, "Uno, desde el NCX");
        assert_eq!(book.chapters[0].text, "Texto del primero.");
        assert_eq!(book.chapters[1].title, "Dos, desde el NCX");
        let _ = fs::remove_dir_all(&base);
    }

    #[test]
    fn epub_errores_claros() {
        let base = temp_base("errores");

        // No existe.
        let err = epub_open(s(&base.join("no-esta.epub"))).unwrap_err();
        assert!(err.to_string().contains("no existe"), "{err}");

        // No es ZIP.
        let texto = base.join("texto.epub");
        fs::write(&texto, "esto no es un epub").unwrap();
        let err = epub_open(s(&texto)).unwrap_err();
        assert!(err.to_string().contains("no es un EPUB válido"), "{err}");

        // ZIP sin container.xml.
        let sin_container = base.join("sin-container.epub");
        make_epub(&sin_container, &[("hola.txt", "hola")]);
        let err = epub_open(s(&sin_container)).unwrap_err();
        assert!(err.to_string().contains("container.xml"), "{err}");

        // EPUB con el capítulo cifrado (DRM): aviso claro.
        let drm = base.join("drm.epub");
        {
            let out = File::create(&drm).unwrap();
            let mut writer = zip::ZipWriter::new(out);
            let plain = zip::write::SimpleFileOptions::default();
            writer.start_file("META-INF/container.xml", plain).unwrap();
            writer.write_all(CONTAINER.as_bytes()).unwrap();
            writer.start_file("OEBPS/content.opf", plain).unwrap();
            writer
                .write_all(
                    br#"<package xmlns="http://www.idpf.org/2007/opf" version="3.0">
  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>Con DRM</dc:title></metadata>
  <manifest><item id="c1" href="cap1.xhtml" media-type="application/xhtml+xml"/></manifest>
  <spine><itemref idref="c1"/></spine>
</package>"#,
                )
                .unwrap();
            let cifrado = zip::write::SimpleFileOptions::default()
                .with_aes_encryption(zip::AesMode::Aes256, "secreto");
            writer.start_file("OEBPS/cap1.xhtml", cifrado).unwrap();
            writer
                .write_all(b"<html><body><p>No se puede leer.</p></body></html>")
                .unwrap();
            writer.finish().unwrap();
        }
        let err = epub_open(s(&drm)).unwrap_err();
        assert!(err.to_string().contains("DRM"), "{err}");
        let _ = fs::remove_dir_all(&base);
    }
}
