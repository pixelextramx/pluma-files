//! Comprimidos ZIP, RAR y 7z (v0.1.2; 7z desde v0.3.0).
//!
//! - ZIP: crate `zip` (MIT), solo deflate/store para no inflar la app.
//!   Se puede listar, extraer y crear.
//! - RAR: crate `unrar` (envoltura MIT/Apache del UnRAR de RARLAB, cuya
//!   licencia permite manejar RAR pero no crearlos). Solo listar/extraer
//!   RAR4 y RAR5; crear RAR no se puede ni se intenta.
//! - Seguridad: ninguna ruta interna puede salir de la carpeta destino
//!   (zip slip): se rechazan `..`, rutas absolutas y enlaces simbólicos.
//!   Nunca se sobrescribe: si el nombre ya existe se guarda «nombre (1)»,
//!   igual que al copiar.
//! - Contraseñas (v0.1.3): ZIP ZipCrypto y AES (128/192/256, AE-1/AE-2)
//!   con la feature `aes-crypto`; desde v1.0.6 también se crea ZIP
//!   cifrado AES-256 (`create_zip_password`). RAR4/RAR5 con contraseña, incluidos
//!   nombres cifrados (encabezados). La contraseña solo vive en memoria
//!   durante la llamada: no se guarda en disco ni se escribe en logs.
//!   Sin contraseña (o con una incorrecta) se devuelve un error tipado
//!   para que la pantalla la pida, sin extraer nada a medias.
//! - 7z: crate `sevenz-rust2` 0.28 (Apache-2.0), Rust puro, solo
//!   lectura/extracción (crear 7z no, como RAR). LZMA/LZMA2/BCJ/Delta
//!   y AES-256 con contraseña, incluidos nombres cifrados (encabezado
//!   cifrado). Sin bzip2/ppmd/zstd para no inflar la app: un 7z con
//!   esos métodos raros avisa claro en español.

use crate::{display_name, path_exists, unique_dest, OpResult, PlumaError};
use std::collections::{HashMap, HashSet};
use std::fs::{self, File};
use std::io::{self, Read, Write};
use std::path::{Component, Path, PathBuf};

#[derive(Debug, Clone, uniffi::Record)]
pub struct ArchiveEntry {
    /// Ruta dentro del comprimido, con «/» (ej. "fotos/playa.jpg").
    pub path: String,
    pub name: String,
    pub is_dir: bool,
    pub size_bytes: u64,
    pub compressed_bytes: u64,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct ArchiveListing {
    pub entries: Vec<ArchiveEntry>,
    /// true si alguna entrada (o los nombres) está cifrada: para extraer
    /// hace falta la contraseña aunque el contenido se pueda listar.
    pub needs_password: bool,
}

/// Aviso de progreso para la pantalla (extraer / comprimir).
#[uniffi::export(callback_interface)]
pub trait ProgressCallback: Send + Sync {
    fn on_progress(&self, done: u32, total: u32, name: String);
}

fn err(detail: String) -> PlumaError {
    PlumaError::Io { detail }
}

fn password_required(path: &Path) -> PlumaError {
    PlumaError::PasswordRequired {
        detail: format!(
            "«{}» está protegido con contraseña",
            display_name(path)
        ),
    }
}

fn wrong_password(_path: &Path) -> PlumaError {
    PlumaError::WrongPassword {
        detail: "Contraseña incorrecta, inténtalo de nuevo".to_string(),
    }
}

#[derive(PartialEq)]
enum Format {
    Zip,
    Rar,
    SevenZ,
}

/// Detecta el formato por la firma del archivo, no solo por extensión.
fn detect(path: &Path) -> Result<Format, PlumaError> {
    let mut head = [0u8; 8];
    let mut f = File::open(path).map_err(|e| {
        err(format!(
            "No se pudo abrir «{}»: {}",
            display_name(path),
            crate::describe_io(&e)
        ))
    })?;
    let n = f.read(&mut head).unwrap_or(0);
    if n >= 4 && &head[..4] == b"PK\x03\x04" || n >= 4 && &head[..4] == b"PK\x05\x06" {
        return Ok(Format::Zip);
    }
    if n >= 7 && (&head[..7] == b"Rar!\x1a\x07\x00" || &head[..7] == b"Rar!\x1a\x07\x01") {
        return Ok(Format::Rar);
    }
    if n >= 6 && &head[..6] == b"7z\xbc\xaf'\x1c" {
        return Ok(Format::SevenZ);
    }
    // Sin firma conocida: caer a la extensión (ZIP vacíos raros, etc.).
    match path
        .extension()
        .map(|e| e.to_string_lossy().to_lowercase())
        .as_deref()
    {
        Some("zip") => Ok(Format::Zip),
        Some("rar") => Ok(Format::Rar),
        Some("7z") => Ok(Format::SevenZ),
        _ => Err(err(format!(
            "«{}» no es un archivo ZIP, RAR ni 7z",
            display_name(path)
        ))),
    }
}

/// Ruta interna segura o None si intenta salirse (zip slip).
fn safe_relative(name: &str) -> Option<PathBuf> {
    let normalized = name.replace('\\', "/");
    let mut out = PathBuf::new();
    for part in Path::new(&normalized).components() {
        match part {
            Component::Normal(s) => {
                if s.is_empty() {
                    return None;
                }
                out.push(s);
            }
            Component::CurDir => {}
            // .., raíz, prefijos: fuera.
            _ => return None,
        }
    }
    if out.as_os_str().is_empty() {
        None
    } else {
        Some(out)
    }
}

/// Decide dónde va cada entrada sin sobrescribir nada: el primer nivel
/// se renombra a «nombre (1)» si ya existe en destino, y los duplicados
/// dentro del propio comprimido también.
struct DestMapper {
    dest: PathBuf,
    top_map: HashMap<String, String>,
    used: HashSet<PathBuf>,
}

impl DestMapper {
    fn new(dest: &Path) -> Self {
        DestMapper {
            dest: dest.to_path_buf(),
            top_map: HashMap::new(),
            used: HashSet::new(),
        }
    }

    fn map(&mut self, rel: &Path, is_dir: bool) -> PathBuf {
        let mut parts = rel.components();
        let top = match parts.next() {
            Some(Component::Normal(s)) => s.to_string_lossy().into_owned(),
            _ => return self.dest.clone(),
        };
        let rest: PathBuf = parts.collect();
        let top_is_dir = is_dir || !rest.as_os_str().is_empty();
        let chosen = self
            .top_map
            .entry(top.clone())
            .or_insert_with(|| {
                unique_dest(&self.dest, &top, top_is_dir)
                    .file_name()
                    .map(|n| n.to_string_lossy().into_owned())
                    .unwrap_or(top)
            })
            .clone();
        let mut target = self.dest.join(chosen);
        if !rest.as_os_str().is_empty() {
            target = target.join(&rest);
        }
        if !is_dir {
            // Duplicado dentro del comprimido o choque con algo existente
            // que no sea el primer nivel ya mapeado.
            if self.used.contains(&target) || path_exists(&target) {
                let parent = target.parent().map(|p| p.to_path_buf()).unwrap_or_default();
                let name = target
                    .file_name()
                    .map(|n| n.to_string_lossy().into_owned())
                    .unwrap_or_default();
                target = unique_dest(&parent, &name, false);
            }
            self.used.insert(target.clone());
        }
        target
    }
}

fn entry_name(path: &str) -> String {
    path.trim_end_matches('/')
        .rsplit('/')
        .next()
        .unwrap_or(path)
        .to_string()
}

// ---------- Listar ----------

/// Lista un ZIP/RAR. Si trae contraseña y no se dio, el contenido puede
/// venir igual (ZIP y RAR sin nombres cifrados) con `needs_password`;
/// si los nombres están cifrados (RAR) devuelve `PasswordRequired`.
/// Si se dio contraseña, se verifica contra la primera entrada cifrada
/// para poder avisar «incorrecta» al abrir, no al extraer.
#[uniffi::export]
pub fn list_archive(
    path: String,
    password: Option<String>,
) -> Result<ArchiveListing, PlumaError> {
    let path = Path::new(&path);
    let password = password.filter(|p| !p.is_empty());
    match detect(path)? {
        Format::Zip => list_zip(path, password.as_deref()),
        Format::Rar => list_rar(path, password.as_deref()),
        Format::SevenZ => list_7z(path, password.as_deref()),
    }
}

fn open_zip(path: &Path) -> Result<zip::ZipArchive<File>, PlumaError> {
    let file = File::open(path).map_err(crate::io_err)?;
    zip::ZipArchive::new(file).map_err(|e| {
        err(format!(
            "No se pudo leer el ZIP «{}»: {e}",
            display_name(path)
        ))
    })
}

/// Comprueba la contraseña contra la primera entrada cifrada del ZIP.
/// by_index_decrypt ya valida el byte de control (ZipCrypto) o el valor
/// de verificación (AES); leer un poco más caza casi todo lo demás sin
/// descomprimir un archivo gigante solo para comprobar.
fn verify_zip_password(
    zip: &mut zip::ZipArchive<File>,
    path: &Path,
    password: &str,
) -> Result<(), PlumaError> {
    for i in 0..zip.len() {
        let encrypted = zip
            .by_index_raw(i)
            .map(|e| e.encrypted() && !e.is_dir())
            .unwrap_or(false);
        if !encrypted {
            continue;
        }
        let mut entry = zip
            .by_index_decrypt(i, password.as_bytes())
            .map_err(|e| zip_password_error(path, &e))?;
        let mut buf = [0u8; 8192];
        let mut read_total = 0usize;
        loop {
            match entry.read(&mut buf) {
                Ok(0) => break,
                Ok(n) => {
                    read_total += n;
                    if read_total >= 1 << 20 {
                        break;
                    }
                }
                Err(_) => return Err(wrong_password(path)),
            }
        }
        return Ok(());
    }
    Ok(())
}

fn zip_password_error(path: &Path, e: &zip::result::ZipError) -> PlumaError {
    use zip::result::ZipError;
    match e {
        ZipError::InvalidPassword => wrong_password(path),
        _ => err(format!(
            "No se pudo leer el ZIP «{}»: {e}",
            display_name(path)
        )),
    }
}

fn list_zip(path: &Path, password: Option<&str>) -> Result<ArchiveListing, PlumaError> {
    let mut zip = open_zip(path)?;
    let mut entries = Vec::with_capacity(zip.len());
    let mut needs_password = false;
    for i in 0..zip.len() {
        // by_index_raw: lista también entradas con contraseña.
        let e = zip.by_index_raw(i).map_err(|e| err(e.to_string()))?;
        needs_password |= e.encrypted();
        let name = e.name().map(|c| c.into_owned()).unwrap_or_else(|_| String::from_utf8_lossy(e.name_raw()).into_owned());
        entries.push(ArchiveEntry {
            name: entry_name(&name),
            path: name.trim_end_matches('/').to_string(),
            is_dir: e.is_dir(),
            size_bytes: e.size(),
            compressed_bytes: e.compressed_size(),
        });
    }
    if needs_password {
        if let Some(pw) = password {
            verify_zip_password(&mut zip, path, pw)?;
        }
    }
    Ok(ArchiveListing {
        entries,
        needs_password,
    })
}

fn rar_archive<'a>(path: &'a Path, password: Option<&'a str>) -> unrar::Archive<'a> {
    match password {
        Some(pw) => unrar::Archive::with_password(path, pw),
        None => unrar::Archive::new(path),
    }
}

fn list_rar(path: &Path, password: Option<&str>) -> Result<ArchiveListing, PlumaError> {
    let archive = rar_archive(path, password)
        .open_for_listing()
        .map_err(|e| rar_error(path, &e, password.is_some()))?;
    let headers_encrypted = archive.has_encrypted_headers();
    if headers_encrypted && password.is_none() {
        return Err(password_required(path));
    }
    let mut entries = Vec::new();
    let mut needs_password = headers_encrypted;
    for entry in archive {
        let e = entry.map_err(|e| rar_error(path, &e, password.is_some()))?;
        needs_password |= e.is_encrypted();
        let p = e.filename.to_string_lossy().replace('\\', "/");
        entries.push(ArchiveEntry {
            name: entry_name(&p),
            path: p.trim_end_matches('/').to_string(),
            is_dir: e.is_directory(),
            size_bytes: e.unpacked_size,
            compressed_bytes: 0,
        });
    }
    // Nombres visibles pero datos cifrados: si dieron contraseña, se
    // verifica ahora para avisar al abrir y no a mitad de la extracción.
    if needs_password && !headers_encrypted {
        if let Some(pw) = password {
            verify_rar_password(path, pw)?;
        }
    }
    Ok(ArchiveListing {
        entries,
        needs_password,
    })
}

/// Verifica la contraseña probando (sin escribir) la primera entrada
/// cifrada, si no es enorme; si lo es, la extracción lo confirmará.
fn verify_rar_password(path: &Path, password: &str) -> Result<(), PlumaError> {
    const MAX_VERIFY_BYTES: u64 = 32 << 20;
    let mut archive = unrar::Archive::with_password(path, password)
        .open_for_processing()
        .map_err(|e| rar_error(path, &e, true))?;
    loop {
        let header = match archive.read_header() {
            Ok(Some(h)) => h,
            Ok(None) => return Ok(()),
            Err(e) => return Err(rar_error(path, &e, true)),
        };
        let entry = header.entry();
        if entry.is_encrypted() && !entry.is_directory() {
            if entry.unpacked_size > MAX_VERIFY_BYTES {
                return Ok(());
            }
            // UnRAR reporta la contraseña mala como datos dañados
            // (BadData/BadArchive), no como BadPassword: en RAR no hay
            // valor de verificación y el CRC simplemente no cuadra.
            // Como esto es la verificación de contraseña, se traduce a
            // «incorrecta».
            return match header.test() {
                Ok(_) => Ok(()),
                Err(_) => Err(wrong_password(path)),
            };
        }
        archive = header.skip().map_err(|e| rar_error(path, &e, true))?;
    }
}

fn rar_error(
    path: &Path,
    e: &unrar::error::UnrarError,
    password_given: bool,
) -> PlumaError {
    use unrar::error::Code;
    match e.code {
        Code::MissingPassword => {
            if password_given {
                wrong_password(path)
            } else {
                password_required(path)
            }
        }
        Code::BadPassword => wrong_password(path),
        Code::BadArchive | Code::BadData => err(format!(
            "«{}» no se pudo leer: el RAR está dañado o incompleto",
            display_name(path)
        )),
        _ => err(format!("No se pudo leer el RAR «{}»: {e}", display_name(path))),
    }
}


// ---------- 7z (v0.3.0) ----------

fn sevenz_password(password: Option<&str>) -> sevenz_rust2::Password {
    match password {
        Some(pw) => sevenz_rust2::Password::from(pw),
        None => sevenz_rust2::Password::empty(),
    }
}

fn sevenz_error(
    path: &Path,
    e: &sevenz_rust2::Error,
    password_given: bool,
) -> PlumaError {
    use sevenz_rust2::Error as E;
    match e {
        E::PasswordRequired => {
            if password_given {
                wrong_password(path)
            } else {
                password_required(path)
            }
        }
        // Con contraseña dada, un fallo de descifrado/CRC casi
        // siempre es contraseña incorrecta (en 7z no hay valor de
        // verificación directo y el CRC simplemente no cuadra).
        E::MaybeBadPassword(_) | E::ChecksumVerificationFailed => {
            if password_given {
                wrong_password(path)
            } else {
                password_required(path)
            }
        }
        E::UnsupportedCompressionMethod(method) => err(format!(
            "«{}» usa un método de compresión que Pluma no trae ({method}). \
             Ábrelo con otra app de comprimidos",
            display_name(path)
        )),
        E::BadSignature(_) | E::UnsupportedVersion { .. }
        | E::NextHeaderCrcMismatch => err(format!(
            "«{}» no se pudo leer: el 7z está dañado o incompleto",
            display_name(path)
        )),
        _ => err(format!(
            "No se pudo leer el 7z «{}»: {e}",
            display_name(path)
        )),
    }
}

fn list_7z(path: &Path, password: Option<&str>) -> Result<ArchiveListing, PlumaError> {
    // Con nombres cifrados (encabezado AES), sin contraseña el
    // propio encabezado no se puede leer y sevenz-rust2 devuelve
    // PasswordRequired/MaybeBadPassword: se traduce al error
    // tipado para que la pantalla la pida.
    let archive = sevenz_rust2::Archive::open_with_password(
        path,
        &sevenz_password(password),
    )
    .map_err(|e| sevenz_error(path, &e, password.is_some()))?;
    let mut entries = Vec::with_capacity(archive.files.len());
    let mut needs_password = false;
    for (i, e) in archive.files.iter().enumerate() {
        if e.is_anti_item {
            continue;
        }
        needs_password |= archive.is_file_encrypted(i);
        let p = e.name.replace('\\', "/");
        entries.push(ArchiveEntry {
            name: entry_name(&p),
            path: p.trim_end_matches('/').to_string(),
            is_dir: e.is_directory,
            size_bytes: e.size,
            compressed_bytes: e.compressed_size,
        });
    }
    // Nombres visibles pero datos cifrados: si dieron contraseña,
    // se verifica ahora para avisar al abrir y no a mitad de la
    // extracción (igual que ZIP/RAR).
    if needs_password {
        if let Some(pw) = password {
            verify_7z_password(path, pw)?;
        }
    }
    Ok(ArchiveListing {
        entries,
        needs_password,
    })
}

/// Verifica la contraseña leyendo (sin escribir) la primera
/// entrada con datos, si no es enorme; si lo es, la extracción
/// lo confirmará. En un bloque sólido basta esa primera lectura
/// con su CRC para cazar la contraseña incorrecta.
fn verify_7z_password(path: &Path, password: &str) -> Result<(), PlumaError> {
    const MAX_VERIFY_BYTES: u64 = 32 << 20;
    let mut reader = sevenz_rust2::ArchiveReader::open(
        path,
        sevenz_password(Some(password)),
    )
    .map_err(|e| sevenz_error(path, &e, true))?;
    let mut checked = false;
    let result = reader.for_each_entries(|entry, data| {
        if checked || entry.is_directory || !entry.has_stream {
            return Ok(false);
        }
        checked = true;
        if entry.size > MAX_VERIFY_BYTES {
            return Ok(false);
        }
        // Leer completo: el CRC se verifica al drenar la entrada.
        io::copy(data, &mut io::sink())?;
        Ok(false)
    });
    match result {
        Ok(()) => Ok(()),
        Err(e) => Err(sevenz_error(path, &e, true)),
    }
}

fn extract_7z(
    path: &Path,
    dest: &Path,
    password: Option<&str>,
    progress: Option<&dyn ProgressCallback>,
    result: &mut OpResult,
) -> Result<(), PlumaError> {
    // Listar primero: detecta nombres cifrados, si hace falta
    // contraseña (y la verifica) y da el total para el progreso.
    // Si falta o es incorrecta, el error tipado sale antes de
    // extraer nada.
    let listing = list_7z(path, password)?;
    if listing.needs_password && password.is_none() {
        return Err(password_required(path));
    }
    let total = listing.entries.len() as u32;
    let mut reader = sevenz_rust2::ArchiveReader::open(
        path,
        sevenz_password(password),
    )
    .map_err(|e| sevenz_error(path, &e, password.is_some()))?;
    let mut mapper = DestMapper::new(dest);
    let mut done = 0u32;
    // Último archivo escrito: si el CRC/descifrado falla al cerrar
    // su bloque, se borra para no dejar basura que parezca buena.
    let mut last_target: Option<PathBuf> = None;
    let outcome = reader.for_each_entries(|entry, data| {
        if entry.is_anti_item {
            return Ok(true);
        }
        let raw_name = entry.name.replace('\\', "/");
        report(progress, done, total, &entry_name(&raw_name));
        done += 1;
        // Enlaces simbólicos Unix dentro del 7z: el modo va en los
        // 16 bits altos de los atributos. No se crean (seguridad).
        if entry.has_windows_attributes
            && (entry.windows_attributes >> 16) & 0o170000 == 0o120000
        {
            result.failed += 1;
            result.errors.push(format!(
                "«{}» es un enlace y no se extrajo por seguridad",
                entry_name(&raw_name)
            ));
            return Ok(true);
        }
        let rel = match safe_relative(&raw_name) {
            Some(r) => r,
            None => {
                result.failed += 1;
                result.errors.push(format!(
                    "«{raw_name}» tiene una ruta peligrosa y no se extrajo"
                ));
                return Ok(true);
            }
        };
        let target = mapper.map(&rel, entry.is_directory);
        if entry.is_directory {
            match fs::create_dir_all(&target) {
                Ok(()) => result.succeeded += 1,
                Err(e) => {
                    result.failed += 1;
                    result.errors.push(format!(
                        "No se pudo crear «{}»: {}",
                        entry_name(&raw_name),
                        crate::describe_io(&e)
                    ));
                }
            }
            return Ok(true);
        }
        let write = (|| -> io::Result<()> {
            if let Some(parent) = target.parent() {
                fs::create_dir_all(parent)?;
            }
            let mut out = File::create(&target)?;
            io::copy(data, &mut out)?;
            out.flush()
        })();
        match write {
            Ok(()) => {
                result.succeeded += 1;
                last_target = Some(target);
            }
            Err(e) => {
                let _ = fs::remove_file(&target);
                result.failed += 1;
                result.errors.push(format!(
                    "No se pudo extraer «{}»: {}",
                    entry_name(&raw_name),
                    crate::describe_io(&e)
                ));
                // El lector necesita drenar la entrada para seguir
                // con la siguiente; si ni eso se puede, el error
                // de sevenz-rust2 detiene la extracción y se avisa.
                io::copy(data, &mut io::sink())?;
            }
        }
        Ok(true)
    });
    if let Err(e) = outcome {
        if let Some(target) = last_target.take() {
            // Solo si el fallo es de descifrado/CRC: el último
            // archivo puede haber quedado con datos basura.
            if matches!(
                e,
                sevenz_rust2::Error::MaybeBadPassword(_)
                    | sevenz_rust2::Error::ChecksumVerificationFailed
            ) {
                let _ = fs::remove_file(&target);
                if result.succeeded > 0 {
                    result.succeeded -= 1;
                }
            }
        }
        // Contraseña incorrecta detectada recién aquí (primera
        // entrada enorme, no verificable al listar): error tipado
        // para que la pantalla la vuelva a pedir.
        let mapped = sevenz_error(path, &e, password.is_some());
        if matches!(
            mapped,
            PlumaError::WrongPassword { .. } | PlumaError::PasswordRequired { .. }
        ) {
            return Err(mapped);
        }
        result.failed += 1;
        result.errors.push(mapped.to_string());
    }
    report(progress, total, total, "");
    Ok(())
}

// ---------- Extraer ----------

/// Extrae en `dest_dir` sin sobrescribir. Si el comprimido trae
/// contraseña y falta o es incorrecta, devuelve el error tipado ANTES
/// de extraer nada, para que la pantalla la pida y reintente.
#[uniffi::export]
pub fn extract_archive(
    path: String,
    dest_dir: String,
    password: Option<String>,
    progress: Option<Box<dyn ProgressCallback>>,
) -> Result<OpResult, PlumaError> {
    let path = Path::new(&path);
    let dest = Path::new(&dest_dir);
    let password = password.filter(|p| !p.is_empty());
    let mut result = OpResult {
        succeeded: 0,
        failed: 0,
        errors: Vec::new(),
    };
    if let Err(e) = fs::create_dir_all(dest) {
        result.failed = 1;
        result.errors.push(format!(
            "No se pudo crear la carpeta destino: {}",
            crate::describe_io(&e)
        ));
        return Ok(result);
    }
    match detect(path) {
        Ok(Format::Zip) => {
            extract_zip(path, dest, password.as_deref(), progress.as_deref(), &mut result)?
        }
        Ok(Format::Rar) => {
            extract_rar(path, dest, password.as_deref(), progress.as_deref(), &mut result)?
        }
        Ok(Format::SevenZ) => {
            extract_7z(path, dest, password.as_deref(), progress.as_deref(), &mut result)?
        }
        Err(e) => {
            result.failed = 1;
            result.errors.push(e.to_string());
        }
    }
    Ok(result)
}

fn report(progress: Option<&dyn ProgressCallback>, done: u32, total: u32, name: &str) {
    if let Some(cb) = progress {
        cb.on_progress(done, total, name.to_string());
    }
}

fn extract_zip(
    path: &Path,
    dest: &Path,
    password: Option<&str>,
    progress: Option<&dyn ProgressCallback>,
    result: &mut OpResult,
) -> Result<(), PlumaError> {
    let mut zip = match open_zip(path) {
        Ok(z) => z,
        Err(e) => {
            result.failed += 1;
            result.errors.push(e.to_string());
            return Ok(());
        }
    };
    // Contraseña primero: si falta o es incorrecta no se extrae nada.
    let any_encrypted = (0..zip.len()).any(|i| {
        zip.by_index_raw(i)
            .map(|e| e.encrypted())
            .unwrap_or(false)
    });
    if any_encrypted {
        match password {
            None => return Err(password_required(path)),
            Some(pw) => verify_zip_password(&mut zip, path, pw)?,
        }
    }
    let total = zip.len() as u32;
    let mut mapper = DestMapper::new(dest);
    for i in 0..zip.len() {
        let mut entry = match password {
            Some(pw) => zip.by_index_decrypt(i, pw.as_bytes()),
            None => zip.by_index(i),
        };
        let mut entry = match entry {
            Ok(e) => e,
            Err(e) => {
                result.failed += 1;
                result.errors.push(match e {
                    zip::result::ZipError::InvalidPassword => {
                        "Contraseña incorrecta, inténtalo de nuevo".to_string()
                    }
                    other => format!("Entrada {}: {other}", i + 1),
                });
                continue;
            }
        };
        let raw_name = entry.name().map(|c| c.into_owned()).unwrap_or_else(|_| String::from_utf8_lossy(entry.name_raw()).into_owned());
        report(progress, i as u32, total, &entry_name(&raw_name));
        // Enlaces simbólicos dentro del ZIP: no se crean (seguridad).
        #[cfg(unix)]
        if entry.unix_mode().map(|m| m & 0o170000 == 0o120000).unwrap_or(false) {
            result.failed += 1;
            result.errors.push(format!(
                "«{}» es un enlace y no se extrajo por seguridad",
                entry_name(&raw_name)
            ));
            continue;
        }
        let rel = match safe_relative(&raw_name) {
            Some(r) => r,
            None => {
                result.failed += 1;
                result.errors.push(format!(
                    "«{raw_name}» tiene una ruta peligrosa y no se extrajo"
                ));
                continue;
            }
        };
        let target = mapper.map(&rel, entry.is_dir());
        let outcome = if entry.is_dir() {
            fs::create_dir_all(&target)
        } else {
            (|| -> io::Result<()> {
                if let Some(parent) = target.parent() {
                    fs::create_dir_all(parent)?;
                }
                let mut out = File::create(&target)?;
                io::copy(&mut entry, &mut out)?;
                out.flush()
            })()
        };
        match outcome {
            Ok(()) => result.succeeded += 1,
            Err(e) => {
                // Con contraseña verificada, un fallo al leer suele ser
                // otra contraseña distinta en esa entrada o daño.
                let _ = fs::remove_file(&target);
                result.failed += 1;
                result.errors.push(format!(
                    "No se pudo extraer «{}»: {}",
                    entry_name(&raw_name),
                    crate::describe_io(&e)
                ));
            }
        }
    }
    report(progress, total, total, "");
    Ok(())
}

fn extract_rar(
    path: &Path,
    dest: &Path,
    password: Option<&str>,
    progress: Option<&dyn ProgressCallback>,
    result: &mut OpResult,
) -> Result<(), PlumaError> {
    // Listar primero: detecta nombres cifrados y si hace falta
    // contraseña, y da el total para el progreso. Si falta o es
    // incorrecta, el error tipado sale antes de extraer nada.
    let listing = list_rar(path, password)?;
    if listing.needs_password && password.is_none() {
        return Err(password_required(path));
    }
    let total = listing.entries.len() as u32;
    let mut archive = match rar_archive(path, password).open_for_processing() {
        Ok(a) => a,
        Err(e) => return Err(rar_error(path, &e, password.is_some())),
    };
    let mut mapper = DestMapper::new(dest);
    let mut done = 0u32;
    loop {
        let header = match archive.read_header() {
            Ok(Some(h)) => h,
            Ok(None) => break,
            Err(e) => {
                result.failed += 1;
                result
                    .errors
                    .push(rar_error(path, &e, password.is_some()).to_string());
                break;
            }
        };
        let entry = header.entry();
        let raw_name = entry.filename.to_string_lossy().replace('\\', "/");
        let is_dir = entry.is_directory();
        report(progress, done, total, &entry_name(&raw_name));
        done += 1;
        let rel = match safe_relative(&raw_name) {
            Some(r) => r,
            None => {
                result.failed += 1;
                result.errors.push(format!(
                    "«{raw_name}» tiene una ruta peligrosa y no se extrajo"
                ));
                match header.skip() {
                    Ok(a) => archive = a,
                    Err(_) => break,
                }
                continue;
            }
        };
        let target = mapper.map(&rel, is_dir);
        if is_dir {
            match fs::create_dir_all(&target) {
                Ok(()) => result.succeeded += 1,
                Err(e) => {
                    result.failed += 1;
                    result.errors.push(format!(
                        "No se pudo crear «{}»: {}",
                        entry_name(&raw_name),
                        crate::describe_io(&e)
                    ));
                }
            }
            match header.skip() {
                Ok(a) => archive = a,
                Err(e) => {
                    result
                        .errors
                        .push(rar_error(path, &e, password.is_some()).to_string());
                    break;
                }
            }
        } else {
            if let Some(parent) = target.parent() {
                let _ = fs::create_dir_all(parent);
            }
            // extract_to escribe exactamente en la ruta segura ya mapeada.
            match header.extract_to(&target) {
                Ok(a) => {
                    archive = a;
                    result.succeeded += 1;
                }
                Err(e) => {
                    let _ = fs::remove_file(&target);
                    result.failed += 1;
                    result.errors.push(format!(
                        "No se pudo extraer «{}»: {}",
                        entry_name(&raw_name),
                        rar_error(path, &e, password.is_some())
                    ));
                    break;
                }
            }
        }
    }
    report(progress, total, total, "");
    Ok(())
}

// ---------- Crear ZIP ----------

/// Comprime archivos y carpetas en un ZIP nuevo dentro de `dest_dir`.
/// Devuelve la ruta creada (con « (1)» si el nombre ya existía).
#[uniffi::export]
pub fn create_zip(
    paths: Vec<String>,
    dest_dir: String,
    zip_name: String,
    progress: Option<Box<dyn ProgressCallback>>,
) -> Result<String, PlumaError> {
    create_zip_impl(paths, dest_dir, zip_name, None, progress.as_deref())
}

/// Como `create_zip`, pero cada archivo va cifrado con AES-256
/// (AE-2, sal aleatoria por entrada; feature `aes-crypto` que ya
/// se usaba para leer). Los nombres quedan visibles, como en todo
/// ZIP con contraseña; las entradas de carpeta no se cifran.
/// La contraseña solo vive en memoria durante la llamada.
/// El progreso va como en `create_zip` (`Option<Box<dyn …>>`):
/// UniFFI 0.33 no acepta `Arc<dyn ProgressCallback>` para una
/// callback interface (no compila).
#[uniffi::export]
pub fn create_zip_password(
    paths: Vec<String>,
    dest_dir: String,
    name: String,
    password: String,
    progress: Option<Box<dyn ProgressCallback>>,
) -> Result<String, PlumaError> {
    if password.is_empty() {
        return Err(err("La contraseña no puede estar vacía".to_string()));
    }
    create_zip_impl(paths, dest_dir, name, Some(&password), progress.as_deref())
}

fn create_zip_impl(
    paths: Vec<String>,
    dest_dir: String,
    zip_name: String,
    password: Option<&str>,
    progress: Option<&dyn ProgressCallback>,
) -> Result<String, PlumaError> {
    let dest = Path::new(&dest_dir);
    fs::create_dir_all(dest).map_err(crate::io_err)?;
    let name = if zip_name.to_lowercase().ends_with(".zip") {
        zip_name
    } else {
        format!("{zip_name}.zip")
    };
    crate::validate_name(&name)?;
    let target = unique_dest(dest, &name, false);

    // Inventario primero: progreso con total y nada de enlaces.
    let mut files: Vec<(PathBuf, String)> = Vec::new();
    let mut dirs: Vec<String> = Vec::new();
    for p in &paths {
        let p = Path::new(p);
        let base = display_name(p);
        collect_for_zip(p, &base, &mut files, &mut dirs)?;
    }
    let total = files.len() as u32;

    let out = File::create(&target).map_err(crate::io_err)?;
    let mut writer = zip::ZipWriter::new(out);
    let options = zip::write::SimpleFileOptions::default()
        .compression_method(zip::CompressionMethod::Deflated)
        .large_file(true);
    // Con contraseña, solo los archivos se cifran (AES-256); las
    // carpetas quedan como entradas normales, sin datos que cifrar.
    let file_options = match password {
        Some(pw) => options.with_aes_encryption(zip::AesMode::Aes256, pw),
        None => options,
    };
    let write_all = |writer: &mut zip::ZipWriter<File>| -> Result<(), PlumaError> {
        for d in &dirs {
            writer
                .add_directory(format!("{d}/"), options)
                .map_err(|e| err(e.to_string()))?;
        }
        for (i, (file, arc_name)) in files.iter().enumerate() {
            report(progress, i as u32, total, &entry_name(arc_name));
            writer
                .start_file(arc_name.clone(), file_options)
                .map_err(|e| err(e.to_string()))?;
            let mut input = File::open(file).map_err(crate::io_err)?;
            io::copy(&mut input, writer).map_err(crate::io_err)?;
        }
        report(progress, total, total, "");
        Ok(())
    };
    match write_all(&mut writer).and_then(|()| {
        writer
            .finish()
            .map(|_| ())
            .map_err(|e| err(e.to_string()))
    }) {
        Ok(()) => Ok(target.to_string_lossy().into_owned()),
        Err(e) => {
            // No dejar un ZIP a medias que parezca bueno.
            let _ = fs::remove_file(&target);
            Err(e)
        }
    }
}

fn collect_for_zip(
    path: &Path,
    arc_name: &str,
    files: &mut Vec<(PathBuf, String)>,
    dirs: &mut Vec<String>,
) -> Result<(), PlumaError> {
    let meta = fs::symlink_metadata(path).map_err(|e| {
        err(format!(
            "No se pudo leer «{}»: {}",
            display_name(path),
            crate::describe_io(&e)
        ))
    })?;
    if meta.file_type().is_symlink() {
        return Ok(()); // no seguir enlaces
    }
    if meta.is_dir() {
        dirs.push(arc_name.to_string());
        let mut children: Vec<PathBuf> = fs::read_dir(path)
            .map_err(crate::io_err)?
            .filter_map(|e| e.ok().map(|e| e.path()))
            .collect();
        children.sort();
        for child in children {
            let child_name = display_name(&child);
            collect_for_zip(&child, &format!("{arc_name}/{child_name}"), files, dirs)?;
        }
    } else {
        files.push((path.to_path_buf(), arc_name.to_string()));
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn temp_base(tag: &str) -> PathBuf {
        use std::sync::atomic::{AtomicU32, Ordering};
        static COUNTER: AtomicU32 = AtomicU32::new(0);
        let n = COUNTER.fetch_add(1, Ordering::SeqCst);
        let base = std::env::temp_dir().join(format!(
            "pluma-archive-{tag}-{}-{n}",
            std::process::id()
        ));
        let _ = fs::remove_dir_all(&base);
        fs::create_dir_all(&base).unwrap();
        base
    }

    fn s(p: &Path) -> String {
        p.to_string_lossy().into_owned()
    }

    #[test]
    fn zip_crear_listar_extraer_ida_y_vuelta() {
        let base = temp_base("zip-rt");
        fs::create_dir_all(base.join("fotos/sub")).unwrap();
        fs::write(base.join("fotos/playa.jpg"), b"1234567890").unwrap();
        fs::write(base.join("fotos/sub/nota.txt"), b"hola pluma").unwrap();
        fs::write(base.join("suelto.txt"), b"suelto").unwrap();

        let zip_path = create_zip(
            vec![s(&base.join("fotos")), s(&base.join("suelto.txt"))],
            s(&base),
            "respaldo".to_string(),
            None,
        )
        .unwrap();
        assert!(zip_path.ends_with("respaldo.zip"));

        let listing = list_archive(zip_path.clone(), None).unwrap();
        let paths: Vec<&str> = listing.entries.iter().map(|e| e.path.as_str()).collect();
        assert!(paths.contains(&"fotos/playa.jpg"), "{paths:?}");
        assert!(paths.contains(&"fotos/sub/nota.txt"), "{paths:?}");
        assert!(paths.contains(&"suelto.txt"), "{paths:?}");
        let playa = listing
            .entries
            .iter()
            .find(|e| e.path == "fotos/playa.jpg")
            .unwrap();
        assert_eq!(playa.size_bytes, 10);
        assert!(!playa.is_dir);

        let dest = base.join("salida");
        let result = extract_archive(zip_path, s(&dest), None, None).unwrap();
        assert_eq!(result.failed, 0, "{:?}", result.errors);
        assert_eq!(
            fs::read(dest.join("fotos/sub/nota.txt")).unwrap(),
            b"hola pluma"
        );
        assert_eq!(fs::read(dest.join("suelto.txt")).unwrap(), b"suelto");
        let _ = fs::remove_dir_all(&base);
    }

    #[test]
    fn zip_extraer_no_sobrescribe_usa_nombre_1() {
        let base = temp_base("zip-collision");
        fs::write(base.join("a.txt"), b"nuevo").unwrap();
        let zip_path = create_zip(vec![s(&base.join("a.txt"))], s(&base), "x.zip".into(), None)
            .unwrap();
        let dest = base.join("dest");
        fs::create_dir_all(&dest).unwrap();
        fs::write(dest.join("a.txt"), b"original").unwrap();

        let result = extract_archive(zip_path, s(&dest), None, None).unwrap();
        assert_eq!(result.failed, 0, "{:?}", result.errors);
        assert_eq!(fs::read(dest.join("a.txt")).unwrap(), b"original");
        assert_eq!(fs::read(dest.join("a (1).txt")).unwrap(), b"nuevo");
        let _ = fs::remove_dir_all(&base);
    }

    #[test]
    fn zip_slip_no_escribe_fuera() {
        let base = temp_base("zip-slip");
        let evil_zip = base.join("malo.zip");
        {
            let out = File::create(&evil_zip).unwrap();
            let mut writer = zip::ZipWriter::new(out);
            let options = zip::write::SimpleFileOptions::default();
            writer.start_file("../evil.txt", options).unwrap();
            writer.write_all(b"malo").unwrap();
            writer.start_file("/absoluto.txt", options).unwrap();
            writer.write_all(b"malo").unwrap();
            writer.start_file("bueno.txt", options).unwrap();
            writer.write_all(b"bueno").unwrap();
            writer.finish().unwrap();
        }
        let dest = base.join("dest");
        let result = extract_archive(s(&evil_zip), s(&dest), None, None).unwrap();
        assert_eq!(result.succeeded, 1, "{:?}", result.errors);
        assert_eq!(result.failed, 2, "{:?}", result.errors);
        assert!(!base.join("evil.txt").exists());
        assert_eq!(fs::read(dest.join("bueno.txt")).unwrap(), b"bueno");
        let _ = fs::remove_dir_all(&base);
    }

    #[test]
    fn rar_listar_y_extraer_fixture() {
        // Fixture del crate unrar (data/version.rar): RAR real de prueba.
        let fixture = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/fixtures/version.rar");
        let listing = list_archive(s(&fixture), None).unwrap();
        assert!(!listing.entries.is_empty(), "RAR sin entradas");
        let base = temp_base("rar");
        let result = extract_archive(s(&fixture), s(&base), None, None).unwrap();
        assert_eq!(result.failed, 0, "{:?}", result.errors);
        assert!(result.succeeded >= 1);
        let _ = fs::remove_dir_all(&base);
    }

    #[test]
    fn zip_aes_con_contrasena_listar_y_extraer() {
        let base = temp_base("zip-aes");
        let zip_path = base.join("secreto.zip");
        {
            let out = File::create(&zip_path).unwrap();
            let mut writer = zip::ZipWriter::new(out);
            let options = zip::write::SimpleFileOptions::default()
                .compression_method(zip::CompressionMethod::Deflated)
                .with_aes_encryption(zip::AesMode::Aes256, "pluma123");
            writer.start_file("nota.txt", options).unwrap();
            writer.write_all(b"hola con contrasena").unwrap();
            writer.finish().unwrap();
        }
        // Sin contraseña: se lista, pero avisa que la necesita.
        let listing = list_archive(s(&zip_path), None).unwrap();
        assert!(listing.needs_password);
        assert_eq!(listing.entries.len(), 1);
        // Extraer sin contraseña: error tipado y nada extraído.
        let dest = base.join("salida");
        let err = extract_archive(s(&zip_path), s(&dest), None, None).unwrap_err();
        assert!(matches!(err, PlumaError::PasswordRequired { .. }), "{err}");
        assert!(!dest.join("nota.txt").exists());
        // Contraseña incorrecta: error tipado, nada extraído.
        let err = extract_archive(s(&zip_path), s(&dest), Some("mala".into()), None)
            .unwrap_err();
        assert!(matches!(err, PlumaError::WrongPassword { .. }), "{err}");
        assert!(err.to_string().contains("Contraseña incorrecta"));
        assert!(!dest.join("nota.txt").exists());
        let err = list_archive(s(&zip_path), Some("mala".into())).unwrap_err();
        assert!(matches!(err, PlumaError::WrongPassword { .. }), "{err}");
        // Correcta: lista y extrae.
        let listing = list_archive(s(&zip_path), Some("pluma123".into())).unwrap();
        assert!(listing.needs_password);
        let result =
            extract_archive(s(&zip_path), s(&dest), Some("pluma123".into()), None).unwrap();
        assert_eq!(result.failed, 0, "{:?}", result.errors);
        assert_eq!(
            fs::read(dest.join("nota.txt")).unwrap(),
            b"hola con contrasena"
        );
        let _ = fs::remove_dir_all(&base);
    }

    #[test]
    fn zip_zipcrypto_con_contrasena_extraer() {
        // Fixture generado con `zip -P pluma123` (ZipCrypto clásico).
        let fixture =
            Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/fixtures/zipcrypto.zip");
        let listing = list_archive(s(&fixture), None).unwrap();
        assert!(listing.needs_password);
        let base = temp_base("zipcrypto");
        let err = extract_archive(s(&fixture), s(&base), Some("mala".into()), None)
            .unwrap_err();
        assert!(matches!(err, PlumaError::WrongPassword { .. }), "{err}");
        assert!(!base.join("secreto.txt").exists());
        let result =
            extract_archive(s(&fixture), s(&base), Some("pluma123".into()), None).unwrap();
        assert_eq!(result.failed, 0, "{:?}", result.errors);
        assert_eq!(
            fs::read(base.join("secreto.txt")).unwrap(),
            b"contenido secreto de prueba\n"
        );
        let _ = fs::remove_dir_all(&base);
    }

    #[test]
    fn rar_con_contrasena_listar_y_extraer() {
        // Fixture del crate unrar (data/crypted.rar), contraseña "unrar".
        let fixture = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/fixtures/crypted.rar");
        let listing = list_archive(s(&fixture), None).unwrap();
        assert!(listing.needs_password);
        assert!(!listing.entries.is_empty());
        let base = temp_base("rar-pw");
        let err = extract_archive(s(&fixture), s(&base), None, None).unwrap_err();
        assert!(matches!(err, PlumaError::PasswordRequired { .. }), "{err}");
        let err = extract_archive(s(&fixture), s(&base), Some("mala".into()), None)
            .unwrap_err();
        assert!(matches!(err, PlumaError::WrongPassword { .. }), "{err}");
        let result =
            extract_archive(s(&fixture), s(&base), Some("unrar".into()), None).unwrap();
        assert_eq!(result.failed, 0, "{:?}", result.errors);
        assert!(result.succeeded >= 1);
        let _ = fs::remove_dir_all(&base);
    }

    #[test]
    fn rar_nombres_cifrados_pide_contrasena() {
        // Fixture del crate unrar (data/comment-hpw-password.rar),
        // contraseña "password", con los nombres cifrados.
        let fixture = Path::new(env!("CARGO_MANIFEST_DIR"))
            .join("tests/fixtures/comment-hpw-password.rar");
        let err = list_archive(s(&fixture), None).unwrap_err();
        assert!(matches!(err, PlumaError::PasswordRequired { .. }), "{err}");
        let err = list_archive(s(&fixture), Some("mala".into())).unwrap_err();
        assert!(
            matches!(err, PlumaError::WrongPassword { .. }),
            "contraseña mala en nombres cifrados: {err}"
        );
        let listing = list_archive(s(&fixture), Some("password".into())).unwrap();
        assert!(listing.needs_password);
        assert!(!listing.entries.is_empty());
        let base = temp_base("rar-hpw");
        let result =
            extract_archive(s(&fixture), s(&base), Some("password".into()), None).unwrap();
        assert_eq!(result.failed, 0, "{:?}", result.errors);
        assert!(result.succeeded >= 1);
        let _ = fs::remove_dir_all(&base);
    }

    #[test]
    fn crear_zip_no_sobrescribe_existente() {
        let base = temp_base("zip-name");
        fs::write(base.join("a.txt"), b"1").unwrap();
        fs::write(base.join("respaldo.zip"), b"viejo").unwrap();
        let created = create_zip(
            vec![s(&base.join("a.txt"))],
            s(&base),
            "respaldo.zip".into(),
            None,
        )
        .unwrap();
        assert!(created.ends_with("respaldo (1).zip"), "{created}");
        assert_eq!(fs::read(base.join("respaldo.zip")).unwrap(), b"viejo");
        let _ = fs::remove_dir_all(&base);
    }

    #[test]
    fn crear_zip_con_contrasena_aes256_ida_y_vuelta() {
        struct Contador(std::sync::Arc<std::sync::Mutex<Vec<(u32, u32)>>>);
        impl ProgressCallback for Contador {
            fn on_progress(&self, done: u32, total: u32, _name: String) {
                self.0.lock().unwrap().push((done, total));
            }
        }
        let base = temp_base("zip-crear-aes");
        fs::create_dir_all(base.join("carpeta")).unwrap();
        fs::write(base.join("carpeta/nota.txt"), b"hola cifrado").unwrap();
        fs::write(base.join("suelto.txt"), b"suelto cifrado").unwrap();

        let llamadas = std::sync::Arc::new(std::sync::Mutex::new(Vec::new()));
        let zip_path = create_zip_password(
            vec![s(&base.join("carpeta")), s(&base.join("suelto.txt"))],
            s(&base),
            "secreto".to_string(),
            "pluma123".to_string(),
            Some(Box::new(Contador(llamadas.clone()))),
        )
        .unwrap();
        assert!(zip_path.ends_with("secreto.zip"), "{zip_path}");
        // Progreso: una llamada por archivo y cierre (2, 2).
        let llamadas = llamadas.lock().unwrap().clone();
        assert_eq!(llamadas.last(), Some(&(2, 2)), "{llamadas:?}");

        // Con el lector existente: sin contraseña avisa que la pide,
        // con una incorrecta error tipado y nada extraído.
        let listing = list_archive(zip_path.clone(), None).unwrap();
        assert!(listing.needs_password);
        let dest = base.join("salida");
        let err = extract_archive(zip_path.clone(), s(&dest), None, None).unwrap_err();
        assert!(matches!(err, PlumaError::PasswordRequired { .. }), "{err}");
        let err =
            extract_archive(zip_path.clone(), s(&dest), Some("mala".into()), None).unwrap_err();
        assert!(matches!(err, PlumaError::WrongPassword { .. }), "{err}");
        assert!(!dest.join("carpeta/nota.txt").exists());
        // Correcta: extrae todo, carpeta incluida.
        let result =
            extract_archive(zip_path, s(&dest), Some("pluma123".into()), None).unwrap();
        assert_eq!(result.failed, 0, "{:?}", result.errors);
        assert_eq!(
            fs::read(dest.join("carpeta/nota.txt")).unwrap(),
            b"hola cifrado"
        );
        assert_eq!(fs::read(dest.join("suelto.txt")).unwrap(), b"suelto cifrado");

        // Contraseña vacía: error claro y no crea archivo.
        let err = create_zip_password(
            vec![s(&base.join("suelto.txt"))],
            s(&base),
            "vacio".to_string(),
            String::new(),
            None,
        )
        .unwrap_err();
        assert!(err.to_string().contains("vacía"), "{err}");
        assert!(!base.join("vacio.zip").exists());
        let _ = fs::remove_dir_all(&base);
    }

    /// Genera un 7z de prueba con el writer de sevenz-rust2
    /// (dev-dependency; no entra en la APK).
    fn make_7z(
        path: &Path,
        password: Option<&str>,
        encrypt_header: bool,
        entries: &[(&str, Option<&[u8]>)],
    ) {
        use sevenz_rust2::encoder_options::AesEncoderOptions;
        use sevenz_rust2::{
            ArchiveEntry as SzEntry, ArchiveWriter, EncoderConfiguration,
            EncoderMethod, Password,
        };
        let mut writer = ArchiveWriter::create(path).unwrap();
        writer.set_encrypt_header(encrypt_header);
        let mut methods = vec![EncoderConfiguration::new(EncoderMethod::LZMA2)];
        if let Some(pw) = password {
            methods.push(
                AesEncoderOptions::new(Password::from(pw)).into(),
            );
        }
        writer.set_content_methods(methods);
        for (name, data) in entries {
            match data {
                Some(bytes) => {
                    writer
                        .push_archive_entry(
                            SzEntry::new_file(name),
                            Some(io::Cursor::new(bytes.to_vec())),
                        )
                        .unwrap();
                }
                None => {
                    writer
                        .push_archive_entry(
                            SzEntry::new_directory(name),
                            None::<io::Cursor<Vec<u8>>>,
                        )
                        .unwrap();
                }
            }
        }
        writer.finish().unwrap();
    }

    #[test]
    fn siete_z_listar_y_extraer() {
        let base = temp_base("7z-rt");
        let sz = base.join("prueba.7z");
        make_7z(
            &sz,
            None,
            false,
            &[
                ("fotos", None),
                ("fotos/playa.txt", Some(b"arena y mar")),
                ("nota.txt", Some(b"hola 7z")),
            ],
        );
        let listing = list_archive(s(&sz), None).unwrap();
        assert!(!listing.needs_password);
        let paths: Vec<&str> =
            listing.entries.iter().map(|e| e.path.as_str()).collect();
        assert!(paths.contains(&"fotos/playa.txt"), "{paths:?}");
        assert!(paths.contains(&"nota.txt"), "{paths:?}");
        let dest = base.join("salida");
        fs::create_dir_all(&dest).unwrap();
        fs::write(dest.join("nota.txt"), b"original").unwrap();
        let result = extract_archive(s(&sz), s(&dest), None, None).unwrap();
        assert_eq!(result.failed, 0, "{:?}", result.errors);
        assert_eq!(
            fs::read(dest.join("fotos/playa.txt")).unwrap(),
            b"arena y mar"
        );
        // Nunca sobrescribe: la nota previa queda y la nueva va a (1).
        assert_eq!(fs::read(dest.join("nota.txt")).unwrap(), b"original");
        assert_eq!(fs::read(dest.join("nota (1).txt")).unwrap(), b"hola 7z");
        let _ = fs::remove_dir_all(&base);
    }

    #[test]
    fn siete_z_con_contrasena_nombres_visibles() {
        let base = temp_base("7z-pw");
        let sz = base.join("secreto.7z");
        make_7z(
            &sz,
            Some("pluma123"),
            false,
            &[("nota.txt", Some(b"hola con contrasena 7z"))],
        );
        // Sin contraseña: se lista, pero avisa que la necesita.
        let listing = list_archive(s(&sz), None).unwrap();
        assert!(listing.needs_password);
        assert_eq!(listing.entries.len(), 1);
        let dest = base.join("salida");
        let err = extract_archive(s(&sz), s(&dest), None, None).unwrap_err();
        assert!(matches!(err, PlumaError::PasswordRequired { .. }), "{err}");
        assert!(!dest.join("nota.txt").exists());
        // Incorrecta: error tipado al listar y al extraer, nada fuera.
        let err = list_archive(s(&sz), Some("mala".into())).unwrap_err();
        assert!(matches!(err, PlumaError::WrongPassword { .. }), "{err}");
        let err =
            extract_archive(s(&sz), s(&dest), Some("mala".into()), None)
                .unwrap_err();
        assert!(matches!(err, PlumaError::WrongPassword { .. }), "{err}");
        assert!(!dest.join("nota.txt").exists());
        // Correcta: lista y extrae.
        let listing = list_archive(s(&sz), Some("pluma123".into())).unwrap();
        assert!(listing.needs_password);
        let result =
            extract_archive(s(&sz), s(&dest), Some("pluma123".into()), None)
                .unwrap();
        assert_eq!(result.failed, 0, "{:?}", result.errors);
        assert_eq!(
            fs::read(dest.join("nota.txt")).unwrap(),
            b"hola con contrasena 7z"
        );
        let _ = fs::remove_dir_all(&base);
    }

    #[test]
    fn siete_z_nombres_cifrados_pide_contrasena() {
        let base = temp_base("7z-hpw");
        let sz = base.join("nombres.7z");
        make_7z(
            &sz,
            Some("pluma123"),
            true,
            &[("oculto.txt", Some(b"nombres cifrados"))],
        );
        let err = list_archive(s(&sz), None).unwrap_err();
        assert!(matches!(err, PlumaError::PasswordRequired { .. }), "{err}");
        let err = list_archive(s(&sz), Some("mala".into())).unwrap_err();
        assert!(
            matches!(err, PlumaError::WrongPassword { .. }),
            "contraseña mala en nombres cifrados 7z: {err}"
        );
        let listing = list_archive(s(&sz), Some("pluma123".into())).unwrap();
        assert!(listing.needs_password);
        assert_eq!(listing.entries.len(), 1);
        let dest = base.join("salida");
        let result =
            extract_archive(s(&sz), s(&dest), Some("pluma123".into()), None)
                .unwrap();
        assert_eq!(result.failed, 0, "{:?}", result.errors);
        assert_eq!(
            fs::read(dest.join("oculto.txt")).unwrap(),
            b"nombres cifrados"
        );
        let _ = fs::remove_dir_all(&base);
    }

    #[test]
    fn siete_z_slip_no_escribe_fuera() {
        let base = temp_base("7z-slip");
        let sz = base.join("malo.7z");
        make_7z(
            &sz,
            None,
            false,
            &[
                ("../evil.txt", Some(b"malo")),
                ("bueno.txt", Some(b"bueno")),
            ],
        );
        let dest = base.join("dest");
        let result = extract_archive(s(&sz), s(&dest), None, None).unwrap();
        assert_eq!(result.succeeded, 1, "{:?}", result.errors);
        assert_eq!(result.failed, 1, "{:?}", result.errors);
        assert!(!base.join("evil.txt").exists());
        assert_eq!(fs::read(dest.join("bueno.txt")).unwrap(), b"bueno");
        let _ = fs::remove_dir_all(&base);
    }
}
