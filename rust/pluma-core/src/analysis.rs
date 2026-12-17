//! Análisis de almacenamiento (v0.3.5): buscador de duplicados y
//! mapa de espacio.
//!
//! Duplicados agrupa primero por tamaño, después por una huella de
//! muestra (inicio/mitad/final) y solo confirma con SHA-256 completo
//! en streaming los candidatos que siguen empatados. Nunca carga un
//! archivo completo en memoria y nunca borra nada: solo informa.
//! Se excluyen papelera, `.thumbnails`, `Android/data`,
//! `Android/obb`, enlaces simbólicos y archivos vacíos. Los enlaces
//! duros al mismo inodo cuentan una sola vez.
//!
//! El mapa suma los hijos directos de una carpeta sin seguir
//! enlaces a carpetas y sin contar dos veces el mismo inodo. Las
//! carpetas protegidas por Android se marcan no accesibles en vez
//! de tumbar el cálculo.

use std::collections::{HashMap, HashSet};
use std::fs::{self, File};
use std::io::{self, Read, Seek, SeekFrom};
use std::path::{Path, PathBuf};
use std::time::Instant;

use crate::{describe_io, display_name, modified_ms, PlumaError};

/// Progreso con cancelación para análisis largos. Devuelve `false`
/// para cancelar; Rust se detiene en el siguiente punto seguro y
/// devuelve el reporte marcado como cancelado, sin resultados
/// parciales que pudieran llevar a borrar con datos incompletos.
#[uniffi::export(callback_interface)]
pub trait AnalysisCallback: Send + Sync {
    fn on_progress(&self, done: u64, total: u64, stage: String) -> bool;
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct DuplicateFile {
    pub path: String,
    pub name: String,
    pub size_bytes: u64,
    pub modified_ms: i64,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct DuplicateGroup {
    pub size_bytes: u64,
    pub recoverable_bytes: u64,
    pub files: Vec<DuplicateFile>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct DuplicateReport {
    pub groups: Vec<DuplicateGroup>,
    pub total_recoverable_bytes: u64,
    pub scanned_files: u64,
    pub candidate_files: u64,
    pub hashed_bytes: u64,
    pub skipped_files: u64,
    pub cancelled: bool,
    pub elapsed_us: u64,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct SpaceEntry {
    pub path: String,
    pub name: String,
    pub is_dir: bool,
    pub size_bytes: u64,
    pub file_count: u64,
    pub modified_ms: i64,
    pub accessible: bool,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct SpaceMap {
    pub path: String,
    pub total_bytes: u64,
    pub file_count: u64,
    pub entries: Vec<SpaceEntry>,
    pub skipped_entries: u64,
    pub cancelled: bool,
    pub elapsed_us: u64,
}

#[derive(Debug, Clone)]
struct Candidate {
    path: PathBuf,
    name: String,
    size_bytes: u64,
    modified_ms: i64,
}

fn report_progress(
    callback: Option<&dyn AnalysisCallback>,
    done: u64,
    total: u64,
    stage: &str,
) -> bool {
    callback
        .map(|cb| cb.on_progress(done, total, stage.to_string()))
        .unwrap_or(true)
}

#[cfg(unix)]
fn inode_key(meta: &fs::Metadata) -> Option<(u64, u64)> {
    use std::os::unix::fs::MetadataExt;
    Some((meta.dev(), meta.ino()))
}

#[cfg(not(unix))]
fn inode_key(_meta: &fs::Metadata) -> Option<(u64, u64)> {
    None
}

fn is_protected_android_dir(root: &Path, path: &Path) -> bool {
    path.strip_prefix(root)
        .map(|relative| {
            relative == Path::new("Android/data") || relative == Path::new("Android/obb")
        })
        .unwrap_or(false)
}

fn validate_dir(path: &Path, action: &str) -> Result<(), PlumaError> {
    let meta = fs::metadata(path).map_err(|e| PlumaError::Io {
        detail: format!(
            "No se pudo {action} «{}»: {}",
            display_name(path),
            describe_io(&e)
        ),
    })?;
    if !meta.is_dir() {
        return Err(PlumaError::Io {
            detail: format!("«{}» no es una carpeta", display_name(path)),
        });
    }
    Ok(())
}

// ---------- SHA-256 en streaming (sin dependencia nueva) ----------

struct Sha256 {
    state: [u32; 8],
    buffer: [u8; 64],
    buffer_len: usize,
    total_len: u64,
}

const SHA256_K: [u32; 64] = [
    0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4,
    0xab1c5ed5, 0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, 0x80deb1fe,
    0x9bdc06a7, 0xc19bf174, 0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f,
    0x4a7484aa, 0x5cb0a9dc, 0x76f988da, 0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7,
    0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967, 0x27b70a85, 0x2e1b2138, 0x4d2c6dfc,
    0x53380d13, 0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85, 0xa2bfe8a1, 0xa81a664b,
    0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070, 0x19a4c116,
    0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
    0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208, 0x90befffa, 0xa4506ceb, 0xbef9a3f7,
    0xc67178f2,
];

impl Sha256 {
    fn new() -> Self {
        Self {
            state: [
                0x6a09e667, 0xbb67ae85, 0x3c6ef372, 0xa54ff53a, 0x510e527f, 0x9b05688c,
                0x1f83d9ab, 0x5be0cd19,
            ],
            buffer: [0; 64],
            buffer_len: 0,
            total_len: 0,
        }
    }

    fn update(&mut self, mut data: &[u8]) {
        self.total_len = self.total_len.wrapping_add(data.len() as u64);
        if self.buffer_len > 0 {
            let take = (64 - self.buffer_len).min(data.len());
            self.buffer[self.buffer_len..self.buffer_len + take].copy_from_slice(&data[..take]);
            self.buffer_len += take;
            data = &data[take..];
            if self.buffer_len == 64 {
                let block = self.buffer;
                self.compress(&block);
                self.buffer_len = 0;
            }
        }
        while data.len() >= 64 {
            let mut block = [0u8; 64];
            block.copy_from_slice(&data[..64]);
            self.compress(&block);
            data = &data[64..];
        }
        if !data.is_empty() {
            self.buffer[..data.len()].copy_from_slice(data);
            self.buffer_len = data.len();
        }
    }

    fn compress(&mut self, block: &[u8; 64]) {
        let mut w = [0u32; 64];
        for i in 0..16 {
            w[i] = u32::from_be_bytes([
                block[i * 4],
                block[i * 4 + 1],
                block[i * 4 + 2],
                block[i * 4 + 3],
            ]);
        }
        for i in 16..64 {
            let s0 = w[i - 15].rotate_right(7) ^ w[i - 15].rotate_right(18) ^ (w[i - 15] >> 3);
            let s1 = w[i - 2].rotate_right(17) ^ w[i - 2].rotate_right(19) ^ (w[i - 2] >> 10);
            w[i] = w[i - 16]
                .wrapping_add(s0)
                .wrapping_add(w[i - 7])
                .wrapping_add(s1);
        }
        let (mut a, mut b, mut c, mut d, mut e, mut f, mut g, mut h) = (
            self.state[0],
            self.state[1],
            self.state[2],
            self.state[3],
            self.state[4],
            self.state[5],
            self.state[6],
            self.state[7],
        );
        for i in 0..64 {
            let s1 = e.rotate_right(6) ^ e.rotate_right(11) ^ e.rotate_right(25);
            let ch = (e & f) ^ ((!e) & g);
            let temp1 = h
                .wrapping_add(s1)
                .wrapping_add(ch)
                .wrapping_add(SHA256_K[i])
                .wrapping_add(w[i]);
            let s0 = a.rotate_right(2) ^ a.rotate_right(13) ^ a.rotate_right(22);
            let maj = (a & b) ^ (a & c) ^ (b & c);
            let temp2 = s0.wrapping_add(maj);
            h = g;
            g = f;
            f = e;
            e = d.wrapping_add(temp1);
            d = c;
            c = b;
            b = a;
            a = temp1.wrapping_add(temp2);
        }
        self.state[0] = self.state[0].wrapping_add(a);
        self.state[1] = self.state[1].wrapping_add(b);
        self.state[2] = self.state[2].wrapping_add(c);
        self.state[3] = self.state[3].wrapping_add(d);
        self.state[4] = self.state[4].wrapping_add(e);
        self.state[5] = self.state[5].wrapping_add(f);
        self.state[6] = self.state[6].wrapping_add(g);
        self.state[7] = self.state[7].wrapping_add(h);
    }

    fn finalize(mut self) -> [u8; 32] {
        let bit_len = self.total_len.wrapping_mul(8);
        self.update(&[0x80]);
        while self.buffer_len != 56 {
            self.update(&[0]);
        }
        // update() ya sumó el relleno a total_len, pero bit_len se
        // calculó antes: se escribe directo en el bloque final.
        self.buffer[56..64].copy_from_slice(&bit_len.to_be_bytes());
        let block = self.buffer;
        self.compress(&block);
        let mut out = [0u8; 32];
        for (i, word) in self.state.iter().enumerate() {
            out[i * 4..i * 4 + 4].copy_from_slice(&word.to_be_bytes());
        }
        out
    }
}

#[cfg(test)]
fn sha256_hex(data: &[u8]) -> String {
    let mut hasher = Sha256::new();
    hasher.update(data);
    hasher
        .finalize()
        .iter()
        .map(|b| format!("{b:02x}"))
        .collect()
}

fn read_exact_at(file: &mut File, offset: u64, len: usize) -> io::Result<Vec<u8>> {
    file.seek(SeekFrom::Start(offset))?;
    let mut out = vec![0u8; len];
    let mut read = 0;
    while read < len {
        let n = file.read(&mut out[read..])?;
        if n == 0 {
            break;
        }
        read += n;
    }
    out.truncate(read);
    Ok(out)
}

/// Huella de muestra: tamaño + inicio, mitad y final. Sirve para
/// descartar casi todos los candidatos sin leer archivos grandes
/// completos; la confirmación final siempre es SHA-256 total.
fn sample_hash(candidate: &Candidate) -> io::Result<([u8; 32], u64)> {
    let mut file = File::open(&candidate.path)?;
    let mut hasher = Sha256::new();
    hasher.update(b"pluma-sample-v1");
    hasher.update(&candidate.size_bytes.to_be_bytes());
    let chunk = 64 * 1024u64;
    let offsets: Vec<u64> = if candidate.size_bytes <= chunk * 3 {
        vec![0]
    } else {
        vec![
            0,
            candidate.size_bytes / 2 - chunk / 2,
            candidate.size_bytes - chunk,
        ]
    };
    let mut read_total = 0u64;
    for offset in offsets {
        let len = if candidate.size_bytes <= chunk * 3 {
            candidate.size_bytes as usize
        } else {
            chunk as usize
        };
        let data = read_exact_at(&mut file, offset, len)?;
        if data.len() != len {
            return Err(io::Error::new(
                io::ErrorKind::UnexpectedEof,
                "el archivo cambió durante el análisis",
            ));
        }
        hasher.update(&offset.to_be_bytes());
        hasher.update(&data);
        read_total += data.len() as u64;
    }
    Ok((hasher.finalize(), read_total))
}

fn full_hash(
    candidate: &Candidate,
    callback: Option<&dyn AnalysisCallback>,
    done: u64,
    total: u64,
) -> io::Result<Option<([u8; 32], u64)>> {
    let before = fs::metadata(&candidate.path)?;
    if before.len() != candidate.size_bytes || modified_ms(&before) != candidate.modified_ms {
        return Err(io::Error::new(
            io::ErrorKind::InvalidData,
            "el archivo cambió durante el análisis",
        ));
    }
    let mut file = File::open(&candidate.path)?;
    let mut hasher = Sha256::new();
    let mut buffer = vec![0u8; 256 * 1024];
    let mut read_total = 0u64;
    let mut since_report = 0u64;
    loop {
        let n = file.read(&mut buffer)?;
        if n == 0 {
            break;
        }
        hasher.update(&buffer[..n]);
        read_total += n as u64;
        since_report += n as u64;
        if since_report >= 8 * 1024 * 1024 {
            since_report = 0;
            if !report_progress(
                callback,
                done,
                total,
                &format!("Confirmando «{}»", candidate.name),
            ) {
                return Ok(None);
            }
        }
    }
    let after = fs::metadata(&candidate.path)?;
    if read_total != candidate.size_bytes
        || after.len() != candidate.size_bytes
        || modified_ms(&after) != candidate.modified_ms
    {
        return Err(io::Error::new(
            io::ErrorKind::InvalidData,
            "el archivo cambió durante el análisis",
        ));
    }
    Ok(Some((hasher.finalize(), read_total)))
}

/// Busca duplicados exactos bajo `root`. Solo informa; borrar es
/// decisión de el usuario en la pantalla, siempre a la papelera.
#[uniffi::export]
pub fn find_duplicates(
    root: String,
    callback: Option<Box<dyn AnalysisCallback>>,
) -> Result<DuplicateReport, PlumaError> {
    let start = Instant::now();
    let root_path = Path::new(&root);
    validate_dir(root_path, "buscar duplicados en")?;
    let callback_ref = callback.as_deref();

    let mut by_size: HashMap<u64, Vec<Candidate>> = HashMap::new();
    let mut seen_inodes: HashSet<(u64, u64)> = HashSet::new();
    let mut scanned_files = 0u64;
    let mut skipped_files = 0u64;
    let mut stack = vec![root_path.to_path_buf()];
    let mut since_report = 0u64;

    while let Some(dir) = stack.pop() {
        let read = match fs::read_dir(&dir) {
            Ok(read) => read,
            Err(_) => {
                skipped_files += 1;
                continue;
            }
        };
        for item in read {
            let Ok(entry) = item else {
                skipped_files += 1;
                continue;
            };
            let Ok(file_type) = entry.file_type() else {
                skipped_files += 1;
                continue;
            };
            let path = entry.path();
            if file_type.is_dir() {
                let name = entry.file_name().to_string_lossy().into_owned();
                if name == ".PlumaTrash"
                    || name == ".thumbnails"
                    || is_protected_android_dir(root_path, &path)
                {
                    continue;
                }
                stack.push(path);
            } else if file_type.is_file() {
                let Ok(meta) = entry.metadata() else {
                    skipped_files += 1;
                    continue;
                };
                if meta.len() == 0 {
                    skipped_files += 1;
                    continue;
                }
                if let Some(key) = inode_key(&meta) {
                    if !seen_inodes.insert(key) {
                        skipped_files += 1;
                        continue;
                    }
                }
                scanned_files += 1;
                since_report += 1;
                by_size.entry(meta.len()).or_default().push(Candidate {
                    name: display_name(&path),
                    path,
                    size_bytes: meta.len(),
                    modified_ms: modified_ms(&meta),
                });
                if since_report >= 512 {
                    since_report = 0;
                    if !report_progress(
                        callback_ref,
                        scanned_files,
                        0,
                        "Buscando archivos",
                    ) {
                        return Ok(DuplicateReport {
                            groups: Vec::new(),
                            total_recoverable_bytes: 0,
                            scanned_files,
                            candidate_files: 0,
                            hashed_bytes: 0,
                            skipped_files,
                            cancelled: true,
                            elapsed_us: start.elapsed().as_micros() as u64,
                        });
                    }
                }
            } else {
                // Enlaces y tipos especiales: no son candidatos a
                // borrar como duplicado.
                skipped_files += 1;
            }
        }
    }

    let candidates: Vec<Candidate> = by_size
        .into_values()
        .filter(|group| group.len() > 1)
        .flatten()
        .collect();
    let candidate_files = candidates.len() as u64;
    let mut hashed_bytes = 0u64;

    // Muestra primero: descarta por contenido sin leer todo.
    let mut by_sample: HashMap<(u64, [u8; 32]), Vec<Candidate>> = HashMap::new();
    for (index, candidate) in candidates.into_iter().enumerate() {
        if !report_progress(
            callback_ref,
            index as u64,
            candidate_files,
            &format!("Comparando «{}»", candidate.name),
        ) {
            return Ok(DuplicateReport {
                groups: Vec::new(),
                total_recoverable_bytes: 0,
                scanned_files,
                candidate_files,
                hashed_bytes,
                skipped_files,
                cancelled: true,
                elapsed_us: start.elapsed().as_micros() as u64,
            });
        }
        match sample_hash(&candidate) {
            Ok((hash, read)) => {
                hashed_bytes = hashed_bytes.saturating_add(read);
                by_sample
                    .entry((candidate.size_bytes, hash))
                    .or_default()
                    .push(candidate);
            }
            Err(_) => skipped_files += 1,
        }
    }

    let finalists: Vec<Candidate> = by_sample
        .into_values()
        .filter(|group| group.len() > 1)
        .flatten()
        .collect();
    let finalist_files = finalists.len() as u64;
    let mut by_full: HashMap<(u64, [u8; 32]), Vec<Candidate>> = HashMap::new();
    for (index, candidate) in finalists.into_iter().enumerate() {
        if !report_progress(
            callback_ref,
            index as u64,
            finalist_files,
            &format!("Confirmando «{}»", candidate.name),
        ) {
            return Ok(DuplicateReport {
                groups: Vec::new(),
                total_recoverable_bytes: 0,
                scanned_files,
                candidate_files,
                hashed_bytes,
                skipped_files,
                cancelled: true,
                elapsed_us: start.elapsed().as_micros() as u64,
            });
        }
        match full_hash(&candidate, callback_ref, index as u64, finalist_files) {
            Ok(Some((hash, read))) => {
                hashed_bytes = hashed_bytes.saturating_add(read);
                by_full
                    .entry((candidate.size_bytes, hash))
                    .or_default()
                    .push(candidate);
            }
            Ok(None) => {
                return Ok(DuplicateReport {
                    groups: Vec::new(),
                    total_recoverable_bytes: 0,
                    scanned_files,
                    candidate_files,
                    hashed_bytes,
                    skipped_files,
                    cancelled: true,
                    elapsed_us: start.elapsed().as_micros() as u64,
                });
            }
            Err(_) => skipped_files += 1,
        }
    }
    let _ = report_progress(
        callback_ref,
        finalist_files,
        finalist_files,
        "Duplicados listos",
    );

    let mut groups: Vec<DuplicateGroup> = by_full
        .into_iter()
        .filter(|(_, files)| files.len() > 1)
        .map(|((size_bytes, _), mut files)| {
            files.sort_by(|a, b| {
                a.modified_ms
                    .cmp(&b.modified_ms)
                    .then_with(|| a.path.cmp(&b.path))
            });
            let recoverable_bytes = size_bytes.saturating_mul((files.len() - 1) as u64);
            DuplicateGroup {
                size_bytes,
                recoverable_bytes,
                files: files
                    .into_iter()
                    .map(|f| DuplicateFile {
                        path: f.path.to_string_lossy().into_owned(),
                        name: f.name,
                        size_bytes: f.size_bytes,
                        modified_ms: f.modified_ms,
                    })
                    .collect(),
            }
        })
        .collect();
    groups.sort_by(|a, b| {
        b.recoverable_bytes
            .cmp(&a.recoverable_bytes)
            .then_with(|| b.size_bytes.cmp(&a.size_bytes))
    });
    let total_recoverable_bytes = groups
        .iter()
        .fold(0u64, |acc, g| acc.saturating_add(g.recoverable_bytes));

    Ok(DuplicateReport {
        groups,
        total_recoverable_bytes,
        scanned_files,
        candidate_files,
        hashed_bytes,
        skipped_files,
        cancelled: false,
        elapsed_us: start.elapsed().as_micros() as u64,
    })
}

struct SpaceAccum {
    size_bytes: u64,
    file_count: u64,
    skipped_entries: u64,
    cancelled: bool,
}

fn measure_child(
    root: &Path,
    child: &Path,
    seen_inodes: &mut HashSet<(u64, u64)>,
    callback: Option<&dyn AnalysisCallback>,
    scanned: &mut u64,
) -> SpaceAccum {
    let mut accum = SpaceAccum {
        size_bytes: 0,
        file_count: 0,
        skipped_entries: 0,
        cancelled: false,
    };
    let Ok(link_meta) = fs::symlink_metadata(child) else {
        accum.skipped_entries += 1;
        return accum;
    };
    if link_meta.file_type().is_symlink() {
        // El enlace cuenta por sí mismo, nunca su destino: así un
        // enlace a una carpeta grande no duplica el mapa.
        accum.size_bytes = link_meta.len();
        return accum;
    }
    if link_meta.is_file() {
        if let Some(key) = inode_key(&link_meta) {
            if !seen_inodes.insert(key) {
                accum.skipped_entries += 1;
                return accum;
            }
        }
        accum.size_bytes = link_meta.len();
        accum.file_count = 1;
        return accum;
    }
    if !link_meta.is_dir() {
        accum.skipped_entries += 1;
        return accum;
    }

    let mut stack = vec![child.to_path_buf()];
    while let Some(dir) = stack.pop() {
        let read = match fs::read_dir(&dir) {
            Ok(read) => read,
            Err(_) => {
                accum.skipped_entries += 1;
                continue;
            }
        };
        for item in read {
            let Ok(entry) = item else {
                accum.skipped_entries += 1;
                continue;
            };
            let Ok(file_type) = entry.file_type() else {
                accum.skipped_entries += 1;
                continue;
            };
            let path = entry.path();
            if file_type.is_dir() {
                if is_protected_android_dir(root, &path) {
                    accum.skipped_entries += 1;
                    continue;
                }
                stack.push(path);
            } else if file_type.is_symlink() {
                if let Ok(meta) = fs::symlink_metadata(&path) {
                    accum.size_bytes = accum.size_bytes.saturating_add(meta.len());
                } else {
                    accum.skipped_entries += 1;
                }
            } else if file_type.is_file() {
                let Ok(meta) = entry.metadata() else {
                    accum.skipped_entries += 1;
                    continue;
                };
                if let Some(key) = inode_key(&meta) {
                    if !seen_inodes.insert(key) {
                        accum.skipped_entries += 1;
                        continue;
                    }
                }
                accum.size_bytes = accum.size_bytes.saturating_add(meta.len());
                accum.file_count = accum.file_count.saturating_add(1);
                *scanned += 1;
                if *scanned % 512 == 0
                    && !report_progress(callback, *scanned, 0, "Calculando espacio")
                {
                    accum.cancelled = true;
                    return accum;
                }
            } else {
                accum.skipped_entries += 1;
            }
        }
    }
    accum
}

/// Mapa de espacio de los hijos directos de `path`: carpetas con
/// su tamaño recursivo y archivos con el suyo, de mayor a menor.
/// `root` es la raíz del almacenamiento, para reconocer las
/// carpetas protegidas `Android/data` y `Android/obb`.
#[uniffi::export]
pub fn space_map(
    path: String,
    root: String,
    callback: Option<Box<dyn AnalysisCallback>>,
) -> Result<SpaceMap, PlumaError> {
    let start = Instant::now();
    let path_ref = Path::new(&path);
    let root_ref = Path::new(&root);
    validate_dir(path_ref, "medir")?;
    let callback_ref = callback.as_deref();

    let read = fs::read_dir(path_ref).map_err(|e| PlumaError::Io {
        detail: format!(
            "No se pudo medir «{}»: {}",
            display_name(path_ref),
            describe_io(&e)
        ),
    })?;
    let mut children: Vec<PathBuf> =
        read.filter_map(|item| item.ok().map(|e| e.path())).collect();
    // Carpetas primero: si un enlace duro vive suelto y también
    // dentro de una carpeta, el tamaño se atribuye a la carpeta
    // (donde el usuario lo buscaría) y el suelto no lo duplica.
    children.sort_by_key(|child| {
        let is_dir = fs::symlink_metadata(child)
            .map(|m| m.is_dir() && !m.file_type().is_symlink())
            .unwrap_or(false);
        !is_dir
    });
    let total_children = children.len() as u64;
    let mut seen_inodes: HashSet<(u64, u64)> = HashSet::new();
    let mut entries = Vec::new();
    let mut skipped_entries = 0u64;
    let mut scanned = 0u64;

    for (index, child) in children.into_iter().enumerate() {
        if !report_progress(
            callback_ref,
            index as u64,
            total_children,
            &format!("Midiendo «{}»", display_name(&child)),
        ) {
            return Ok(SpaceMap {
                path,
                total_bytes: 0,
                file_count: 0,
                entries: Vec::new(),
                skipped_entries,
                cancelled: true,
                elapsed_us: start.elapsed().as_micros() as u64,
            });
        }
        let link_meta = fs::symlink_metadata(&child).ok();
        let is_dir = link_meta
            .as_ref()
            .map(|m| m.is_dir() && !m.file_type().is_symlink())
            .unwrap_or(false);
        let modified = link_meta.as_ref().map(modified_ms).unwrap_or(0);
        if is_protected_android_dir(root_ref, &child) {
            skipped_entries += 1;
            entries.push(SpaceEntry {
                path: child.to_string_lossy().into_owned(),
                name: display_name(&child),
                is_dir: true,
                size_bytes: 0,
                file_count: 0,
                modified_ms: modified,
                accessible: false,
            });
            continue;
        }
        let measured = measure_child(
            root_ref,
            &child,
            &mut seen_inodes,
            callback_ref,
            &mut scanned,
        );
        skipped_entries = skipped_entries.saturating_add(measured.skipped_entries);
        if measured.cancelled {
            return Ok(SpaceMap {
                path,
                total_bytes: 0,
                file_count: 0,
                entries: Vec::new(),
                skipped_entries,
                cancelled: true,
                elapsed_us: start.elapsed().as_micros() as u64,
            });
        }
        entries.push(SpaceEntry {
            path: child.to_string_lossy().into_owned(),
            name: display_name(&child),
            is_dir,
            size_bytes: measured.size_bytes,
            file_count: measured.file_count,
            modified_ms: modified,
            accessible: true,
        });
    }
    let _ = report_progress(callback_ref, total_children, total_children, "Mapa listo");

    entries.sort_by(|a, b| {
        b.size_bytes
            .cmp(&a.size_bytes)
            .then_with(|| a.name.to_lowercase().cmp(&b.name.to_lowercase()))
    });
    let total_bytes = entries
        .iter()
        .fold(0u64, |acc, e| acc.saturating_add(e.size_bytes));
    let file_count = entries
        .iter()
        .fold(0u64, |acc, e| acc.saturating_add(e.file_count));

    Ok(SpaceMap {
        path,
        total_bytes,
        file_count,
        entries,
        skipped_entries,
        cancelled: false,
        elapsed_us: start.elapsed().as_micros() as u64,
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::atomic::{AtomicBool, AtomicU32, Ordering};

    fn temp_base(tag: &str) -> PathBuf {
        static COUNTER: AtomicU32 = AtomicU32::new(0);
        let n = COUNTER.fetch_add(1, Ordering::SeqCst);
        let base = std::env::temp_dir().join(format!(
            "pluma-analysis-{tag}-{}-{n}",
            std::process::id()
        ));
        let _ = fs::remove_dir_all(&base);
        fs::create_dir_all(&base).unwrap();
        base
    }

    fn s(path: &Path) -> String {
        path.to_string_lossy().into_owned()
    }

    struct CancelAfterFirst {
        seen: AtomicBool,
    }

    impl AnalysisCallback for CancelAfterFirst {
        fn on_progress(&self, _done: u64, _total: u64, _stage: String) -> bool {
            !self.seen.swap(true, Ordering::SeqCst)
        }
    }

    #[test]
    fn sha256_vectores_conocidos_y_streaming() {
        assert_eq!(
            sha256_hex(b""),
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
        );
        assert_eq!(
            sha256_hex(b"abc"),
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        );
        let data = vec![b'a'; 1_000_000];
        let mut hasher = Sha256::new();
        for chunk in data.chunks(7_777) {
            hasher.update(chunk);
        }
        let streamed: String = hasher
            .finalize()
            .iter()
            .map(|b| format!("{b:02x}"))
            .collect();
        assert_eq!(
            streamed,
            "cdc76e5c9914fb9281a1c7e284d73e67f1809a48a497200e046d39ccc7112cd0"
        );
    }

    #[test]
    fn duplicados_exactos_y_exclusiones() {
        let base = temp_base("duplicates");
        fs::create_dir_all(base.join("Camera")).unwrap();
        fs::create_dir_all(base.join("Download")).unwrap();
        fs::create_dir_all(base.join("Pictures/.thumbnails")).unwrap();
        fs::create_dir_all(base.join(".PlumaTrash")).unwrap();
        fs::create_dir_all(base.join("Android/data/app")).unwrap();
        let photo = vec![7u8; 300_000];
        fs::write(base.join("Camera/foto.jpg"), &photo).unwrap();
        fs::write(base.join("Download/copia.jpg"), &photo).unwrap();
        fs::write(base.join("Pictures/.thumbnails/foto.jpg"), &photo).unwrap();
        fs::write(base.join(".PlumaTrash/foto.jpg"), &photo).unwrap();
        fs::write(base.join("Android/data/app/foto.jpg"), &photo).unwrap();
        // Mismo tamaño y misma muestra inicial, final distinto.
        let mut almost = photo.clone();
        *almost.last_mut().unwrap() = 9;
        fs::write(base.join("Download/casi.jpg"), &almost).unwrap();
        // Mismo tamaño, contenido distinto desde el inicio.
        fs::write(base.join("Download/otra.jpg"), vec![8u8; 300_000]).unwrap();
        fs::write(base.join("vacio1.txt"), b"").unwrap();
        fs::write(base.join("vacio2.txt"), b"").unwrap();
        fs::write(base.join("unico.txt"), b"solo").unwrap();

        let report = find_duplicates(s(&base), None).unwrap();
        assert!(!report.cancelled);
        assert_eq!(report.groups.len(), 1);
        assert_eq!(report.groups[0].files.len(), 2);
        assert_eq!(report.groups[0].size_bytes, 300_000);
        assert_eq!(report.total_recoverable_bytes, 300_000);
        assert_eq!(report.scanned_files, 5);
        assert!(report.candidate_files >= 4);
        assert!(report.hashed_bytes > 0);
        let names: Vec<&str> = report.groups[0]
            .files
            .iter()
            .map(|f| f.name.as_str())
            .collect();
        assert!(names.contains(&"foto.jpg"));
        assert!(names.contains(&"copia.jpg"));

        let _ = fs::remove_dir_all(&base);
    }

    #[cfg(unix)]
    #[test]
    fn duplicados_no_cuentan_enlaces() {
        let base = temp_base("duplicate-links");
        fs::write(base.join("real.bin"), vec![3u8; 10_000]).unwrap();
        fs::write(base.join("copia.bin"), vec![3u8; 10_000]).unwrap();
        std::os::unix::fs::symlink(base.join("real.bin"), base.join("enlace.bin")).unwrap();
        fs::hard_link(base.join("real.bin"), base.join("duro.bin")).unwrap();

        let report = find_duplicates(s(&base), None).unwrap();
        assert_eq!(report.groups.len(), 1);
        assert_eq!(report.groups[0].files.len(), 2);
        assert_eq!(report.total_recoverable_bytes, 10_000);

        let _ = fs::remove_dir_all(&base);
    }

    #[test]
    fn duplicados_cancelado_no_entrega_parciales() {
        let base = temp_base("duplicate-cancel");
        for i in 0..600 {
            fs::write(base.join(format!("f{i}.bin")), vec![1u8; 100]).unwrap();
        }
        let callback = CancelAfterFirst {
            seen: AtomicBool::new(false),
        };
        let report = find_duplicates(s(&base), Some(Box::new(callback))).unwrap();
        assert!(report.cancelled);
        assert!(report.groups.is_empty());
        assert_eq!(report.total_recoverable_bytes, 0);
        let _ = fs::remove_dir_all(&base);
    }

    #[test]
    fn mapa_suma_hijos_y_marca_protegidas() {
        let base = temp_base("space");
        fs::create_dir_all(base.join("DCIM/Camera")).unwrap();
        fs::write(base.join("DCIM/Camera/a.jpg"), vec![0u8; 100]).unwrap();
        fs::write(base.join("DCIM/b.jpg"), vec![0u8; 50]).unwrap();
        fs::create_dir_all(base.join("Download")).unwrap();
        fs::write(base.join("Download/app.apk"), vec![0u8; 30]).unwrap();
        fs::write(base.join("suelto.txt"), vec![0u8; 5]).unwrap();
        fs::create_dir_all(base.join(".PlumaTrash")).unwrap();
        fs::write(base.join(".PlumaTrash/viejo.bin"), vec![0u8; 20]).unwrap();
        fs::create_dir_all(base.join("Android/data/app")).unwrap();
        fs::write(base.join("Android/data/app/secreto.bin"), vec![0u8; 999]).unwrap();
        fs::create_dir_all(base.join("Android/media")).unwrap();
        fs::write(base.join("Android/media/c.bin"), vec![0u8; 10]).unwrap();

        let map = space_map(s(&base), s(&base), None).unwrap();
        assert!(!map.cancelled);
        assert_eq!(map.total_bytes, 215);
        assert_eq!(map.file_count, 6);
        assert_eq!(map.entries[0].name, "DCIM");
        assert_eq!(map.entries[0].size_bytes, 150);
        assert_eq!(map.entries[0].file_count, 2);
        let android = map.entries.iter().find(|e| e.name == "Android").unwrap();
        assert_eq!(android.size_bytes, 10);
        assert_eq!(android.file_count, 1);

        let android_map = space_map(s(&base.join("Android")), s(&base), None).unwrap();
        let data = android_map
            .entries
            .iter()
            .find(|e| e.name == "data")
            .unwrap();
        assert!(!data.accessible);
        assert_eq!(data.size_bytes, 0);
        assert_eq!(android_map.total_bytes, 10);

        let _ = fs::remove_dir_all(&base);
    }

    #[cfg(unix)]
    #[test]
    fn mapa_no_duplica_enlaces() {
        let base = temp_base("space-links");
        fs::create_dir_all(base.join("real")).unwrap();
        fs::write(base.join("real/dentro.bin"), vec![0u8; 100]).unwrap();
        std::os::unix::fs::symlink(base.join("real"), base.join("enlace-carpeta")).unwrap();
        fs::hard_link(base.join("real/dentro.bin"), base.join("duro.bin")).unwrap();

        let map = space_map(s(&base), s(&base), None).unwrap();
        // 100 del archivo una sola vez + el tamaño propio del
        // enlace simbólico (su ruta), nunca otros 100 del destino.
        assert!(map.total_bytes >= 100 && map.total_bytes < 200);
        assert_eq!(map.file_count, 1);
        let real = map.entries.iter().find(|e| e.name == "real").unwrap();
        assert_eq!(real.size_bytes, 100);

        let _ = fs::remove_dir_all(&base);
    }

    #[test]
    fn mapa_cancelado_no_entrega_parciales() {
        let base = temp_base("space-cancel");
        fs::write(base.join("a.bin"), vec![0u8; 10]).unwrap();
        fs::write(base.join("b.bin"), vec![0u8; 10]).unwrap();
        let callback = CancelAfterFirst {
            seen: AtomicBool::new(false),
        };
        let map = space_map(s(&base), s(&base), Some(Box::new(callback))).unwrap();
        assert!(map.cancelled);
        assert!(map.entries.is_empty());
        assert_eq!(map.total_bytes, 0);
        let _ = fs::remove_dir_all(&base);
    }
}
