//! Lector Office ligero (v0.3.15): .docx/.xlsx/.pptx de solo lectura.
//!
//! OOXML es un ZIP con XML dentro, así que se reutiliza el crate
//! `zip` que Pluma ya trae y el XML se lee con un tokenizador
//! propio mínimo (sin librerías nuevas: la meta era sumar
//! 150–400 KB, no los ~6 MB de Apache POI). Solo lectura: este
//! módulo nunca modifica el archivo de el usuario y no toca la red.
//!
//! Seguridad: límites de tamaño de archivo, número de entradas,
//! tamaño descomprimido por parte y total (zip bombs), rutas
//! internas validadas (nada de `..` ni rutas absolutas en las
//! relaciones) y topes de bloques/filas/celdas/diapositivas e
//! imágenes. Lo que pasa del tope se marca `truncated` y la
//! pantalla avisa, en vez de cargar memoria sin límite.
//! Los formatos viejos binarios (.doc/.xls/.ppt) y los archivos
//! protegidos con contraseña (contenedor OLE) dan un aviso claro
//! en español para abrirlos con otra app.

use std::fs::File;
use std::io::Read;
use std::path::Path;

use crate::{display_name, PlumaError};

#[path = "office_common.rs"]
mod office_common;
#[path = "office_docx.rs"]
mod office_docx;
#[path = "office_xlsx.rs"]
mod office_xlsx;
#[path = "office_pptx.rs"]
mod office_pptx;
use office_common::*;
#[cfg(test)]
use office_xlsx::{col_index, format_number};


/// Un tramo de texto con su formato básico (Word/PowerPoint).
/// `size_pt` 0 = tamaño por defecto; `color` "" = automático,
/// si no "#RRGGBB".
#[derive(Debug, Clone, uniffi::Record)]
pub struct OfficeRun {
    pub text: String,
    pub bold: bool,
    pub italic: bool,
    pub underline: bool,
    pub size_pt: f64,
    pub color: String,
}

impl OfficeRun {
    pub(crate) fn plain(text: String, bold: bool, italic: bool, underline: bool) -> Self {
        OfficeRun {
            text,
            bold,
            italic,
            underline,
            size_pt: 0.0,
            color: String::new(),
        }
    }
}

/// Una celda de tabla (Word) o de hoja (Excel), ya formateada
/// para mostrar: fechas, moneda y porcentaje salen como texto.
/// Los campos de maquetación alimentan la vista de impresión
/// (v0.3.16): alineación, relleno, bordes y combinadas.
#[derive(Debug, Clone, uniffi::Record)]
pub struct OfficeCell {
    pub text: String,
    pub bold: bool,
    pub runs: Vec<OfficeRun>,
    /// "left" | "center" | "right" | "justify" | "" (auto)
    pub align: String,
    /// "#RRGGBB" o "" sin relleno.
    pub fill: String,
    /// Letras de lados con borde: p. ej. "tblr", "" sin bordes.
    pub borders: String,
    pub col_span: u32,
    pub size_pt: f64,
    pub color: String,
    pub wrap: bool,
}

impl OfficeCell {
    pub(crate) fn simple(text: String, bold: bool) -> Self {
        OfficeCell {
            text,
            bold,
            runs: Vec::new(),
            align: String::new(),
            fill: String::new(),
            borders: String::new(),
            col_span: 1,
            size_pt: 0.0,
            color: String::new(),
            wrap: false,
        }
    }
}

/// Celda combinada de Excel (0-based).
#[derive(Debug, Clone, uniffi::Record)]
pub struct OfficeMerge {
    pub row: u32,
    pub col: u32,
    pub row_span: u32,
    pub col_span: u32,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct OfficeRow {
    pub cells: Vec<OfficeCell>,
}

/// Imagen incrustada. Viaja en base64 (tope de tamaño en Rust)
/// para que Kotlin la decodifique con BitmapFactory.
#[derive(Debug, Clone, uniffi::Record)]
pub struct OfficeImage {
    pub name: String,
    pub data_base64: String,
}

/// Bloque de un documento Word o de una diapositiva.
/// `kind`: "heading" | "paragraph" | "list" | "table" | "image"
/// | "pagebreak". Los campos de maquetación (alineación,
/// espacios, sangría, tamaño de imagen, anchos de tabla) son
/// para la vista de impresión; 0 = por defecto.
#[derive(Debug, Clone, uniffi::Record)]
pub struct OfficeBlock {
    pub kind: String,
    /// Nivel de título (1..6) o de lista; 0 en lo demás.
    pub level: u32,
    pub runs: Vec<OfficeRun>,
    pub rows: Vec<OfficeRow>,
    pub image: Option<OfficeImage>,
    /// "left" | "center" | "right" | "justify" | ""
    pub align: String,
    pub space_before_pt: f64,
    pub space_after_pt: f64,
    pub line_spacing: f64,
    pub indent_pt: f64,
    pub first_line_indent_pt: f64,
    pub image_width_pt: f64,
    pub image_height_pt: f64,
    /// Anchos de columna de tabla en puntos (Word tblGrid).
    pub col_widths_pt: Vec<f64>,
}

impl OfficeBlock {
    pub(crate) fn new(kind: &str, level: u32) -> Self {
        OfficeBlock {
            kind: kind.to_string(),
            level,
            runs: Vec::new(),
            rows: Vec::new(),
            image: None,
            align: String::new(),
            space_before_pt: 0.0,
            space_after_pt: 0.0,
            line_spacing: 0.0,
            indent_pt: 0.0,
            first_line_indent_pt: 0.0,
            image_width_pt: 0.0,
            image_height_pt: 0.0,
            col_widths_pt: Vec::new(),
        }
    }
}

/// Hoja de Excel con sus filas ya formateadas y su maquetación
/// de impresión (altos de fila, combinadas, página y área).
#[derive(Debug, Clone, uniffi::Record)]
pub struct OfficeSheet {
    pub name: String,
    pub rows: Vec<OfficeRow>,
    /// Ancho de cada columna en unidades Excel (aprox. caracteres).
    pub col_widths: Vec<f64>,
    pub truncated: bool,
    /// Alto de cada fila en puntos; 0 = por defecto.
    pub row_heights_pt: Vec<f64>,
    pub merges: Vec<OfficeMerge>,
    pub page_landscape: bool,
    pub page_width_pt: f64,
    pub page_height_pt: f64,
    pub margin_pt: f64,
    /// Área de impresión 0-based inclusiva; -1 = toda la hoja.
    pub print_row_from: i32,
    pub print_row_to: i32,
    pub print_col_from: i32,
    pub print_col_to: i32,
    pub show_gridlines: bool,
}

/// Forma posicionada de una diapositiva (vista de impresión):
/// coordenadas en puntos sobre la diapositiva.
#[derive(Debug, Clone, uniffi::Record)]
pub struct OfficeShape {
    /// "text" | "image"
    pub kind: String,
    pub x_pt: f64,
    pub y_pt: f64,
    pub width_pt: f64,
    pub height_pt: f64,
    pub runs: Vec<OfficeRun>,
    pub align: String,
    /// "#RRGGBB" o "" sin relleno.
    pub fill: String,
    pub image: Option<OfficeImage>,
    pub is_title: bool,
}

/// Diapositiva de PowerPoint en orden de presentación.
#[derive(Debug, Clone, uniffi::Record)]
pub struct OfficeSlide {
    pub number: u32,
    pub title: String,
    pub blocks: Vec<OfficeBlock>,
    pub shapes: Vec<OfficeShape>,
    /// Fondo "#RRGGBB" o "" (blanco por defecto).
    pub background: String,
}

/// Sección de Word: geometría de página (vertical u
/// horizontal) que aplica desde el bloque `block_from` hasta
/// la siguiente sección. Un documento puede mezclar hojas
/// verticales y horizontales; cada una se muestra completa
/// a su proporción.
#[derive(Debug, Clone, uniffi::Record)]
pub struct OfficeSection {
    pub block_from: u32,
    pub page_width_pt: f64,
    pub page_height_pt: f64,
    pub margin_top_pt: f64,
    pub margin_right_pt: f64,
    pub margin_bottom_pt: f64,
    pub margin_left_pt: f64,
}

/// Documento Office listo para mostrar. Solo se llena la parte
/// que aplica: `blocks` (Word), `sheets` (Excel) o `slides`
/// (PowerPoint).
#[derive(Debug, Clone, uniffi::Record)]
pub struct OfficeDocument {
    /// "docx" | "xlsx" | "pptx"
    pub kind: String,
    pub blocks: Vec<OfficeBlock>,
    /// Secciones Word en orden (vacío en Excel/PowerPoint).
    pub sections: Vec<OfficeSection>,
    pub sheets: Vec<OfficeSheet>,
    pub slides: Vec<OfficeSlide>,
    pub truncated: bool,
    /// Aviso suave en español (p. ej. contenido recortado), o "".
    pub warning: String,
    /// Página Word en puntos (carta 612×792 por defecto).
    pub page_width_pt: f64,
    pub page_height_pt: f64,
    pub margin_top_pt: f64,
    pub margin_right_pt: f64,
    pub margin_bottom_pt: f64,
    pub margin_left_pt: f64,
    /// Diapositiva PowerPoint en puntos (16:9 = 960×540 típico).
    pub slide_width_pt: f64,
    pub slide_height_pt: f64,
}

impl OfficeDocument {
    pub(crate) fn new(kind: &str) -> Self {
        OfficeDocument {
            kind: kind.to_string(),
            blocks: Vec::new(),
            sections: Vec::new(),
            sheets: Vec::new(),
            slides: Vec::new(),
            truncated: false,
            warning: String::new(),
            page_width_pt: 612.0,
            page_height_pt: 792.0,
            margin_top_pt: 72.0,
            margin_right_pt: 72.0,
            margin_bottom_pt: 72.0,
            margin_left_pt: 72.0,
            slide_width_pt: 960.0,
            slide_height_pt: 540.0,
        }
    }
}

// ---- Límites (zip bombs y memoria) ----
pub(crate) const MAX_FILE_BYTES: u64 = 128 * 1024 * 1024;
pub(crate) const MAX_ENTRIES: usize = 4096;
pub(crate) const MAX_PART_BYTES: u64 = 24 * 1024 * 1024;
pub(crate) const MAX_TOTAL_BYTES: u64 = 96 * 1024 * 1024;
pub(crate) const MAX_IMAGE_BYTES: u64 = 8 * 1024 * 1024;
pub(crate) const MAX_IMAGES_TOTAL: u64 = 24 * 1024 * 1024;
pub(crate) const MAX_BLOCKS: usize = 6000;
pub(crate) const MAX_ROWS_PER_SHEET: usize = 2000;
pub(crate) const MAX_CELLS_PER_SHEET: usize = 60_000;
pub(crate) const MAX_COLS: usize = 64;
pub(crate) const MAX_SLIDES: usize = 500;
pub(crate) const MAX_TEXT_CHARS: usize = 2_000_000;

pub(crate) fn err(detail: String) -> PlumaError {
    PlumaError::Io { detail }
}

/// Lee un documento Office moderno (.docx/.xlsx/.pptx).
/// Errores en español, listos para mostrar con salida a otra app.
#[uniffi::export]
pub fn read_office_file(path: String) -> Result<OfficeDocument, PlumaError> {
    let p = Path::new(&path);
    let name = display_name(p);
    let ext = p
        .extension()
        .map(|e| e.to_string_lossy().to_lowercase())
        .unwrap_or_default();

    let meta = std::fs::metadata(p).map_err(|e| {
        err(format!(
            "No se pudo abrir «{name}»: {}",
            crate::describe_io(&e)
        ))
    })?;
    if meta.len() > MAX_FILE_BYTES {
        return Err(err(format!(
            "«{name}» es demasiado grande para leerlo aquí. Ábrelo con otra app."
        )));
    }

    // Firma OLE (D0 CF 11 E0): formato viejo binario o documento
    // moderno protegido con contraseña (Office lo envuelve en OLE).
    let mut head = [0u8; 8];
    let head_len = File::open(p)
        .and_then(|mut f| f.read(&mut head))
        .unwrap_or(0);
    let is_ole = head_len >= 8 && head == [0xD0, 0xCF, 0x11, 0xE0, 0xA1, 0xB1, 0x1A, 0xE1];
    if is_ole || matches!(ext.as_str(), "doc" | "xls" | "ppt") {
        return Err(err(if matches!(ext.as_str(), "docx" | "xlsx" | "pptx") {
            format!(
                "«{name}» está protegido con contraseña o cifrado, \
                 así que no se puede leer aquí. Ábrelo con otra app."
            )
        } else {
            format!(
                "«{name}» es de formato antiguo (.doc/.xls/.ppt) y \
                 todavía no se lee aquí. Ábrelo con otra app."
            )
        }));
    }
    if !matches!(ext.as_str(), "docx" | "xlsx" | "pptx") {
        return Err(err(format!(
            "«{name}» no es un documento Word, Excel o PowerPoint moderno."
        )));
    }

    let file = File::open(p).map_err(|e| {
        err(format!(
            "No se pudo abrir «{name}»: {}",
            crate::describe_io(&e)
        ))
    })?;
    let mut zip = zip::ZipArchive::new(file).map_err(|_| {
        err(format!(
            "«{name}» está dañado o no es un documento Office válido."
        ))
    })?;
    if zip.len() > MAX_ENTRIES {
        return Err(err(format!(
            "«{name}» trae demasiadas partes internas; no se lee aquí por seguridad."
        )));
    }
    // Total descomprimido declarado: primera defensa anti zip bomb.
    let mut declared_total: u64 = 0;
    for i in 0..zip.len() {
        if let Ok(entry) = zip.by_index(i) {
            declared_total = declared_total.saturating_add(entry.size());
            let entry_name = entry
                .name()
                .map(|c| c.into_owned())
                .unwrap_or_else(|_| String::from_utf8_lossy(entry.name_raw()).into_owned());
            if entry.size() > MAX_PART_BYTES && !is_media(&entry_name.to_lowercase()) {
                return Err(err(format!(
                    "«{name}» trae una parte interna demasiado grande; \
                     no se lee aquí por seguridad."
                )));
            }
        }
    }
    if declared_total > MAX_TOTAL_BYTES {
        return Err(err(format!(
            "«{name}» se descomprime a un tamaño enorme; \
             no se lee aquí por seguridad."
        )));
    }

    let mut pkg = Package {
        zip,
        read_total: 0,
        images_total: 0,
        truncated: false,
    };
    let mut doc = match ext.as_str() {
        "docx" => office_docx::read_docx(&mut pkg, &name)?,
        "xlsx" => office_xlsx::read_xlsx(&mut pkg, &name)?,
        _ => office_pptx::read_pptx(&mut pkg, &name)?,
    };
    if pkg.truncated {
        doc.truncated = true;
    }
    if doc.truncated && doc.warning.is_empty() {
        doc.warning =
            "Documento muy grande: se muestra una parte. Ábrelo con otra app para verlo completo."
                .to_string();
    }
    Ok(doc)
}

fn is_media(lower_name: &str) -> bool {
    lower_name.contains("/media/")
        || lower_name.ends_with(".png")
        || lower_name.ends_with(".jpg")
        || lower_name.ends_with(".jpeg")
        || lower_name.ends_with(".gif")
        || lower_name.ends_with(".bmp")
        || lower_name.ends_with(".webp")
        || lower_name.ends_with(".emf")
        || lower_name.ends_with(".wmf")
}

/// Paquete OOXML abierto, con contadores de límites.

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::Write;

    /// Arma un OOXML de prueba en memoria y lo guarda temporal.
    fn write_package(tag: &str, parts: &[(&str, &[u8])]) -> String {
        let path = std::env::temp_dir().join(format!(
            "pluma-office-{tag}-{}.tmp",
            std::process::id()
        ));
        let file = File::create(&path).unwrap();
        let mut zip = zip::ZipWriter::new(file);
        let options = zip::write::SimpleFileOptions::default()
            .compression_method(zip::CompressionMethod::Deflated);
        for (name, data) in parts {
            zip.start_file(*name, options).unwrap();
            zip.write_all(data).unwrap();
        }
        zip.finish().unwrap();
        path.to_string_lossy().into_owned()
    }

    fn with_ext(path: &str, ext: &str) -> String {
        let new = format!("{path}.{ext}");
        std::fs::copy(path, &new).unwrap();
        new
    }

    const PNG_1PX: &[u8] = &[
        0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00, 0x00, 0x0D, 0x49, 0x48,
        0x44, 0x52, 0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01, 0x08, 0x06, 0x00, 0x00,
        0x00, 0x1F, 0x15, 0xC4, 0x89, 0x00, 0x00, 0x00, 0x0A, 0x49, 0x44, 0x41, 0x54, 0x78,
        0x9C, 0x63, 0x00, 0x01, 0x00, 0x00, 0x05, 0x00, 0x01, 0x0D, 0x0A, 0x2D, 0xB4, 0x00,
        0x00, 0x00, 0x00, 0x49, 0x45, 0x4E, 0x44, 0xAE, 0x42, 0x60, 0x82,
    ];

    #[test]
    fn docx_titulos_formato_lista_tabla_e_imagen() {
        let document = r#"<?xml version="1.0"?>
<w:document xmlns:w="urn:w" xmlns:a="urn:a" xmlns:r="urn:r"><w:body>
<w:p><w:pPr><w:pStyle w:val="Heading1"/></w:pPr><w:r><w:t>Guía de Pluma</w:t></w:r></w:p>
<w:p><w:r><w:t>Hola </w:t></w:r><w:r><w:rPr><w:b/></w:rPr><w:t>el usuario</w:t></w:r><w:r><w:t>: texto &amp; más</w:t></w:r></w:p>
<w:p><w:pPr><w:numPr><w:ilvl w:val="0"/></w:numPr></w:pPr><w:r><w:t>Primer punto</w:t></w:r></w:p>
<w:tbl><w:tr><w:tc><w:p><w:r><w:rPr><w:b/></w:rPr><w:t>Nombre</w:t></w:r></w:p></w:tc><w:tc><w:p><w:r><w:t>Precio</w:t></w:r></w:p></w:tc></w:tr>
<w:tr><w:tc><w:p><w:r><w:t>Pluma</w:t></w:r></w:p></w:tc><w:tc><w:p><w:r><w:t>$10</w:t></w:r></w:p></w:tc></w:tr></w:tbl>
<w:p><w:r><w:drawing><a:blip r:embed="rId5"/></w:drawing></w:r></w:p>
</w:body></w:document>"#;
        let rels = r#"<?xml version="1.0"?>
<Relationships xmlns="urn:rel"><Relationship Id="rId5" Type="urn:image" Target="media/image1.png"/></Relationships>"#;
        let base = write_package(
            "docx",
            &[
                ("word/document.xml", document.as_bytes()),
                ("word/_rels/document.xml.rels", rels.as_bytes()),
                ("word/media/image1.png", PNG_1PX),
            ],
        );
        let path = with_ext(&base, "docx");
        let doc = read_office_file(path).unwrap();
        assert_eq!(doc.kind, "docx");
        assert_eq!(doc.blocks[0].kind, "heading");
        assert_eq!(doc.blocks[0].level, 1);
        assert_eq!(doc.blocks[1].kind, "paragraph");
        assert!(doc.blocks[1].runs.iter().any(|r| r.text == "el usuario" && r.bold));
        assert!(doc.blocks[1].runs.iter().any(|r| r.text.contains("texto & más")));
        assert_eq!(doc.blocks[2].kind, "list");
        assert_eq!(doc.blocks[3].kind, "table");
        assert_eq!(doc.blocks[3].rows[0].cells[0].text, "Nombre");
        assert!(doc.blocks[3].rows[0].cells[0].bold);
        assert_eq!(doc.blocks[3].rows[1].cells[1].text, "$10");
        assert_eq!(doc.blocks[4].kind, "image");
        assert!(doc.blocks[4].image.as_ref().unwrap().data_base64.starts_with("iVBOR"));
    }

    #[test]
    fn xlsx_hojas_valores_fecha_moneda_porcentaje_y_formula() {
        let workbook = r#"<?xml version="1.0"?>
<workbook xmlns="urn:x" xmlns:r="urn:r"><sheets>
<sheet name="Ventas" sheetId="1" r:id="rId1"/>
<sheet name="Resumen" sheetId="2" r:id="rId2"/>
</sheets></workbook>"#;
        let rels = r#"<?xml version="1.0"?>
<Relationships xmlns="urn:rel">
<Relationship Id="rId1" Type="urn:sheet" Target="worksheets/sheet1.xml"/>
<Relationship Id="rId2" Type="urn:sheet" Target="worksheets/sheet2.xml"/>
</Relationships>"#;
        let shared = r#"<?xml version="1.0"?>
<sst xmlns="urn:x"><si><t>Producto</t></si><si><t>Pluma</t></si></sst>"#;
        let styles = r#"<?xml version="1.0"?>
<styleSheet xmlns="urn:x">
<numFmts count="1"><numFmt numFmtId="164" formatCode="&quot;$&quot;#,##0.00"/></numFmts>
<cellXfs count="4">
<xf numFmtId="0"/><xf numFmtId="14"/><xf numFmtId="164"/><xf numFmtId="10"/>
</cellXfs></styleSheet>"#;
        // 45658 = 2025-01-01 en serial Excel 1900.
        let sheet1 = r#"<?xml version="1.0"?>
<worksheet xmlns="urn:x"><cols><col min="1" max="1" width="18"/></cols>
<sheetData>
<row r="1"><c r="A1" t="s"><v>0</v></c><c r="B1" t="inlineStr"><is><t>Fecha</t></is></c><c r="C1" t="str"><v>Total</v></c></row>
<row r="2"><c r="A2" t="s"><v>1</v></c><c r="B2" s="1"><v>45658</v></c><c r="C2" s="2"><f>SUM(D2:D2)</f><v>1234.5</v></c><c r="D2" s="3"><v>0.25</v></c></row>
</sheetData></worksheet>"#;
        let sheet2 = r#"<?xml version="1.0"?>
<worksheet xmlns="urn:x"><sheetData>
<row r="1"><c r="A1"><v>42</v></c><c r="C1" t="b"><v>1</v></c></row>
</sheetData></worksheet>"#;
        let base = write_package(
            "xlsx",
            &[
                ("xl/workbook.xml", workbook.as_bytes()),
                ("xl/_rels/workbook.xml.rels", rels.as_bytes()),
                ("xl/sharedStrings.xml", shared.as_bytes()),
                ("xl/styles.xml", styles.as_bytes()),
                ("xl/worksheets/sheet1.xml", sheet1.as_bytes()),
                ("xl/worksheets/sheet2.xml", sheet2.as_bytes()),
            ],
        );
        let path = with_ext(&base, "xlsx");
        let doc = read_office_file(path).unwrap();
        assert_eq!(doc.sheets.len(), 2);
        assert_eq!(doc.sheets[0].name, "Ventas");
        assert_eq!(doc.sheets[0].col_widths[0], 18.0);
        assert_eq!(doc.sheets[0].rows[0].cells[0].text, "Producto");
        assert_eq!(doc.sheets[0].rows[0].cells[1].text, "Fecha");
        assert_eq!(doc.sheets[0].rows[1].cells[0].text, "Pluma");
        assert_eq!(doc.sheets[0].rows[1].cells[1].text, "01/01/2025");
        assert_eq!(doc.sheets[0].rows[1].cells[2].text, "$1,234.50");
        assert_eq!(doc.sheets[0].rows[1].cells[3].text, "25.00%");
        assert_eq!(doc.sheets[1].rows[0].cells[0].text, "42");
        assert_eq!(doc.sheets[1].rows[0].cells[1].text, "");
        assert_eq!(doc.sheets[1].rows[0].cells[2].text, "VERDADERO");
    }

    #[test]
    fn xlsx_tabla_modelada_con_estilo() {
        let workbook = r#"<?xml version="1.0"?>
<workbook xmlns="urn:x" xmlns:r="urn:r"><sheets>
<sheet name="Ventas" sheetId="1" r:id="rId1"/></sheets></workbook>"#;
        let rels = r#"<?xml version="1.0"?>
<Relationships xmlns="urn:rel">
<Relationship Id="rId1" Type="urn:sheet" Target="worksheets/sheet1.xml"/>
</Relationships>"#;
        let sheet = r#"<?xml version="1.0"?>
<worksheet xmlns="urn:x" xmlns:r="urn:r"><sheetData>
<row r="1"><c r="A1" t="inlineStr"><is><t>Producto</t></is></c><c r="B1" t="inlineStr"><is><t>Total</t></is></c></row>
<row r="2"><c r="A2" t="inlineStr"><is><t>Pluma</t></is></c><c r="B2"><v>10</v></c></row>
<row r="3"><c r="A3" t="inlineStr"><is><t>Tinta</t></is></c><c r="B3"><v>20</v></c></row>
</sheetData><tableParts count="1"><tablePart r:id="rId9"/></tableParts></worksheet>"#;
        let sheet_rels = r#"<?xml version="1.0"?>
<Relationships xmlns="urn:rel">
<Relationship Id="rId9" Type="urn:table" Target="../tables/table1.xml"/>
</Relationships>"#;
        let table = r#"<?xml version="1.0"?>
<table xmlns="urn:x" name="Tabla1" ref="A1:B3">
<tableStyleInfo name="TableStyleMedium9" showRowStripes="1"/>
</table>"#;
        let base = write_package("xlsx", &[
            ("xl/workbook.xml", workbook.as_bytes()),
            ("xl/_rels/workbook.xml.rels", rels.as_bytes()),
            ("xl/worksheets/sheet1.xml", sheet.as_bytes()),
            ("xl/worksheets/_rels/sheet1.xml.rels", sheet_rels.as_bytes()),
            ("xl/tables/table1.xml", table.as_bytes()),
        ]);
        let doc = read_office_file(with_ext(&base, "xlsx")).unwrap();
        let rows = &doc.sheets[0].rows;
        assert!(rows[0].cells[0].bold);
        assert_eq!(rows[0].cells[0].fill, "#4472C4");
        assert_eq!(rows[0].cells[0].color, "#FFFFFF");
        assert!(!rows[0].cells[0].borders.is_empty());
        assert_eq!(rows[2].cells[0].fill, "#D9E2F3");
    }

    #[test]
    fn pptx_orden_titulo_texto_e_imagen() {
        let presentation = r#"<?xml version="1.0"?>
<p:presentation xmlns:p="urn:p" xmlns:r="urn:r"><p:sldIdLst>
<p:sldId id="256" r:id="rId2"/><p:sldId id="257" r:id="rId1"/>
</p:sldIdLst></p:presentation>"#;
        let rels = r#"<?xml version="1.0"?>
<Relationships xmlns="urn:rel">
<Relationship Id="rId1" Type="urn:slide" Target="slides/slide1.xml"/>
<Relationship Id="rId2" Type="urn:slide" Target="slides/slide2.xml"/>
</Relationships>"#;
        let slide = |title: &str, body: &str| {
            format!(
                r#"<?xml version="1.0"?>
<p:sld xmlns:p="urn:p" xmlns:a="urn:a" xmlns:r="urn:r"><p:cSld><p:spTree>
<p:sp><p:nvSpPr><p:nvPr><p:ph type="title"/></p:nvPr></p:nvSpPr>
<p:txBody><a:p><a:r><a:t>{title}</a:t></a:r></a:p></p:txBody></p:sp>
<p:sp><p:txBody><a:p><a:r><a:t>{body}</a:t></a:r></a:p></p:txBody></p:sp>
<p:pic><p:blipFill><a:blip r:embed="rId9"/></p:blipFill></p:pic>
</p:spTree></p:cSld></p:sld>"#
            )
        };
        let slide_rels = r#"<?xml version="1.0"?>
<Relationships xmlns="urn:rel">
<Relationship Id="rId9" Type="urn:image" Target="../media/image1.png"/>
</Relationships>"#;
        let base = write_package(
            "pptx",
            &[
                ("ppt/presentation.xml", presentation.as_bytes()),
                ("ppt/_rels/presentation.xml.rels", rels.as_bytes()),
                ("ppt/slides/slide1.xml", slide("Segunda", "Cuerpo dos").as_bytes()),
                ("ppt/slides/slide2.xml", slide("Primera", "Cuerpo uno").as_bytes()),
                ("ppt/slides/_rels/slide1.xml.rels", slide_rels.as_bytes()),
                ("ppt/slides/_rels/slide2.xml.rels", slide_rels.as_bytes()),
                ("ppt/media/image1.png", PNG_1PX),
            ],
        );
        let path = with_ext(&base, "pptx");
        let doc = read_office_file(path).unwrap();
        assert_eq!(doc.slides.len(), 2);
        // El orden manda sldIdLst, no el nombre de archivo.
        assert_eq!(doc.slides[0].title, "Primera");
        assert_eq!(doc.slides[1].title, "Segunda");
        assert!(doc.slides[0]
            .blocks
            .iter()
            .any(|b| b.runs.iter().any(|r| r.text == "Cuerpo uno")));
        assert!(doc.slides[0].blocks.iter().any(|b| b.kind == "image"));
    }

    #[test]
    fn formato_antiguo_y_protegido_avisan_en_espanol() {
        let ole: &[u8] = &[0xD0, 0xCF, 0x11, 0xE0, 0xA1, 0xB1, 0x1A, 0xE1, 1, 2, 3];
        let base = std::env::temp_dir().join(format!("pluma-office-ole-{}", std::process::id()));
        std::fs::write(&base, ole).unwrap();
        let doc_path = format!("{}.doc", base.to_string_lossy());
        std::fs::copy(&base, &doc_path).unwrap();
        let err = read_office_file(doc_path).unwrap_err().to_string();
        assert!(err.contains("formato antiguo"), "{err}");

        let docx_path = format!("{}.docx", base.to_string_lossy());
        std::fs::copy(&base, &docx_path).unwrap();
        let err = read_office_file(docx_path).unwrap_err().to_string();
        assert!(err.contains("contraseña"), "{err}");
    }

    #[test]
    fn danado_y_zip_bomb_se_rechazan() {
        let base = std::env::temp_dir().join(format!("pluma-office-bad-{}", std::process::id()));
        std::fs::write(&base, b"esto no es un zip").unwrap();
        let path = format!("{}.docx", base.to_string_lossy());
        std::fs::copy(&base, &path).unwrap();
        assert!(read_office_file(path).is_err());

        // Parte XML descomprimida mayor que el tope: se rechaza.
        let huge = vec![b'a'; (MAX_PART_BYTES + 1) as usize];
        let base = write_package("bomb", &[("word/document.xml", &huge)]);
        let path = with_ext(&base, "docx");
        let err = read_office_file(path).unwrap_err().to_string();
        assert!(err.contains("seguridad"), "{err}");
    }

    #[test]
    fn relaciones_no_salen_del_paquete_ni_a_la_red() {
        assert_eq!(
            resolve_target("word", "media/image1.png").as_deref(),
            Some("word/media/image1.png")
        );
        assert_eq!(
            resolve_target("ppt/slides", "../media/image1.png").as_deref(),
            Some("ppt/media/image1.png")
        );
        assert_eq!(resolve_target("word", "../../etc/passwd"), None);
        assert_eq!(resolve_target("word", "https://example.com/x.png"), None);
        assert_eq!(safe_part("../fuera.xml"), None);
        assert_eq!(safe_part("/word/document.xml").as_deref(), Some("word/document.xml"));
    }

    #[test]
    fn xml_entidades_y_atributos() {
        let events: Vec<Ev> = Xml::new(
            r#"<w:p a="1 &amp; 2"><w:t>Hola &lt;el usuario&gt; &#241;</w:t><w:br/></w:p>"#,
        )
        .collect();
        assert!(matches!(&events[0], Ev::Start { name, attrs, .. }
            if name == "p" && attr(attrs, "a") == Some("1 & 2")));
        assert!(matches!(&events[2], Ev::Text(t) if t == "Hola <el usuario> ñ"));
        assert!(matches!(&events[4], Ev::Start { name, empty: true, .. } if name == "br"));
    }

    #[test]
    fn numeros_excel_bordes() {
        assert_eq!(format_number(45658.0, "mm-dd-yy", false), "01/01/2025");
        assert_eq!(format_number(60.0, "yyyy-mm-dd", false), "28/02/1900");
        assert_eq!(format_number(0.5, "h:mm", false), "12:00");
        assert_eq!(format_number(0.125, "0.0%", false), "12.5%");
        assert_eq!(format_number(1234567.891, "#,##0.00", false), "1,234,567.89");
        assert_eq!(format_number(42.0, "", false), "42");
        assert_eq!(col_index("A1"), 0);
        assert_eq!(col_index("AA10"), 26);
    }
    #[test]
    fn docx_impresion_pagina_margenes_alineacion_y_salto() {
        let document = r#"<?xml version="1.0"?>
<w:document xmlns:w="urn:w"><w:body>
<w:p><w:pPr><w:jc w:val="center"/><w:spacing w:before="240" w:after="120" w:line="360"/></w:pPr>
<w:r><w:rPr><w:b/><w:sz w:val="32"/><w:color w:val="C00000"/></w:rPr><w:t>TECNOLÓGICO</w:t></w:r></w:p>
<w:p><w:r><w:t>Antes</w:t></w:r><w:r><w:br w:type="page"/></w:r></w:p>
<w:p><w:pPr><w:jc w:val="both"/><w:ind w:left="720" w:firstLine="360"/></w:pPr>
<w:r><w:t>Justificado</w:t></w:r></w:p>
<w:tbl><w:tblGrid><w:gridCol w:w="2880"/><w:gridCol w:w="1440"/></w:tblGrid>
<w:tr><w:tc><w:tcPr><w:gridSpan w:val="2"/><w:shd w:fill="D9E2F3"/></w:tcPr>
<w:p><w:pPr><w:jc w:val="center"/></w:pPr><w:r><w:t>Combinada</w:t></w:r></w:p></w:tc></w:tr></w:tbl>
<w:sectPr><w:pgSz w:w="12240" w:h="15840"/>
<w:pgMar w:top="1440" w:right="1080" w:bottom="1440" w:left="1080"/></w:sectPr>
</w:body></w:document>"#;
        let base = write_package("docx-print", &[("word/document.xml", document.as_bytes())]);
        let doc = read_office_file(with_ext(&base, "docx")).unwrap();
        assert_eq!(doc.page_width_pt, 612.0);
        assert_eq!(doc.page_height_pt, 792.0);
        assert_eq!(doc.margin_top_pt, 72.0);
        assert_eq!(doc.margin_left_pt, 54.0);
        let first = &doc.blocks[0];
        assert_eq!(first.align, "center");
        assert_eq!(first.space_before_pt, 12.0);
        assert_eq!(first.line_spacing, 1.5);
        assert_eq!(first.runs[0].size_pt, 16.0);
        assert_eq!(first.runs[0].color, "#C00000");
        assert!(doc.blocks.iter().any(|b| b.kind == "pagebreak"));
        let just = doc.blocks.iter().find(|b| b.align == "justify").unwrap();
        assert_eq!(just.indent_pt, 36.0);
        assert_eq!(just.first_line_indent_pt, 18.0);
        let table = doc.blocks.iter().find(|b| b.kind == "table").unwrap();
        assert_eq!(table.col_widths_pt, vec![144.0, 72.0]);
        assert_eq!(table.rows[0].cells[0].col_span, 2);
        assert_eq!(table.rows[0].cells[0].fill, "#D9E2F3");
        assert_eq!(table.rows[0].cells[0].align, "center");
    }

    #[test]
    fn xlsx_impresion_combinadas_estilos_pagina_y_area() {
        let workbook = r#"<?xml version="1.0"?>
<workbook xmlns="urn:x" xmlns:r="urn:r"><sheets>
<sheet name="Ventas" sheetId="1" r:id="rId1"/></sheets>
<definedNames><definedName name="_xlnm.Print_Area" localSheetId="0">Ventas!$A$1:$C$3</definedName></definedNames>
</workbook>"#;
        let rels = r#"<?xml version="1.0"?>
<Relationships xmlns="urn:rel">
<Relationship Id="rId1" Type="urn:sheet" Target="worksheets/sheet1.xml"/>
</Relationships>"#;
        let styles = r#"<?xml version="1.0"?>
<styleSheet xmlns="urn:x">
<fonts count="2"><font><sz val="11"/></font>
<font><b/><sz val="14"/><color rgb="FFC00000"/></font></fonts>
<fills count="3"><fill><patternFill patternType="none"/></fill>
<fill><patternFill patternType="gray125"/></fill>
<fill><patternFill patternType="solid"><fgColor rgb="FFFFF2CC"/></patternFill></fill></fills>
<borders count="2"><border/><border>
<left style="thin"/><right style="thin"/><top style="thin"/><bottom style="thin"/>
</border></borders>
<cellXfs count="2"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/>
<xf numFmtId="0" fontId="1" fillId="2" borderId="1" applyAlignment="1">
<alignment horizontal="center" wrapText="1"/></xf></cellXfs></styleSheet>"#;
        let sheet = r#"<?xml version="1.0"?>
<worksheet xmlns="urn:x">
<sheetFormatPr defaultRowHeight="15"/>
<cols><col min="1" max="1" width="20"/><col min="2" max="3" width="12"/></cols>
<sheetData>
<row r="1" ht="30"><c r="A1" s="1" t="inlineStr"><is><t>Título</t></is></c></row>
<row r="3"><c r="A3" t="inlineStr"><is><t>Fin</t></is></c></row>
</sheetData>
<mergeCells count="1"><mergeCell ref="A1:C1"/></mergeCells>
<pageSetup paperSize="9" orientation="landscape"/>
<pageMargins left="0.5" right="0.5" top="0.75" bottom="0.75"/>
<printOptions gridLines="1"/>
</worksheet>"#;
        let base = write_package(
            "xlsx-print",
            &[
                ("xl/workbook.xml", workbook.as_bytes()),
                ("xl/_rels/workbook.xml.rels", rels.as_bytes()),
                ("xl/styles.xml", styles.as_bytes()),
                ("xl/worksheets/sheet1.xml", sheet.as_bytes()),
            ],
        );
        let doc = read_office_file(with_ext(&base, "xlsx")).unwrap();
        let sheet = &doc.sheets[0];
        assert_eq!(sheet.col_widths, vec![20.0, 12.0, 12.0]);
        assert_eq!(sheet.row_heights_pt[0], 30.0);
        // La fila 2 saltada existe como vacía.
        assert_eq!(sheet.rows.len(), 3);
        assert_eq!(sheet.merges.len(), 1);
        assert_eq!(sheet.merges[0].col_span, 3);
        let cell = &sheet.rows[0].cells[0];
        assert_eq!(cell.col_span, 3);
        assert!(cell.bold);
        assert_eq!(cell.size_pt, 14.0);
        assert_eq!(cell.color, "#C00000");
        assert_eq!(cell.fill, "#FFF2CC");
        assert_eq!(cell.align, "center");
        assert!(cell.wrap);
        for side in ['t', 'b', 'l', 'r'] {
            assert!(cell.borders.contains(side), "falta borde {side}");
        }
        assert!(sheet.page_landscape);
        assert!(sheet.page_width_pt > sheet.page_height_pt);
        assert_eq!(sheet.margin_pt, 36.0);
        assert!(sheet.show_gridlines);
        assert_eq!(
            (sheet.print_row_from, sheet.print_col_from, sheet.print_row_to, sheet.print_col_to),
            (0, 0, 2, 2)
        );
    }

    #[test]
    fn pptx_impresion_16_9_posiciones_y_fondo() {
        let presentation = r#"<?xml version="1.0"?>
<p:presentation xmlns:p="urn:p" xmlns:r="urn:r">
<p:sldSz cx="12192000" cy="6858000"/>
<p:sldIdLst><p:sldId id="256" r:id="rId1"/></p:sldIdLst></p:presentation>"#;
        let rels = r#"<?xml version="1.0"?>
<Relationships xmlns="urn:rel">
<Relationship Id="rId1" Type="urn:slide" Target="slides/slide1.xml"/>
</Relationships>"#;
        // Título en (72,36)pt de 576x72; cuerpo centrado 24pt rojo.
        let slide = r#"<?xml version="1.0"?>
<p:sld xmlns:p="urn:p" xmlns:a="urn:a" xmlns:r="urn:r"><p:cSld>
<p:bg><p:bgPr><a:solidFill><a:srgbClr val="0B1F4A"/></a:solidFill></p:bgPr></p:bg>
<p:spTree>
<p:sp><p:nvSpPr><p:nvPr><p:ph type="title"/></p:nvPr></p:nvSpPr>
<p:spPr><a:xfrm><a:off x="914400" y="457200"/><a:ext cx="7315200" cy="914400"/></a:xfrm></p:spPr>
<p:txBody><a:p><a:r><a:rPr lang="es" sz="4000" b="1"/><a:t>Pluma</a:t></a:r></a:p></p:txBody></p:sp>
<p:sp><p:spPr><a:xfrm><a:off x="914400" y="1828800"/><a:ext cx="7315200" cy="914400"/></a:xfrm>
<a:solidFill><a:srgbClr val="FFF2CC"/></a:solidFill></p:spPr>
<p:txBody><a:p><a:pPr algn="ctr"/><a:r><a:rPr lang="es" sz="2400">
<a:solidFill><a:srgbClr val="C00000"/></a:solidFill></a:rPr><a:t>Centro</a:t></a:r></a:p></p:txBody></p:sp>
</p:spTree></p:cSld></p:sld>"#;
        let base = write_package(
            "pptx-print",
            &[
                ("ppt/presentation.xml", presentation.as_bytes()),
                ("ppt/_rels/presentation.xml.rels", rels.as_bytes()),
                ("ppt/slides/slide1.xml", slide.as_bytes()),
            ],
        );
        let doc = read_office_file(with_ext(&base, "pptx")).unwrap();
        assert_eq!(doc.slide_width_pt, 960.0);
        assert_eq!(doc.slide_height_pt, 540.0);
        let slide = &doc.slides[0];
        assert_eq!(slide.background, "#0B1F4A");
        assert_eq!(slide.title, "Pluma");
        let title = slide.shapes.iter().find(|s| s.is_title).unwrap();
        assert_eq!((title.x_pt, title.y_pt, title.width_pt), (72.0, 36.0, 576.0));
        assert_eq!(title.runs[0].size_pt, 40.0);
        let body = slide.shapes.iter().find(|s| !s.is_title).unwrap();
        assert_eq!(body.align, "center");
        assert_eq!(body.fill, "#FFF2CC");
        assert_eq!(body.runs[0].size_pt, 24.0);
        assert_eq!(body.runs[0].color, "#C00000");
    }

    #[test]
    fn pptx_sin_posiciones_no_sale_en_blanco() {
        // Como pluma-prueba-powerpoint.pptx: sin sldSz, sin xfrm
        // en las formas y sin diseño. Antes: hoja blanca con la
        // imagen diminuta en la esquina (formas 0×0).
        let presentation = r#"<?xml version="1.0"?>
<p:presentation xmlns:p="urn:p" xmlns:r="urn:r">
<p:sldIdLst><p:sldId id="256" r:id="rId1"/></p:sldIdLst></p:presentation>"#;
        let rels = r#"<?xml version="1.0"?>
<Relationships xmlns="urn:rel">
<Relationship Id="rId1" Type="urn:slide" Target="slides/slide1.xml"/>
</Relationships>"#;
        let slide = r#"<?xml version="1.0"?>
<p:sld xmlns:p="urn:p" xmlns:a="urn:a" xmlns:r="urn:r"><p:cSld><p:spTree>
<p:sp><p:nvSpPr><p:nvPr><p:ph type="title"/></p:nvPr></p:nvSpPr>
<p:txBody><a:p><a:r><a:t>Pluma Files</a:t></a:r></a:p></p:txBody></p:sp>
<p:sp><p:txBody><a:p><a:r><a:t>Navega, ligero como una pluma.</a:t></a:r></a:p>
<a:p><a:r><a:t>Presentación de prueba.</a:t></a:r></a:p></p:txBody></p:sp>
<p:pic><p:blipFill><a:blip r:embed="rId9"/></p:blipFill></p:pic>
</p:spTree></p:cSld></p:sld>"#;
        let slide_rels = r#"<?xml version="1.0"?>
<Relationships xmlns="urn:rel">
<Relationship Id="rId9" Type="urn:image" Target="../media/logo.png"/>
</Relationships>"#;
        let base = write_package(
            "pptx-sin-xfrm",
            &[
                ("ppt/presentation.xml", presentation.as_bytes()),
                ("ppt/_rels/presentation.xml.rels", rels.as_bytes()),
                ("ppt/slides/slide1.xml", slide.as_bytes()),
                ("ppt/slides/_rels/slide1.xml.rels", slide_rels.as_bytes()),
                ("ppt/media/logo.png", PNG_1PX),
            ],
        );
        let doc = read_office_file(with_ext(&base, "pptx")).unwrap();
        assert_eq!((doc.slide_width_pt, doc.slide_height_pt), (960.0, 540.0));
        let shapes = &doc.slides[0].shapes;
        assert!(shapes.len() >= 4, "título + 2 párrafos + imagen");
        for s in shapes {
            assert!(s.width_pt > 50.0 && s.height_pt > 20.0, "{s:?}");
            assert!(s.x_pt >= 0.0 && s.y_pt >= 0.0);
            assert!(s.x_pt + s.width_pt <= 960.0 + 0.01, "{s:?}");
            assert!(s.y_pt + s.height_pt <= 540.0 + 0.01, "{s:?}");
        }
        let title = shapes.iter().find(|s| s.is_title).unwrap();
        assert!(title.y_pt < 100.0);
        let image = shapes.iter().find(|s| s.kind == "image").unwrap();
        assert!(image.width_pt > 200.0 && image.x_pt > 400.0);
    }

    #[test]
    fn docx_horizontal_y_secciones_mezcladas() {
        // Sección 1 vertical; sección 2 horizontal con w/h
        // verticales pero orient="landscape" (generadores que
        // no intercambian): la hoja debe salir horizontal.
        let document = r#"<?xml version="1.0"?>
<w:document xmlns:w="urn:w"><w:body>
<w:p><w:r><w:t>Vertical</w:t></w:r></w:p>
<w:p><w:pPr><w:sectPr><w:pgSz w:w="12240" w:h="15840" w:orient="portrait"/>
<w:pgMar w:top="1440" w:right="1440" w:bottom="1440" w:left="1440"/></w:sectPr></w:pPr>
<w:r><w:t>Fin vertical</w:t></w:r></w:p>
<w:p><w:r><w:t>Horizontal</w:t></w:r></w:p>
<w:sectPr><w:pgSz w:w="12240" w:h="15840" w:orient="landscape"/>
<w:pgMar w:top="720" w:right="720" w:bottom="720" w:left="720"/></w:sectPr>
</w:body></w:document>"#;
        let base = write_package(
            "docx-mixto",
            &[("word/document.xml", document.as_bytes())],
        );
        let doc = read_office_file(with_ext(&base, "docx")).unwrap();
        assert_eq!(doc.sections.len(), 2);
        let (a, b) = (&doc.sections[0], &doc.sections[1]);
        assert_eq!((a.page_width_pt, a.page_height_pt), (612.0, 792.0));
        assert_eq!((b.page_width_pt, b.page_height_pt), (792.0, 612.0));
        assert_eq!(b.margin_left_pt, 36.0);
        // La segunda sección empieza tras el salto, en «Horizontal».
        let from = b.block_from as usize;
        assert_eq!(doc.blocks[from].runs[0].text, "Horizontal");
        assert_eq!(doc.page_width_pt, 612.0);
    }
}
