//! Motor Rust de Pluma Files — v0.1.2 (evolución de la Fase 0).
//! Lista carpetas, escanea archivos recursivamente (recientes, grandes,
//! buscar), copia/mueve/renombra, papelera con restaurar y tamaño de
//! carpeta. El puente con Kotlin lo genera UniFFI.
//! Seguridad: la recursión nunca sigue enlaces simbólicos a carpetas y el
//! borrado permanente solo acepta rutas dentro de `.PlumaTrash`.
//!
//! v0.0.2: listado optimizado tras la medición real en el Motorola de Kevin
//! (DCIM/Camera, 990 elementos, 470.81 ms con la v0.0.1):
//! - `file_type()` del DirEntry (sale del propio listado, sin syscall extra)
//!   decide si es carpeta; las carpetas ya no piden metadatos.
//! - Una sola llamada a `metadata()` por archivo (tamaño + fecha de una vez).
//! - Los metadatos se piden en paralelo con hilos del sistema (sin crates
//!   extra) cuando la carpeta es grande: en Android cada stat pasa por FUSE
//!   y cuesta; en paralelo se esconde esa latencia.
//! - El ordenamiento calcula la clave en minúsculas una vez por elemento,
//!   no dos por comparación.
//! - Ya no viaja la ruta completa de cada elemento por UniFFI: Kotlin la
//!   arma con la ruta actual + nombre. Menos datos que copiar en carpetas
//!   de miles de archivos.

use std::cmp::Reverse;
use std::fmt;
use std::fs::{self, DirEntry};
use std::path::{Component, Path, PathBuf};
use std::time::{Instant, UNIX_EPOCH};

uniffi::setup_scaffolding!();

mod archive;
pub use archive::{
    create_zip, create_zip_password, extract_archive, list_archive, ArchiveEntry, ArchiveListing,
    ProgressCallback,
};

mod epub;
pub use epub::{epub_open, EpubBook, EpubChapter};

mod text;
pub use text::{read_text_file, search_text, TextDocument, TextMatch};

mod analysis;
pub use analysis::{
    find_duplicates, space_map, AnalysisCallback, DuplicateFile, DuplicateGroup,
    DuplicateReport, SpaceEntry, SpaceMap,
};

mod eq;
pub use eq::{EqEngine, EqParams, BAND_FREQS};

mod decoder;
pub use decoder::{PlumaDecoder, KIND_FLAC, KIND_MP3};

mod office;
pub use office::{
    read_office_file, OfficeBlock, OfficeCell, OfficeDocument, OfficeImage, OfficeMerge,
    OfficeRow, OfficeRun, OfficeShape, OfficeSheet, OfficeSlide,
};

#[derive(Debug, Clone, uniffi::Record)]
pub struct Entry {
    pub name: String,
    pub is_dir: bool,
    pub size_bytes: u64,
    pub modified_ms: i64,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct Listing {
    pub path: String,
    pub entries: Vec<Entry>,
    /// Tiempo que tardó Rust en listar, en microsegundos
    /// (para no perder precisión en carpetas chicas).
    pub elapsed_us: u64,
}

/// Un archivo encontrado por el escaneo recursivo (con ruta completa,
/// porque puede venir de cualquier subcarpeta).
#[derive(Debug, Clone, uniffi::Record)]
pub struct FileItem {
    pub path: String,
    pub name: String,
    pub is_dir: bool,
    pub size_bytes: u64,
    pub modified_ms: i64,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct ScanResult {
    pub items: Vec<FileItem>,
    pub elapsed_us: u64,
}

/// Resultado de una operación por lote: un fallo no detiene los demás.
/// `errors` trae un mensaje en español por fallo, con nombre de archivo.
#[derive(Debug, Clone, uniffi::Record)]
pub struct OpResult {
    pub succeeded: u32,
    pub failed: u32,
    pub errors: Vec<String>,
}

/// Par original/papelera para poder deshacer o restaurar.
#[derive(Debug, Clone, uniffi::Record)]
pub struct TrashRecord {
    pub original_path: String,
    pub trashed_path: String,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct TrashResult {
    pub records: Vec<TrashRecord>,
    pub failed: u32,
    pub errors: Vec<String>,
}

#[derive(Debug, uniffi::Error)]
pub enum PlumaError {
    Io { detail: String },
    /// El comprimido pide contraseña y no se dio ninguna.
    PasswordRequired { detail: String },
    /// La contraseña dada no abre el comprimido.
    WrongPassword { detail: String },
}

impl fmt::Display for PlumaError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            PlumaError::Io { detail } => write!(f, "{detail}"),
            PlumaError::PasswordRequired { detail } => write!(f, "{detail}"),
            PlumaError::WrongPassword { detail } => write!(f, "{detail}"),
        }
    }
}

impl std::error::Error for PlumaError {}

pub(crate) fn io_err(e: std::io::Error) -> PlumaError {
    PlumaError::Io {
        detail: e.to_string(),
    }
}

/// Nombre visible de una ruta para los mensajes de error.
pub(crate) fn display_name(path: &Path) -> String {
    path.file_name()
        .map(|n| n.to_string_lossy().into_owned())
        .unwrap_or_else(|| path.to_string_lossy().into_owned())
}

/// Motivo de un error de E/S en español (el mensaje completo lo arma
/// quien llama, con el nombre del archivo).
pub(crate) fn describe_io(e: &std::io::Error) -> String {
    use std::io::ErrorKind::*;
    match e.kind() {
        NotFound => "no existe".to_string(),
        PermissionDenied => "permiso denegado".to_string(),
        AlreadyExists => "ya existe".to_string(),
        _ => e.to_string(),
    }
}

/// ¿Existe algo en esa ruta? Incluye enlaces rotos (exists() no los ve
/// y sobrescribirlos sería perderlos).
pub(crate) fn path_exists(path: &Path) -> bool {
    fs::symlink_metadata(path).is_ok()
}

/// Ruta libre dentro de `dir` para `name`: si ya existe, agrega
/// " (1)", " (2)"... antes de la extensión (las carpetas, al final).
pub(crate) fn unique_dest(dir: &Path, name: &str, is_dir: bool) -> PathBuf {
    let first = dir.join(name);
    if !path_exists(&first) {
        return first;
    }
    let (stem, ext) = if is_dir {
        (name.to_string(), String::new())
    } else {
        match name.rfind('.') {
            Some(i) if i > 0 => (name[..i].to_string(), name[i..].to_string()),
            _ => (name.to_string(), String::new()),
        }
    };
    for n in 1u32.. {
        let candidate = dir.join(format!("{stem} ({n}){ext}"));
        if !path_exists(&candidate) {
            return candidate;
        }
    }
    unreachable!()
}

/// Ruta absoluta normalizada: resuelve enlaces y "." / ".." en la parte
/// que ya existe, y el resto de forma léxica. Sirve para comparar
/// "¿esto está dentro de aquello?" sin que un ".." o un enlace engañe.
fn normalized_abs(path: &Path) -> PathBuf {
    let abs = if path.is_absolute() {
        path.to_path_buf()
    } else {
        std::env::current_dir()
            .unwrap_or_else(|_| PathBuf::from("/"))
            .join(path)
    };
    for ancestor in abs.ancestors() {
        if let Ok(canon) = fs::canonicalize(ancestor) {
            let mut out = canon;
            if let Ok(rest) = abs.strip_prefix(ancestor) {
                for part in rest.components() {
                    match part {
                        Component::Normal(s) => out.push(s),
                        Component::ParentDir => {
                            out.pop();
                        }
                        _ => {}
                    }
                }
            }
            return out;
        }
    }
    abs
}

/// ¿`child` es `parent` o está dentro de `parent`?
fn is_within(child: &Path, parent: &Path) -> bool {
    let child = normalized_abs(child);
    let parent = normalized_abs(parent);
    child == parent || child.starts_with(&parent)
}

/// Valida un nombre nuevo (renombrar / crear carpeta).
pub(crate) fn validate_name(name: &str) -> Result<(), PlumaError> {
    if name.is_empty() || name == "." || name == ".." || name.contains('/') || name.contains('\0') {
        return Err(PlumaError::Io {
            detail: format!("Nombre no válido: «{name}»"),
        });
    }
    Ok(())
}

fn modified_ms(meta: &fs::Metadata) -> i64 {
    meta.modified()
        .ok()
        .and_then(|t| t.duration_since(UNIX_EPOCH).ok())
        .map(|d| d.as_millis() as i64)
        .unwrap_or(0)
}

/// Aplica `f` a cada elemento, en paralelo con hilos del sistema cuando
/// hay muchos (mismo patrón que list_dir: en Android cada stat pasa por
/// FUSE y en paralelo se esconde esa latencia).
fn parallel_map<T, R, F>(items: Vec<T>, f: F) -> Vec<R>
where
    T: Send,
    R: Send,
    F: Fn(T) -> R + Sync,
{
    if items.len() <= 48 {
        return items.into_iter().map(f).collect();
    }
    let threads = std::thread::available_parallelism()
        .map(|n| n.get())
        .unwrap_or(4)
        .clamp(2, 8);
    let chunk = items.len().div_ceil(threads);
    let mut chunks: Vec<Vec<T>> = Vec::new();
    let mut rest = items.into_iter();
    loop {
        let part: Vec<T> = rest.by_ref().take(chunk).collect();
        if part.is_empty() {
            break;
        }
        chunks.push(part);
    }
    std::thread::scope(|scope| {
        let handles: Vec<_> = chunks
            .into_iter()
            .map(|part| scope.spawn(|| part.into_iter().map(|item| f(item)).collect::<Vec<_>>()))
            .collect();
        let mut all = Vec::new();
        for h in handles {
            if let Ok(part) = h.join() {
                all.extend(part);
            }
        }
        all
    })
}

/// Copia recursiva a una ruta destino exacta (ya libre). No sigue
/// enlaces a carpetas; un enlace a archivo copia el contenido.
fn copy_recursive(src: &Path, dest: &Path) -> Result<(), String> {
    let meta = fs::symlink_metadata(src).map_err(|e| describe_io(&e))?;
    let file_type = meta.file_type();
    if file_type.is_symlink() {
        match fs::metadata(src) {
            Ok(target) if target.is_file() => {
                fs::copy(src, dest).map_err(|e| describe_io(&e))?;
                Ok(())
            }
            Ok(_) => Err("es un enlace a una carpeta y no se sigue".to_string()),
            Err(e) => Err(describe_io(&e)),
        }
    } else if file_type.is_dir() {
        fs::create_dir(dest).map_err(|e| describe_io(&e))?;
        let read = fs::read_dir(src).map_err(|e| describe_io(&e))?;
        // Un elemento que falla no detiene el resto de la carpeta.
        let mut first_error: Option<String> = None;
        for item in read {
            let result = match item {
                Ok(entry) => copy_recursive(&entry.path(), &dest.join(entry.file_name())),
                Err(e) => Err(describe_io(&e)),
            };
            if let Err(e) = result {
                if first_error.is_none() {
                    first_error = Some(e);
                }
            }
        }
        match first_error {
            Some(e) => Err(e),
            None => Ok(()),
        }
    } else if file_type.is_file() {
        fs::copy(src, dest).map_err(|e| describe_io(&e))?;
        Ok(())
    } else {
        Err("tipo de archivo no compatible".to_string())
    }
}

/// Borra un archivo o una carpeta con todo su contenido. Un enlace se
/// borra como enlace, sin tocar a dónde apunta.
fn remove_recursive(path: &Path) -> Result<(), String> {
    let meta = fs::symlink_metadata(path).map_err(|e| describe_io(&e))?;
    if meta.is_dir() {
        fs::remove_dir_all(path).map_err(|e| describe_io(&e))
    } else {
        fs::remove_file(path).map_err(|e| describe_io(&e))
    }
}

/// Mueve a una ruta destino exacta: rename primero y, si es otro
/// filesystem (EXDEV), copiar + borrar.
fn move_to_exact(src: &Path, dest: &Path) -> Result<(), String> {
    match fs::rename(src, dest) {
        Ok(()) => Ok(()),
        // 18 = EXDEV en Linux/Android: origen y destino en distinto
        // filesystem (p. ej. memoria interna -> tarjeta SD).
        Err(e) if e.raw_os_error() == Some(18) => {
            copy_recursive(src, dest)?;
            remove_recursive(src)
                .map_err(|e| format!("se copió pero no se pudo borrar el original: {e}"))
        }
        Err(e) => Err(describe_io(&e)),
    }
}

/// Convierte un DirEntry en Entry. Solo los archivos (y enlaces, para
/// resolver a dónde apuntan) piden metadatos; las carpetas no los necesitan
/// para esta pantalla.
fn to_entry(item: DirEntry) -> Entry {
    let name = item
        .file_name()
        .into_string()
        .unwrap_or_else(|os| os.to_string_lossy().into_owned());

    // file_type() viene del listado del directorio (d_type): no es un stat.
    let is_plain_dir = item.file_type().map(|t| t.is_dir()).unwrap_or(false);
    if is_plain_dir {
        return Entry {
            name,
            is_dir: true,
            size_bytes: 0,
            modified_ms: 0,
        };
    }

    // Una sola metadata(): sigue enlaces y trae tamaño + fecha juntos.
    let meta = item.metadata().ok();
    let is_dir = meta.as_ref().map(|m| m.is_dir()).unwrap_or(false);
    Entry {
        name,
        is_dir,
        size_bytes: if is_dir {
            0
        } else {
            meta.as_ref().map(|m| m.len()).unwrap_or(0)
        },
        modified_ms: meta
            .as_ref()
            .and_then(|m| m.modified().ok())
            .and_then(|t| t.duration_since(UNIX_EPOCH).ok())
            .map(|d| d.as_millis() as i64)
            .unwrap_or(0),
    }
}

/// Lista el contenido de una carpeta. Carpetas primero, luego archivos,
/// cada grupo ordenado por nombre sin importar mayúsculas.
#[uniffi::export]
pub fn list_dir(path: String) -> Result<Listing, PlumaError> {
    let start = Instant::now();
    let read = fs::read_dir(Path::new(&path)).map_err(io_err)?;

    // Un elemento ilegible no tumba todo el listado.
    let items: Vec<DirEntry> = read.filter_map(|i| i.ok()).collect();

    // Metadatos en paralelo solo si la carpeta es grande: crear hilos
    // también cuesta, y en carpetas chicas no compensa.
    let mut entries: Vec<Entry> = if items.len() > 48 {
        let threads = std::thread::available_parallelism()
            .map(|n| n.get())
            .unwrap_or(4)
            .clamp(2, 8);
        let chunk = items.len().div_ceil(threads);
        let mut chunks: Vec<Vec<DirEntry>> = Vec::new();
        let mut rest = items.into_iter();
        loop {
            let part: Vec<DirEntry> = rest.by_ref().take(chunk).collect();
            if part.is_empty() {
                break;
            }
            chunks.push(part);
        }
        std::thread::scope(|scope| {
            let handles: Vec<_> = chunks
                .into_iter()
                .map(|part| {
                    scope.spawn(move || part.into_iter().map(to_entry).collect::<Vec<_>>())
                })
                .collect();
            let mut all = Vec::new();
            for h in handles {
                // Si un hilo fallara, se pierde solo su pedazo, no la app.
                if let Ok(part) = h.join() {
                    all.extend(part);
                }
            }
            all
        })
    } else {
        items.into_iter().map(to_entry).collect()
    };

    // Clave calculada una vez por elemento (antes: dos to_lowercase()
    // con asignación de memoria en cada comparación).
    entries.sort_by_cached_key(|e| (Reverse(e.is_dir), e.name.to_lowercase()));

    Ok(Listing {
        path,
        entries,
        elapsed_us: start.elapsed().as_micros() as u64,
    })
}

/// Escanea recursivamente desde `root` y devuelve solo archivos.
/// Salta la papelera (.PlumaTrash), las miniaturas de Android
/// (carpetas `.thumbnails`, v0.1.11: son ruido que inflaba las
/// categorías; la navegación por carpetas con list_dir sí las
/// muestra si Kevin entra a mano), Android/data y Android/obb
/// (relativos a root), los enlaces a carpetas y las carpetas ilegibles.
/// Sin límite artificial de resultados: Kotlin ordena/filtra encima.
#[uniffi::export]
pub fn scan_files(root: String) -> Result<ScanResult, PlumaError> {
    let start = Instant::now();
    let root_path = Path::new(&root);
    let meta = fs::metadata(root_path).map_err(|e| PlumaError::Io {
        detail: format!(
            "No se pudo escanear «{}»: {}",
            display_name(root_path),
            describe_io(&e)
        ),
    })?;
    if !meta.is_dir() {
        return Err(PlumaError::Io {
            detail: format!("«{}» no es una carpeta", display_name(root_path)),
        });
    }

    // Primero se juntan las rutas (recorrido secuencial de carpetas) y
    // luego los metadatos se piden en paralelo, como en list_dir.
    let mut files: Vec<PathBuf> = Vec::new();
    let mut stack: Vec<PathBuf> = vec![root_path.to_path_buf()];
    let mut is_root = true;
    while let Some(dir) = stack.pop() {
        let read = match fs::read_dir(&dir) {
            Ok(read) => read,
            Err(e) => {
                // Una subcarpeta ilegible no tumba el escaneo; la raíz sí.
                if is_root {
                    return Err(PlumaError::Io {
                        detail: format!(
                            "No se pudo escanear «{}»: {}",
                            display_name(root_path),
                            describe_io(&e)
                        ),
                    });
                }
                continue;
            }
        };
        is_root = false;
        for item in read {
            let Ok(entry) = item else { continue };
            let Ok(file_type) = entry.file_type() else {
                continue;
            };
            if file_type.is_dir() {
                let dir_name = entry.file_name().to_string_lossy().into_owned();
                if dir_name == ".PlumaTrash" || dir_name == ".thumbnails" {
                    continue;
                }
                let path = entry.path();
                if let Ok(relative) = path.strip_prefix(root_path) {
                    if relative == Path::new("Android/data")
                        || relative == Path::new("Android/obb")
                    {
                        continue;
                    }
                }
                stack.push(path);
            } else if file_type.is_file() {
                files.push(entry.path());
            } else if file_type.is_symlink() {
                // Enlace a archivo: cuenta como archivo. A carpeta: no
                // se sigue (evita ciclos y salir del almacenamiento).
                if let Ok(target) = fs::metadata(entry.path()) {
                    if target.is_file() {
                        files.push(entry.path());
                    }
                }
            }
        }
    }

    let items: Vec<FileItem> = parallel_map(files, |path| {
        let meta = fs::metadata(&path).ok()?;
        if !meta.is_file() {
            return None;
        }
        Some(FileItem {
            name: display_name(&path),
            path: path.to_string_lossy().into_owned(),
            is_dir: false,
            size_bytes: meta.len(),
            modified_ms: modified_ms(&meta),
        })
    })
    .into_iter()
    .flatten()
    .collect();

    Ok(ScanResult {
        items,
        elapsed_us: start.elapsed().as_micros() as u64,
    })
}

/// Copia archivos y carpetas (recursivo) a `dest_dir`, creándolo si no
/// existe. Si el nombre ya está ocupado usa "nombre (1).ext", etc.
#[uniffi::export]
pub fn copy_items(paths: Vec<String>, dest_dir: String) -> OpResult {
    let mut result = OpResult {
        succeeded: 0,
        failed: 0,
        errors: Vec::new(),
    };
    let dest = Path::new(&dest_dir);
    for path in &paths {
        let src = Path::new(path);
        let name = display_name(src);
        let outcome = (|| -> Result<(), String> {
            let meta = fs::symlink_metadata(src).map_err(|e| describe_io(&e))?;
            if meta.is_dir() && is_within(dest, src) {
                return Err("no se puede copiar una carpeta dentro de sí misma".to_string());
            }
            fs::create_dir_all(dest).map_err(|e| {
                format!("no se pudo crear la carpeta destino: {}", describe_io(&e))
            })?;
            let target = unique_dest(dest, &name, meta.is_dir());
            copy_recursive(src, &target)
        })();
        match outcome {
            Ok(()) => result.succeeded += 1,
            Err(reason) => {
                result.failed += 1;
                result
                    .errors
                    .push(format!("No se pudo copiar «{name}»: {reason}"));
            }
        }
    }
    result
}

/// Mueve archivos y carpetas a `dest_dir` (rename, o copiar + borrar si
/// es otro filesystem). Nombre único si el destino ya existe.
#[uniffi::export]
pub fn move_items(paths: Vec<String>, dest_dir: String) -> OpResult {
    let mut result = OpResult {
        succeeded: 0,
        failed: 0,
        errors: Vec::new(),
    };
    let dest = Path::new(&dest_dir);
    for path in &paths {
        let src = Path::new(path);
        let name = display_name(src);
        let outcome = (|| -> Result<(), String> {
            let meta = fs::symlink_metadata(src).map_err(|e| describe_io(&e))?;
            // Ya está en esa carpeta: nada que mover.
            if normalized_abs(&dest.join(&name)) == normalized_abs(src) {
                return Ok(());
            }
            if meta.is_dir() && is_within(dest, src) {
                return Err("no se puede mover una carpeta dentro de sí misma".to_string());
            }
            fs::create_dir_all(dest).map_err(|e| {
                format!("no se pudo crear la carpeta destino: {}", describe_io(&e))
            })?;
            let target = unique_dest(dest, &name, meta.is_dir());
            move_to_exact(src, &target)
        })();
        match outcome {
            Ok(()) => result.succeeded += 1,
            Err(reason) => {
                result.failed += 1;
                result
                    .errors
                    .push(format!("No se pudo mover «{name}»: {reason}"));
            }
        }
    }
    result
}

/// Renombra un elemento en su misma carpeta y devuelve la ruta nueva.
/// No sobrescribe: si el destino ya existe, da error.
#[uniffi::export]
pub fn rename_item(path: String, new_name: String) -> Result<String, PlumaError> {
    validate_name(&new_name)?;
    let src = Path::new(&path);
    if !path_exists(src) {
        return Err(PlumaError::Io {
            detail: format!("No se pudo renombrar «{}»: no existe", display_name(src)),
        });
    }
    let parent = src.parent().unwrap_or_else(|| Path::new(""));
    let target = parent.join(&new_name);
    if normalized_abs(&target) == normalized_abs(src) {
        return Ok(path);
    }
    if path_exists(&target) {
        return Err(PlumaError::Io {
            detail: format!("Ya existe «{new_name}» en esa carpeta"),
        });
    }
    fs::rename(src, &target).map_err(|e| PlumaError::Io {
        detail: format!(
            "No se pudo renombrar «{}»: {}",
            display_name(src),
            describe_io(&e)
        ),
    })?;
    Ok(target.to_string_lossy().into_owned())
}

/// Crea una carpeta dentro de `parent` y devuelve su ruta.
/// Si ya existe algo con ese nombre, da error.
#[uniffi::export]
pub fn create_folder(parent: String, name: String) -> Result<String, PlumaError> {
    validate_name(&name)?;
    let target = Path::new(&parent).join(&name);
    if path_exists(&target) {
        return Err(PlumaError::Io {
            detail: format!("Ya existe «{name}» en esa carpeta"),
        });
    }
    fs::create_dir(&target).map_err(|e| PlumaError::Io {
        detail: format!("No se pudo crear «{name}»: {}", describe_io(&e)),
    })?;
    Ok(target.to_string_lossy().into_owned())
}

/// Mueve elementos a la papelera (`trash_dir`, se crea si no existe)
/// con nombre único, y devuelve los pares original/papelera para
/// deshacer o restaurar.
#[uniffi::export]
pub fn trash_items(paths: Vec<String>, trash_dir: String) -> TrashResult {
    let mut result = TrashResult {
        records: Vec::new(),
        failed: 0,
        errors: Vec::new(),
    };
    let trash = Path::new(&trash_dir);
    for path in &paths {
        let src = Path::new(path);
        let name = display_name(src);
        let outcome = (|| -> Result<PathBuf, String> {
            let meta = fs::symlink_metadata(src).map_err(|e| describe_io(&e))?;
            if is_within(src, trash) {
                return Err("ya está en la papelera".to_string());
            }
            fs::create_dir_all(trash)
                .map_err(|e| format!("no se pudo crear la papelera: {}", describe_io(&e)))?;
            let target = unique_dest(trash, &name, meta.is_dir());
            move_to_exact(src, &target)?;
            Ok(target)
        })();
        match outcome {
            Ok(target) => result.records.push(TrashRecord {
                original_path: path.clone(),
                trashed_path: target.to_string_lossy().into_owned(),
            }),
            Err(reason) => {
                result.failed += 1;
                result.errors.push(format!(
                    "No se pudo mover «{name}» a la papelera: {reason}"
                ));
            }
        }
    }
    result
}

/// Restaura elementos de la papelera a su ruta original. Crea la
/// carpeta padre si falta; si el destino ya existe, usa nombre único.
#[uniffi::export]
pub fn restore_items(records: Vec<TrashRecord>) -> OpResult {
    let mut result = OpResult {
        succeeded: 0,
        failed: 0,
        errors: Vec::new(),
    };
    for record in &records {
        let src = Path::new(&record.trashed_path);
        let original = Path::new(&record.original_path);
        let name = display_name(original);
        let outcome = (|| -> Result<(), String> {
            let meta = fs::symlink_metadata(src).map_err(|e| describe_io(&e))?;
            if normalized_abs(src) == normalized_abs(original) {
                return Ok(());
            }
            let parent = match original.parent() {
                Some(p) if !p.as_os_str().is_empty() => p.to_path_buf(),
                _ => PathBuf::from("."),
            };
            fs::create_dir_all(&parent).map_err(|e| {
                format!("no se pudo crear la carpeta destino: {}", describe_io(&e))
            })?;
            let target = if path_exists(original) {
                unique_dest(&parent, &name, meta.is_dir())
            } else {
                original.to_path_buf()
            };
            move_to_exact(src, &target)
        })();
        match outcome {
            Ok(()) => result.succeeded += 1,
            Err(reason) => {
                result.failed += 1;
                result
                    .errors
                    .push(format!("No se pudo restaurar «{name}»: {reason}"));
            }
        }
    }
    result
}

/// Borrado permanente, SOLO dentro de la papelera: cualquier ruta sin
/// un componente `.PlumaTrash` (ya resueltos ".." y enlaces) se rechaza
/// sin tocarla. Guardia de seguridad, no negociable.
#[uniffi::export]
pub fn delete_permanent(paths: Vec<String>) -> OpResult {
    let mut result = OpResult {
        succeeded: 0,
        failed: 0,
        errors: Vec::new(),
    };
    for path in &paths {
        let target = Path::new(path);
        let name = display_name(target);
        let outcome = (|| -> Result<(), String> {
            let normalized = normalized_abs(target);
            let in_trash = normalized
                .components()
                .any(|c| matches!(c, Component::Normal(s) if s == ".PlumaTrash"));
            if !in_trash {
                return Err(
                    "solo se puede borrar definitivamente desde la papelera".to_string(),
                );
            }
            if !path_exists(target) {
                return Err("no existe".to_string());
            }
            remove_recursive(target)
        })();
        match outcome {
            Ok(()) => result.succeeded += 1,
            Err(reason) => {
                result.failed += 1;
                result
                    .errors
                    .push(format!("No se pudo borrar «{name}»: {reason}"));
            }
        }
    }
    result
}

/// Tamaño total de una carpeta: suma recursiva de sus archivos, sin
/// seguir enlaces a carpetas. Lo ilegible se salta.
#[uniffi::export]
pub fn folder_size(path: String) -> Result<u64, PlumaError> {
    let root = Path::new(&path);
    let meta = fs::metadata(root).map_err(|e| PlumaError::Io {
        detail: format!(
            "No se pudo medir «{}»: {}",
            display_name(root),
            describe_io(&e)
        ),
    })?;
    if meta.is_file() {
        return Ok(meta.len());
    }
    if !meta.is_dir() {
        return Ok(0);
    }

    let mut files: Vec<PathBuf> = Vec::new();
    let mut stack: Vec<PathBuf> = vec![root.to_path_buf()];
    while let Some(dir) = stack.pop() {
        let Ok(read) = fs::read_dir(&dir) else {
            continue;
        };
        for item in read {
            let Ok(entry) = item else { continue };
            let Ok(file_type) = entry.file_type() else {
                continue;
            };
            if file_type.is_dir() {
                stack.push(entry.path());
            } else if file_type.is_file() {
                files.push(entry.path());
            } else if file_type.is_symlink() {
                if let Ok(target) = fs::metadata(entry.path()) {
                    if target.is_file() {
                        files.push(entry.path());
                    }
                }
            }
        }
    }

    let sizes = parallel_map(files, |file| {
        fs::metadata(&file).map(|m| m.len()).unwrap_or(0)
    });
    Ok(sizes.into_iter().sum())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn lista_carpetas_primero_y_ordenadas() {
        let base = std::env::temp_dir().join(format!("pluma-test-{}", std::process::id()));
        let _ = fs::remove_dir_all(&base);
        fs::create_dir_all(base.join("zeta")).unwrap();
        fs::create_dir_all(base.join("Alfa")).unwrap();
        fs::write(base.join("b.txt"), b"12345").unwrap();
        fs::write(base.join("a.txt"), b"12").unwrap();

        let listing = list_dir(base.to_string_lossy().into_owned()).unwrap();
        let names: Vec<&str> = listing.entries.iter().map(|e| e.name.as_str()).collect();
        assert_eq!(names, vec!["Alfa", "zeta", "a.txt", "b.txt"]);
        assert!(listing.entries[0].is_dir);
        assert_eq!(listing.entries[3].size_bytes, 5);

        let _ = fs::remove_dir_all(&base);
    }

    #[test]
    fn carpeta_grande_en_paralelo_completa_y_ordenada() {
        let base = std::env::temp_dir().join(format!("pluma-test-big-{}", std::process::id()));
        let _ = fs::remove_dir_all(&base);
        fs::create_dir_all(&base).unwrap();
        for i in 0..300 {
            fs::write(base.join(format!("foto{i:04}.jpg")), b"123").unwrap();
        }
        fs::create_dir_all(base.join("Camera")).unwrap();

        let listing = list_dir(base.to_string_lossy().into_owned()).unwrap();
        assert_eq!(listing.entries.len(), 301);
        assert_eq!(listing.entries[0].name, "Camera");
        assert!(listing.entries[0].is_dir);
        assert_eq!(listing.entries[1].name, "foto0000.jpg");
        assert_eq!(listing.entries[300].name, "foto0299.jpg");
        assert!(listing.entries.iter().all(|e| e.is_dir || e.size_bytes == 3));

        let _ = fs::remove_dir_all(&base);
    }

    #[test]
    fn carpeta_inexistente_da_error() {
        assert!(list_dir("/no/existe/pluma".to_string()).is_err());
    }

    /// Carpeta temporal única por test (nunca archivos reales).
    fn temp_base(tag: &str) -> PathBuf {
        use std::sync::atomic::{AtomicU32, Ordering};
        static COUNTER: AtomicU32 = AtomicU32::new(0);
        let n = COUNTER.fetch_add(1, Ordering::SeqCst);
        let base = std::env::temp_dir().join(format!(
            "pluma-test-{tag}-{}-{n}",
            std::process::id()
        ));
        let _ = fs::remove_dir_all(&base);
        fs::create_dir_all(&base).unwrap();
        base
    }

    fn s(path: &Path) -> String {
        path.to_string_lossy().into_owned()
    }

    #[test]
    fn scan_encuentra_anidados_y_salta_papelera_y_android() {
        let base = temp_base("scan");
        fs::write(base.join("a.txt"), b"123").unwrap();
        fs::create_dir_all(base.join("sub/interna")).unwrap();
        fs::write(base.join("sub/b.jpg"), b"12345").unwrap();
        fs::write(base.join("sub/interna/c.mp3"), b"1").unwrap();
        fs::create_dir_all(base.join(".PlumaTrash")).unwrap();
        fs::write(base.join(".PlumaTrash/borrado.txt"), b"x").unwrap();
        fs::create_dir_all(base.join("Android/data/com.app")).unwrap();
        fs::write(base.join("Android/data/com.app/d.txt"), b"x").unwrap();
        fs::create_dir_all(base.join("Android/obb")).unwrap();
        fs::write(base.join("Android/obb/e.obb"), b"x").unwrap();
        fs::create_dir_all(base.join("Android/media")).unwrap();
        fs::write(base.join("Android/media/f.txt"), b"12").unwrap();

        let result = scan_files(s(&base)).unwrap();
        let mut names: Vec<&str> = result.items.iter().map(|i| i.name.as_str()).collect();
        names.sort();
        assert_eq!(names, vec!["a.txt", "b.jpg", "c.mp3", "f.txt"]);
        assert!(result.items.iter().all(|i| !i.is_dir));
        let b = result.items.iter().find(|i| i.name == "b.jpg").unwrap();
        assert_eq!(b.size_bytes, 5);
        assert!(b.path.ends_with("sub/b.jpg"));

        assert!(scan_files(s(&base.join("no-existe"))).is_err());
        let _ = fs::remove_dir_all(&base);
    }

    #[test]
    fn scan_excluye_miniaturas_de_android() {
        // v0.1.11: las carpetas .thumbnails (miniaturas que genera
        // Android) no entran al índice de categorías/recientes/
        // grandes/búsqueda global. Solo el segmento exacto: carpetas
        // como "fotos.thumbnails" o ".thumbnails2" sí cuentan.
        let base = temp_base("thumbnails");
        fs::create_dir_all(base.join("Pictures/.thumbnails")).unwrap();
        fs::write(base.join("Pictures/.thumbnails/mini.jpg"), b"x").unwrap();
        fs::create_dir_all(base.join("Movies/.thumbnails/interna")).unwrap();
        fs::write(base.join("Movies/.thumbnails/interna/mini.mp4"), b"x").unwrap();
        fs::create_dir_all(base.join(".thumbnails")).unwrap();
        fs::write(base.join(".thumbnails/raiz.jpg"), b"x").unwrap();
        fs::write(base.join("Pictures/real.jpg"), b"123").unwrap();
        fs::create_dir_all(base.join("fotos.thumbnails")).unwrap();
        fs::write(base.join("fotos.thumbnails/vale.jpg"), b"1").unwrap();
        fs::create_dir_all(base.join(".thumbnails2")).unwrap();
        fs::write(base.join(".thumbnails2/vale2.jpg"), b"1").unwrap();

        let result = scan_files(s(&base)).unwrap();
        let mut names: Vec<&str> = result.items.iter().map(|i| i.name.as_str()).collect();
        names.sort();
        assert_eq!(names, vec!["real.jpg", "vale.jpg", "vale2.jpg"]);

        // La navegación por carpetas no se toca: list_dir sí muestra
        // la carpeta .thumbnails y su contenido si se entra a mano.
        let listing = list_dir(s(&base.join("Pictures"))).unwrap();
        assert!(listing.entries.iter().any(|e| e.name == ".thumbnails" && e.is_dir));
        let inside = list_dir(s(&base.join("Pictures/.thumbnails"))).unwrap();
        assert!(inside.entries.iter().any(|e| e.name == "mini.jpg"));

        let _ = fs::remove_dir_all(&base);
    }

    #[cfg(unix)]
    #[test]
    fn scan_y_folder_size_no_siguen_enlaces_a_carpetas() {
        let base = temp_base("symlink");
        fs::create_dir_all(base.join("real")).unwrap();
        fs::write(base.join("real/dentro.txt"), b"1234567").unwrap();
        std::os::unix::fs::symlink(base.join("real"), base.join("enlace")).unwrap();

        let result = scan_files(s(&base)).unwrap();
        assert_eq!(result.items.len(), 1);
        assert_eq!(result.items[0].name, "dentro.txt");
        assert_eq!(folder_size(s(&base)).unwrap(), 7);

        let _ = fs::remove_dir_all(&base);
    }

    #[test]
    fn copy_con_colision_renombra_y_copia_carpeta_recursiva() {
        let base = temp_base("copy");
        fs::write(base.join("foto.jpg"), b"nueva").unwrap();
        fs::create_dir_all(base.join("Carpeta/sub")).unwrap();
        fs::write(base.join("Carpeta/uno.txt"), b"1").unwrap();
        fs::write(base.join("Carpeta/sub/dos.txt"), b"22").unwrap();
        let dest = base.join("destino");
        fs::create_dir_all(&dest).unwrap();
        fs::write(dest.join("foto.jpg"), b"vieja!").unwrap();

        let result = copy_items(
            vec![s(&base.join("foto.jpg")), s(&base.join("Carpeta"))],
            s(&dest),
        );
        assert_eq!(result.succeeded, 2);
        assert_eq!(result.failed, 0);
        assert_eq!(fs::read(dest.join("foto.jpg")).unwrap(), b"vieja!");
        assert_eq!(fs::read(dest.join("foto (1).jpg")).unwrap(), b"nueva");
        assert_eq!(fs::read(dest.join("Carpeta/uno.txt")).unwrap(), b"1");
        assert_eq!(fs::read(dest.join("Carpeta/sub/dos.txt")).unwrap(), b"22");
        // El original sigue ahí (copiar no mueve).
        assert!(base.join("foto.jpg").exists());

        // dest_dir que no existe se crea.
        let nuevo = base.join("nuevo/anidado");
        let result = copy_items(vec![s(&base.join("foto.jpg"))], s(&nuevo));
        assert_eq!(result.succeeded, 1);
        assert!(nuevo.join("foto.jpg").exists());

        let _ = fs::remove_dir_all(&base);
    }

    #[test]
    fn copy_dentro_de_si_mismo_falla() {
        let base = temp_base("copy-self");
        fs::create_dir_all(base.join("Carpeta/dentro")).unwrap();
        fs::write(base.join("Carpeta/archivo.txt"), b"x").unwrap();

        let result = copy_items(
            vec![s(&base.join("Carpeta"))],
            s(&base.join("Carpeta/dentro")),
        );
        assert_eq!(result.succeeded, 0);
        assert_eq!(result.failed, 1);
        assert!(result.errors[0].contains("Carpeta"));
        assert!(!base.join("Carpeta/dentro/Carpeta").exists());

        let result = copy_items(vec![s(&base.join("Carpeta"))], s(&base.join("Carpeta")));
        assert_eq!(result.failed, 1);

        let _ = fs::remove_dir_all(&base);
    }

    #[test]
    fn move_funciona_con_colision_y_rechaza_dentro_de_si_mismo() {
        let base = temp_base("move");
        fs::write(base.join("doc.txt"), b"contenido").unwrap();
        fs::create_dir_all(base.join("Carpeta")).unwrap();
        fs::write(base.join("Carpeta/x.txt"), b"x").unwrap();
        let dest = base.join("destino");
        fs::create_dir_all(&dest).unwrap();
        fs::write(dest.join("doc.txt"), b"otro").unwrap();

        let result = move_items(
            vec![s(&base.join("doc.txt")), s(&base.join("Carpeta"))],
            s(&dest),
        );
        assert_eq!(result.succeeded, 2);
        assert_eq!(result.failed, 0);
        assert!(!base.join("doc.txt").exists());
        assert!(!base.join("Carpeta").exists());
        assert_eq!(fs::read(dest.join("doc.txt")).unwrap(), b"otro");
        assert_eq!(fs::read(dest.join("doc (1).txt")).unwrap(), b"contenido");
        assert_eq!(fs::read(dest.join("Carpeta/x.txt")).unwrap(), b"x");

        // Mover una carpeta dentro de sí misma se rechaza.
        let result = move_items(vec![s(&dest.join("Carpeta"))], s(&dest.join("Carpeta")));
        assert_eq!(result.failed, 1);
        assert!(dest.join("Carpeta/x.txt").exists());

        let _ = fs::remove_dir_all(&base);
    }

    #[test]
    fn rename_valida_y_no_sobrescribe() {
        let base = temp_base("rename");
        fs::write(base.join("viejo.txt"), b"1").unwrap();
        fs::write(base.join("ocupado.txt"), b"2").unwrap();

        let new_path = rename_item(s(&base.join("viejo.txt")), "nuevo.txt".to_string()).unwrap();
        assert_eq!(new_path, s(&base.join("nuevo.txt")));
        assert!(base.join("nuevo.txt").exists());
        assert!(!base.join("viejo.txt").exists());

        // No sobrescribe.
        assert!(rename_item(s(&base.join("nuevo.txt")), "ocupado.txt".to_string()).is_err());
        assert_eq!(fs::read(base.join("ocupado.txt")).unwrap(), b"2");
        assert!(base.join("nuevo.txt").exists());

        // Nombres no válidos.
        for bad in ["", ".", "..", "a/b.txt"] {
            assert!(
                rename_item(s(&base.join("nuevo.txt")), bad.to_string()).is_err(),
                "debió rechazar {bad:?}"
            );
        }
        assert!(base.join("nuevo.txt").exists());

        // create_folder: crea, no duplica, valida.
        let created = create_folder(s(&base), "Nueva carpeta".to_string()).unwrap();
        assert_eq!(created, s(&base.join("Nueva carpeta")));
        assert!(base.join("Nueva carpeta").is_dir());
        assert!(create_folder(s(&base), "Nueva carpeta".to_string()).is_err());
        assert!(create_folder(s(&base), "a/b".to_string()).is_err());

        let _ = fs::remove_dir_all(&base);
    }

    #[test]
    fn trash_y_restore_ida_y_vuelta() {
        let base = temp_base("trash");
        fs::write(base.join("foto.jpg"), b"foto").unwrap();
        fs::create_dir_all(base.join("Carpeta")).unwrap();
        fs::write(base.join("Carpeta/x.txt"), b"x").unwrap();
        let trash = base.join(".PlumaTrash");

        let result = trash_items(
            vec![s(&base.join("foto.jpg")), s(&base.join("Carpeta"))],
            s(&trash),
        );
        assert_eq!(result.failed, 0);
        assert_eq!(result.records.len(), 2);
        assert!(!base.join("foto.jpg").exists());
        assert!(!base.join("Carpeta").exists());
        for record in &result.records {
            assert!(Path::new(&record.trashed_path).exists());
        }

        // Lo que ya está en la papelera no se vuelve a tirar.
        let again = trash_items(vec![result.records[0].trashed_path.clone()], s(&trash));
        assert_eq!(again.failed, 1);
        assert!(again.records.is_empty());

        // Restaurar con el destino ocupado usa nombre único.
        fs::write(base.join("foto.jpg"), b"otra foto").unwrap();
        let restored = restore_items(result.records.clone());
        assert_eq!(restored.succeeded, 2);
        assert_eq!(restored.failed, 0);
        assert_eq!(fs::read(base.join("foto.jpg")).unwrap(), b"otra foto");
        assert_eq!(fs::read(base.join("foto (1).jpg")).unwrap(), b"foto");
        assert_eq!(fs::read(base.join("Carpeta/x.txt")).unwrap(), b"x");

        // Restaurar crea la carpeta padre si ya no existe.
        fs::create_dir_all(base.join("gone")).unwrap();
        fs::write(base.join("gone/y.txt"), b"y").unwrap();
        let trashed = trash_items(vec![s(&base.join("gone/y.txt"))], s(&trash));
        fs::remove_dir_all(base.join("gone")).unwrap();
        let restored = restore_items(trashed.records);
        assert_eq!(restored.succeeded, 1);
        assert_eq!(fs::read(base.join("gone/y.txt")).unwrap(), b"y");

        let _ = fs::remove_dir_all(&base);
    }

    #[test]
    fn delete_permanent_solo_dentro_de_la_papelera() {
        let base = temp_base("delete");
        fs::write(base.join("importante.txt"), b"no tocar").unwrap();
        let trash = base.join(".PlumaTrash");
        fs::create_dir_all(trash.join("Carpeta")).unwrap();
        fs::write(trash.join("basura.txt"), b"x").unwrap();
        fs::write(trash.join("Carpeta/y.txt"), b"y").unwrap();

        // Fuera de la papelera: se rechaza y no se toca.
        let result = delete_permanent(vec![s(&base.join("importante.txt"))]);
        assert_eq!(result.succeeded, 0);
        assert_eq!(result.failed, 1);
        assert!(base.join("importante.txt").exists());

        // Truco con "..": tampoco.
        let trick = format!("{}/../importante.txt", s(&trash));
        let result = delete_permanent(vec![trick]);
        assert_eq!(result.failed, 1);
        assert!(base.join("importante.txt").exists());

        // Dentro: borra archivo y carpeta recursiva.
        let result = delete_permanent(vec![
            s(&trash.join("basura.txt")),
            s(&trash.join("Carpeta")),
        ]);
        assert_eq!(result.succeeded, 2);
        assert_eq!(result.failed, 0);
        assert!(!trash.join("basura.txt").exists());
        assert!(!trash.join("Carpeta").exists());

        let _ = fs::remove_dir_all(&base);
    }

    #[test]
    fn folder_size_suma_recursivo() {
        let base = temp_base("size");
        fs::write(base.join("a.bin"), vec![0u8; 100]).unwrap();
        fs::create_dir_all(base.join("sub/interna")).unwrap();
        fs::write(base.join("sub/b.bin"), vec![0u8; 50]).unwrap();
        fs::write(base.join("sub/interna/c.bin"), vec![0u8; 7]).unwrap();
        fs::create_dir_all(base.join("vacia")).unwrap();

        assert_eq!(folder_size(s(&base)).unwrap(), 157);
        assert_eq!(folder_size(s(&base.join("vacia"))).unwrap(), 0);
        assert!(folder_size(s(&base.join("no-existe"))).is_err());

        let _ = fs::remove_dir_all(&base);
    }
}
