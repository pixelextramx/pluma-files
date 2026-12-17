//! Excel (.xlsx) sobre la base comun (experimento B).
use super::office_common::*;
use super::*;
use std::collections::HashMap;

// ================= Excel (.xlsx) =================

pub(crate) fn read_xlsx(pkg: &mut Package, name: &str) -> Result<OfficeDocument, PlumaError> {
    let workbook = pkg.read_xml("xl/workbook.xml").ok_or_else(|| {
        err(format!(
            "«{name}» está dañado o no es un libro de Excel válido."
        ))
    })?;
    let rels = read_rels(pkg, "xl/_rels/workbook.xml.rels", "xl");
    let shared = read_shared_strings(pkg);
    let formats = read_xlsx_styles(pkg);
    let print_areas = read_print_areas(&workbook);
    let date1904 = workbook.contains("date1904=\"1\"")
        || workbook.contains("date1904=\"true\"");

    let mut sheet_defs: Vec<(String, String)> = Vec::new();
    for ev in Xml::new(&workbook) {
        if let Ev::Start { name: tag, attrs, .. } = ev {
            if tag == "sheet" {
                let sheet_name = attr(&attrs, "name").unwrap_or("Hoja").to_string();
                if let Some(id) = attr(&attrs, "id") {
                    if let Some(target) = rels.get(id) {
                        sheet_defs.push((sheet_name, target.clone()));
                    }
                }
            }
        }
    }
    if sheet_defs.is_empty() {
        // Respaldo: primera hoja por ruta conocida.
        sheet_defs.push(("Hoja 1".to_string(), "xl/worksheets/sheet1.xml".to_string()));
    }

    let mut sheets = Vec::new();
    let mut truncated = false;
    for (sheet_pos, (sheet_name, target)) in sheet_defs.into_iter().enumerate() {
        let Some(xml) = pkg.read_xml(&target) else {
            continue;
        };
        let (mut sheet, sheet_truncated) =
            parse_sheet(&sheet_name, &xml, &shared, &formats, date1904);
        apply_table_styles(pkg, &target, &xml, &mut sheet);
        if let Some(&(r1, c1, r2, c2)) = print_areas.get(&sheet_pos) {
            sheet.print_row_from = r1;
            sheet.print_col_from = c1;
            sheet.print_row_to = r2;
            sheet.print_col_to = c2;
        }
        truncated |= sheet_truncated;
        sheets.push(sheet);
    }
    if sheets.is_empty() {
        return Err(err(format!(
            "«{name}» está dañado o no es un libro de Excel válido."
        )));
    }
    let mut doc = OfficeDocument::new("xlsx");
    doc.sheets = sheets;
    doc.truncated = truncated;
    Ok(doc)
}

fn read_shared_strings(pkg: &mut Package) -> Vec<String> {
    let mut out = Vec::new();
    let Some(xml) = pkg.read_xml("xl/sharedStrings.xml") else {
        return out;
    };
    let mut current: Option<String> = None;
    let mut in_text = false;
    for ev in Xml::new(&xml) {
        match ev {
            Ev::Start { name: tag, .. } => match tag.as_str() {
                "si" => current = Some(String::new()),
                "t" => in_text = current.is_some(),
                _ => {}
            },
            Ev::Text(text) => {
                if in_text {
                    if let Some(c) = current.as_mut() {
                        if c.chars().count() < 10_000 {
                            c.push_str(&text);
                        }
                    }
                }
            }
            Ev::End { name: tag } => match tag.as_str() {
                "t" => in_text = false,
                "si" => {
                    if let Some(c) = current.take() {
                        out.push(c);
                        if out.len() >= 200_000 {
                            return out;
                        }
                    }
                }
                _ => {}
            },
        }
    }
    out
}

/// Estilo de celda Excel resuelto para lectura e impresión.
#[derive(Default, Clone)]
struct XlsxCellStyle {
    format: String,
    bold: bool,
    italic: bool,
    size_pt: f64,
    color: String,
    fill: String,
    borders: String,
    align: String,
    wrap: bool,
}

/// Estilos Excel: fuentes, rellenos, bordes y cellXfs con
/// alineación. Devuelve un estilo por cada xf.
fn read_xlsx_styles(pkg: &mut Package) -> Vec<XlsxCellStyle> {
    let mut custom: HashMap<u32, String> = HashMap::new();
    let mut fonts: Vec<XlsxCellStyle> = Vec::new();
    let mut fills: Vec<String> = Vec::new();
    let mut borders: Vec<String> = Vec::new();
    let mut xfs: Vec<XlsxCellStyle> = Vec::new();
    let Some(xml) = pkg.read_xml("xl/styles.xml") else {
        return Vec::new();
    };
    let mut section = "";
    let mut font = XlsxCellStyle::default();
    let mut fill = String::new();
    let mut fill_is_pattern = false;
    let mut border = String::new();
    let mut border_side = "";
    for ev in Xml::new(&xml) {
        match ev {
            Ev::Start { name: tag, attrs, empty } => match tag.as_str() {
                "numFmt" => {
                    if let (Some(id), Some(code)) =
                        (attr(&attrs, "numFmtId"), attr(&attrs, "formatCode"))
                    {
                        if let Ok(id) = id.parse::<u32>() {
                            custom.insert(id, code.to_string());
                        }
                    }
                }
                "fonts" => section = "fonts",
                "fills" => section = "fills",
                "borders" => section = "borders",
                "cellXfs" => section = "cellXfs",
                "font" if section == "fonts" => {
                    font = XlsxCellStyle::default();
                    if empty {
                        fonts.push(font.clone());
                    }
                }
                "b" if section == "fonts" => font.bold = true,
                "i" if section == "fonts" => font.italic = true,
                "sz" if section == "fonts" => {
                    font.size_pt = attr(&attrs, "val")
                        .and_then(|v| v.parse().ok())
                        .unwrap_or(0.0);
                }
                "color" if section == "fonts" => {
                    if let Some(rgb) = attr(&attrs, "rgb") {
                        font.color = hex_color(rgb);
                    }
                }
                "fill" if section == "fills" => {
                    fill = String::new();
                    fill_is_pattern = false;
                    if empty {
                        fills.push(String::new());
                    }
                }
                "patternFill" if section == "fills" => {
                    fill_is_pattern = matches!(
                        attr(&attrs, "patternType"),
                        Some("solid") | Some("mediumGray") | Some("lightGray")
                    );
                }
                "fgColor" if section == "fills" && fill_is_pattern => {
                    if let Some(rgb) = attr(&attrs, "rgb") {
                        fill = hex_color(rgb);
                    }
                }
                "border" if section == "borders" => {
                    border = String::new();
                    if empty {
                        borders.push(String::new());
                    }
                }
                "left" | "right" | "top" | "bottom" if section == "borders" => {
                    border_side = match tag.as_str() {
                        "left" => "l",
                        "right" => "r",
                        "top" => "t",
                        _ => "b",
                    };
                    if attr(&attrs, "style").is_some_and(|s| s != "none") {
                        border.push_str(border_side);
                    }
                }
                "xf" if section == "cellXfs" => {
                    let num_id = attr(&attrs, "numFmtId")
                        .and_then(|v| v.parse::<u32>().ok())
                        .unwrap_or(0);
                    let font_id = attr(&attrs, "fontId")
                        .and_then(|v| v.parse::<usize>().ok())
                        .unwrap_or(0);
                    let fill_id = attr(&attrs, "fillId")
                        .and_then(|v| v.parse::<usize>().ok())
                        .unwrap_or(0);
                    let border_id = attr(&attrs, "borderId")
                        .and_then(|v| v.parse::<usize>().ok())
                        .unwrap_or(0);
                    let mut style = fonts.get(font_id).cloned().unwrap_or_default();
                    style.format = custom
                        .get(&num_id)
                        .cloned()
                        .unwrap_or_else(|| builtin_format(num_id).to_string());
                    style.fill = fills.get(fill_id).cloned().unwrap_or_default();
                    style.borders = borders.get(border_id).cloned().unwrap_or_default();
                    xfs.push(style);
                }
                "alignment" if section == "cellXfs" => {
                    if let Some(style) = xfs.last_mut() {
                        style.align = match attr(&attrs, "horizontal") {
                            Some("center") | Some("centerContinuous") => "center",
                            Some("right") => "right",
                            Some("justify") | Some("distributed") => "justify",
                            Some("left") => "left",
                            _ => "",
                        }
                        .to_string();
                        style.wrap = matches!(
                            attr(&attrs, "wrapText"),
                            Some("1") | Some("true")
                        );
                    }
                }
                _ => {}
            },
            Ev::Text(_) => {}
            Ev::End { name: tag } => match tag.as_str() {
                "font" if section == "fonts" => fonts.push(std::mem::take(&mut font)),
                "fill" if section == "fills" => fills.push(std::mem::take(&mut fill)),
                "border" if section == "borders" => {
                    borders.push(std::mem::take(&mut border))
                }
                "fonts" | "fills" | "borders" | "cellXfs" => section = "",
                _ => {}
            },
        }
    }
    xfs
}

/// Áreas de impresión por posición de hoja (definedNames
/// _xlnm.Print_Area con localSheetId). Valor 0-based inclusivo.
fn read_print_areas(workbook: &str) -> HashMap<usize, (i32, i32, i32, i32)> {
    let mut out = HashMap::new();
    let mut current: Option<usize> = None;
    for ev in Xml::new(workbook) {
        match ev {
            Ev::Start { name: tag, attrs, .. } if tag == "definedName" => {
                current = if attr(&attrs, "name") == Some("_xlnm.Print_Area") {
                    attr(&attrs, "localSheetId").and_then(|v| v.parse().ok())
                } else {
                    None
                };
            }
            Ev::Text(text) => {
                if let Some(sheet) = current {
                    // Ej.: Ventas!$A$1:$C$5 o 'Mi hoja'!$A$1:$C$5
                    if let Some(range) = text.rsplit('!').next() {
                        let clean = range.replace('$', "");
                        let mut parts = clean.split(':');
                        if let (Some(a), Some(b)) = (parts.next(), parts.next()) {
                            let (c1, r1) = cell_ref(a);
                            let (c2, r2) = cell_ref(b);
                            out.insert(
                                sheet,
                                (r1 as i32, c1 as i32, r2 as i32, c2 as i32),
                            );
                        }
                    }
                }
            }
            Ev::End { name: tag } if tag == "definedName" => current = None,
            _ => {}
        }
    }
    out
}

/// "B12" -> (col 1, fila 11), 0-based.
fn cell_ref(reference: &str) -> (usize, usize) {
    let col = col_index(reference);
    let row: usize = reference
        .chars()
        .filter(|c| c.is_ascii_digit())
        .collect::<String>()
        .parse()
        .unwrap_or(1);
    (col, row.saturating_sub(1))
}

/// Tamaño de papel Excel (paperSize) en puntos.
fn paper_size_pt(code: u32) -> (f64, f64) {
    match code {
        5 => (612.0, 1008.0),   // Legal
        8 => (841.9, 1190.6),   // A3
        9 => (595.3, 841.9),    // A4
        11 => (419.5, 595.3),   // A5
        17 => (792.0, 1224.0),  // Tabloid
        _ => (612.0, 792.0),    // Carta
    }
}

fn builtin_format(id: u32) -> &'static str {
    match id {
        1 => "0",
        2 => "0.00",
        3 => "#,##0",
        4 => "#,##0.00",
        9 => "0%",
        10 => "0.00%",
        14 => "mm-dd-yy",
        15 => "d-mmm-yy",
        16 => "d-mmm",
        17 => "mmm-yy",
        18 => "h:mm AM/PM",
        19 => "h:mm:ss AM/PM",
        20 => "h:mm",
        21 => "h:mm:ss",
        22 => "m/d/yy h:mm",
        37 => "#,##0 ;(#,##0)",
        38 => "#,##0 ;[Red](#,##0)",
        39 => "#,##0.00;(#,##0.00)",
        40 => "#,##0.00;[Red](#,##0.00)",
        44 => "_($* #,##0.00_);_($* (#,##0.00);_($* \"-\"??_);_(@_)",
        45 => "mm:ss",
        46 => "[h]:mm:ss",
        47 => "mmss.0",
        48 => "##0.0E+0",
        49 => "@",
        _ => "",
    }
}

fn parse_sheet(
    name: &str,
    xml: &str,
    shared: &[String],
    formats: &[XlsxCellStyle],
    date1904: bool,
) -> (OfficeSheet, bool) {
    let mut rows: Vec<OfficeRow> = Vec::new();
    let mut row_heights: Vec<f64> = Vec::new();
    let mut col_widths: Vec<f64> = Vec::new();
    let mut merges: Vec<OfficeMerge> = Vec::new();
    let mut truncated = false;
    let mut cell_count = 0usize;
    let mut landscape = false;
    let (mut page_w, mut page_h) = (612.0, 792.0);
    let mut margin_pt = 36.0;
    let mut gridlines = false;
    let mut default_row_h = 15.0;

    let mut current_row: Option<Vec<OfficeCell>> = None;
    let mut current_height = 0.0f64;
    let mut cell: Option<CellState> = None;
    let mut capture: Option<&'static str> = None; // "v" | "t"

    for ev in Xml::new(xml) {
        match ev {
            Ev::Start { name: tag, attrs, empty } => match tag.as_str() {
                "sheetFormatPr" => {
                    if let Some(v) = attr(&attrs, "defaultRowHeight")
                        .and_then(|v| v.parse::<f64>().ok())
                    {
                        if v > 0.0 {
                            default_row_h = v;
                        }
                    }
                }
                "pageSetup" => {
                    landscape = attr(&attrs, "orientation") == Some("landscape");
                    if let Some(code) = attr(&attrs, "paperSize")
                        .and_then(|v| v.parse::<u32>().ok())
                    {
                        (page_w, page_h) = paper_size_pt(code);
                    }
                }
                "pageMargins" => {
                    // Márgenes en pulgadas.
                    if let Some(v) = attr(&attrs, "left")
                        .and_then(|v| v.parse::<f64>().ok())
                    {
                        margin_pt = (v * 72.0).clamp(0.0, 144.0);
                    }
                }
                "printOptions" => {
                    gridlines = matches!(attr(&attrs, "gridLines"), Some("1") | Some("true"));
                }
                "mergeCell" => {
                    if let Some(reference) = attr(&attrs, "ref") {
                        let mut parts = reference.split(':');
                        if let (Some(a), Some(b)) = (parts.next(), parts.next()) {
                            let (c1, r1) = cell_ref(a);
                            let (c2, r2) = cell_ref(b);
                            if merges.len() < 2000 {
                                merges.push(OfficeMerge {
                                    row: r1 as u32,
                                    col: c1 as u32,
                                    row_span: (r2 + 1).saturating_sub(r1) as u32,
                                    col_span: (c2 + 1).saturating_sub(c1) as u32,
                                });
                            }
                        }
                    }
                }
                "col" => {
                    let min = attr(&attrs, "min").and_then(|v| v.parse::<usize>().ok());
                    let max = attr(&attrs, "max").and_then(|v| v.parse::<usize>().ok());
                    let width = attr(&attrs, "width").and_then(|v| v.parse::<f64>().ok());
                    let hidden = matches!(attr(&attrs, "hidden"), Some("1") | Some("true"));
                    if let (Some(min), Some(max), Some(width)) = (min, max, width) {
                        for col in min..=max.min(MAX_COLS) {
                            if col >= 1 {
                                if col_widths.len() < col {
                                    col_widths.resize(col, 0.0);
                                }
                                col_widths[col - 1] = if hidden { 0.0 } else { width };
                            }
                        }
                    }
                }
                "row" => {
                    // Filas saltadas en el XML = filas vacías reales.
                    let row_num = attr(&attrs, "r")
                        .and_then(|v| v.parse::<usize>().ok())
                        .map(|n| n.saturating_sub(1));
                    if let Some(target) = row_num {
                        while rows.len() < target.min(MAX_ROWS_PER_SHEET) {
                            rows.push(OfficeRow { cells: Vec::new() });
                            row_heights.push(0.0);
                        }
                    }
                    current_height = attr(&attrs, "ht")
                        .and_then(|v| v.parse::<f64>().ok())
                        .unwrap_or(0.0);
                    if matches!(attr(&attrs, "hidden"), Some("1") | Some("true")) {
                        current_height = -1.0;
                    }
                    current_row = Some(Vec::new());
                    if empty {
                        if rows.len() < MAX_ROWS_PER_SHEET {
                            rows.push(OfficeRow { cells: Vec::new() });
                            row_heights.push(current_height);
                        }
                        current_row = None;
                    }
                }
                "c" => {
                    let col = attr(&attrs, "r").map(col_index).unwrap_or(0);
                    cell = Some(CellState {
                        col,
                        kind: attr(&attrs, "t").unwrap_or("").to_string(),
                        style: attr(&attrs, "s")
                            .and_then(|v| v.parse::<usize>().ok()),
                        value: String::new(),
                        inline: String::new(),
                    });
                    if empty {
                        finish_cell(
                            cell.take().unwrap(),
                            &mut current_row,
                            shared,
                            formats,
                            date1904,
                            &mut cell_count,
                            &mut truncated,
                        );
                    }
                }
                "v" => capture = Some("v"),
                "t" => capture = Some("t"),
                _ => {}
            },
            Ev::Text(text) => {
                if let Some(c) = cell.as_mut() {
                    match capture {
                        Some("v") => c.value.push_str(&text),
                        Some("t") => c.inline.push_str(&text),
                        _ => {}
                    }
                }
            }
            Ev::End { name: tag } => match tag.as_str() {
                "v" | "t" => capture = None,
                "c" => {
                    if let Some(c) = cell.take() {
                        finish_cell(
                            c,
                            &mut current_row,
                            shared,
                            formats,
                            date1904,
                            &mut cell_count,
                            &mut truncated,
                        );
                    }
                }
                "row" => {
                    if let Some(r) = current_row.take() {
                        if rows.len() < MAX_ROWS_PER_SHEET {
                            rows.push(OfficeRow { cells: r });
                            row_heights.push(current_height);
                        } else {
                            truncated = true;
                        }
                    }
                }
                _ => {}
            },
        }
        if cell_count > MAX_CELLS_PER_SHEET {
            truncated = true;
            break;
        }
    }
    while rows
        .last()
        .map(|r| r.cells.iter().all(|c| c.text.is_empty()))
        .unwrap_or(false)
    {
        rows.pop();
        row_heights.pop();
    }
    // Combinadas: la celda origen lleva el span para impresión.
    for merge in &merges {
        if let Some(row) = rows.get_mut(merge.row as usize) {
            while row.cells.len() <= merge.col as usize {
                row.cells.push(OfficeCell::simple(String::new(), false));
            }
            row.cells[merge.col as usize].col_span = merge.col_span.max(1);
        }
    }
    if landscape && page_w < page_h {
        std::mem::swap(&mut page_w, &mut page_h);
    }
    let _ = default_row_h;
    (
        OfficeSheet {
            name: name.to_string(),
            rows,
            col_widths,
            truncated,
            row_heights_pt: row_heights,
            merges,
            page_landscape: landscape,
            page_width_pt: page_w,
            page_height_pt: page_h,
            margin_pt,
            print_row_from: -1,
            print_row_to: -1,
            print_col_from: -1,
            print_col_to: -1,
            show_gridlines: gridlines,
        },
        truncated,
    )
}

struct CellState {
    col: usize,
    kind: String,
    style: Option<usize>,
    value: String,
    inline: String,
}

/// "B12" -> 1 (índice 0-based), "AA3" -> 26.
pub(crate) fn col_index(reference: &str) -> usize {
    let mut col = 0usize;
    for c in reference.chars() {
        if c.is_ascii_alphabetic() {
            col = col * 26 + (c.to_ascii_uppercase() as usize - 'A' as usize + 1);
        } else {
            break;
        }
    }
    col.saturating_sub(1)
}

fn finish_cell(
    cell: CellState,
    current_row: &mut Option<Vec<OfficeCell>>,
    shared: &[String],
    formats: &[XlsxCellStyle],
    date1904: bool,
    cell_count: &mut usize,
    truncated: &mut bool,
) {
    let Some(row) = current_row.as_mut() else {
        return;
    };
    if cell.col >= MAX_COLS {
        *truncated = true;
        return;
    }
    while row.len() <= cell.col {
        row.push(OfficeCell::simple(String::new(), false));
    }
    let style = cell
        .style
        .and_then(|s| formats.get(s))
        .cloned()
        .unwrap_or_default();
    let text = format_cell(&cell, shared, &style.format, date1904);
    let mut out = OfficeCell::simple(text.clone(), style.bold);
    out.align = style.align.clone();
    out.fill = style.fill.clone();
    out.borders = style.borders.clone();
    out.size_pt = style.size_pt;
    out.color = style.color.clone();
    out.wrap = style.wrap;
    if !text.is_empty() {
        out.runs = vec![OfficeRun {
            text,
            bold: style.bold,
            italic: style.italic,
            underline: false,
            size_pt: style.size_pt,
            color: style.color.clone(),
        }];
    }
    row[cell.col] = out;
    *cell_count += 1;
}

fn format_cell(
    cell: &CellState,
    shared: &[String],
    format: &str,
    date1904: bool,
) -> String {
    match cell.kind.as_str() {
        "s" => cell
            .value
            .trim()
            .parse::<usize>()
            .ok()
            .and_then(|i| shared.get(i).cloned())
            .unwrap_or_default(),
        "inlineStr" => cell.inline.clone(),
        "str" => cell.value.clone(),
        "b" => {
            if cell.value.trim() == "1" {
                "VERDADERO".to_string()
            } else {
                "FALSO".to_string()
            }
        }
        "e" => cell.value.clone(),
        _ => {
            let raw = cell.value.trim();
            if raw.is_empty() {
                return String::new();
            }
            match raw.parse::<f64>() {
                Ok(n) => format_number(n, format, date1904),
                Err(_) => raw.to_string(),
            }
        }
    }
}

/// Formato básico de número Excel: fecha/hora, porcentaje,
/// moneda y decimales según el código de formato. La fórmula
/// ya trae su valor guardado en `<v>`; aquí solo se presenta.
pub(crate) fn format_number(n: f64, format: &str, date1904: bool) -> String {
    let f = format.to_lowercase();
    // Quitar secciones entre comillas/corchetes para detectar
    // fecha sin confundir la 'm' de moneda o textos literales.
    let clean = strip_format_literals(&f);
    let is_percent = clean.contains('%');
    let is_currency = f.contains('$') || f.contains('€') || f.contains("mxn");
    let has_date = (clean.contains('y') || clean.contains('d'))
        && (clean.contains('m') || clean.contains('/') || clean.contains('-'));
    let has_time = clean.contains('h') || (clean.contains("mm:ss") || clean.contains("m:ss"));
    if has_date || (has_time && !clean.contains('0')) {
        return format_excel_datetime(n, date1904, has_date, has_time);
    }
    if is_percent {
        let decimals = decimals_in(&clean);
        return format!("{:.*}%", decimals, n * 100.0);
    }
    if is_currency {
        let symbol = if f.contains('€') { "€" } else { "$" };
        return format!("{symbol}{}", grouped(n, 2));
    }
    if clean.contains("e+") || clean.contains("e-") {
        return format!("{n:.2e}");
    }
    let decimals = decimals_in(&clean);
    if clean.contains(',') {
        grouped(n, decimals)
    } else {
        trim_number(n, decimals.max(if n.fract() == 0.0 { 0 } else { 10 }))
    }
}

fn strip_format_literals(f: &str) -> String {
    let mut out = String::new();
    let mut chars = f.chars();
    while let Some(c) = chars.next() {
        match c {
            '"' => {
                for c in chars.by_ref() {
                    if c == '"' {
                        break;
                    }
                }
            }
            '[' => {
                for c in chars.by_ref() {
                    if c == ']' {
                        break;
                    }
                }
            }
            '\\' => {
                chars.next();
            }
            ';' => break, // solo la primera sección (positivos)
            _ => out.push(c),
        }
    }
    out
}

fn decimals_in(clean: &str) -> usize {
    match clean.split('.').nth(1) {
        Some(rest) => rest.chars().take_while(|c| *c == '0' || *c == '#').count(),
        None => 0,
    }
}

fn trim_number(n: f64, max_decimals: usize) -> String {
    if !n.is_finite() {
        return String::new();
    }
    let s = format!("{:.*}", max_decimals.min(10), n);
    if s.contains('.') {
        s.trim_end_matches('0').trim_end_matches('.').to_string()
    } else {
        s
    }
}

/// Miles con coma y decimales fijos, como se lee en México.
fn grouped(n: f64, decimals: usize) -> String {
    let negative = n < 0.0;
    let s = format!("{:.*}", decimals, n.abs());
    let (int_part, frac_part) = match s.split_once('.') {
        Some((i, f)) => (i.to_string(), Some(f.to_string())),
        None => (s, None),
    };
    let mut out = String::new();
    for (i, c) in int_part.chars().enumerate() {
        if i > 0 && (int_part.len() - i) % 3 == 0 {
            out.push(',');
        }
        out.push(c);
    }
    if let Some(frac) = frac_part {
        out.push('.');
        out.push_str(&frac);
    }
    if negative {
        format!("-{out}")
    } else {
        out
    }
}

/// Serial de Excel -> fecha/hora legible. Sistema 1900 con su
/// famoso 29 de febrero inexistente, o sistema 1904 de Mac.
fn format_excel_datetime(n: f64, date1904: bool, has_date: bool, has_time: bool) -> String {
    if !n.is_finite() || n < 0.0 {
        return trim_number(n, 4);
    }
    let days = n.floor() as i64;
    let frac = n - days as f64;
    let mut date_part = String::new();
    if has_date {
        // Días desde 1899-12-31; el serial 60 es el 29-feb-1900
        // ficticio de Lotus/Excel: del 61 en adelante se resta 1.
        let base_days = if date1904 {
            days_since_epoch(1904, 1, 1) + days
        } else if days == 60 {
            days_since_epoch(1900, 2, 28)
        } else if days > 60 {
            days_since_epoch(1899, 12, 31) + days - 1
        } else {
            days_since_epoch(1899, 12, 31) + days
        };
        let (y, m, d) = civil_from_days(base_days);
        date_part = format!("{d:02}/{m:02}/{y}");
    }
    let mut time_part = String::new();
    if has_time || (!has_date && frac > 0.0) {
        let total_seconds = (frac * 86_400.0).round() as i64 % 86_400;
        let (h, mi, s) = (
            total_seconds / 3600,
            (total_seconds % 3600) / 60,
            total_seconds % 60,
        );
        time_part = if s == 0 {
            format!("{h:02}:{mi:02}")
        } else {
            format!("{h:02}:{mi:02}:{s:02}")
        };
    }
    match (date_part.is_empty(), time_part.is_empty()) {
        (false, false) => format!("{date_part} {time_part}"),
        (false, true) => date_part,
        (true, false) => time_part,
        (true, true) => trim_number(n, 4),
    }
}

/// Días desde 1970-01-01 (algoritmo civil de H. Hinnant).
fn days_since_epoch(y: i64, m: u32, d: u32) -> i64 {
    let y_adj = if m <= 2 { y - 1 } else { y };
    let era = if y_adj >= 0 { y_adj } else { y_adj - 399 } / 400;
    let yoe = y_adj - era * 400;
    let mp = ((m + 9) % 12) as i64;
    let doy = (153 * mp + 2) / 5 + d as i64 - 1;
    let doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
    era * 146_097 + doe - 719_468
}

fn civil_from_days(z: i64) -> (i64, u32, u32) {
    let z = z + 719_468;
    let era = if z >= 0 { z } else { z - 146_096 } / 146_097;
    let doe = z - era * 146_097;
    let yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365;
    let y = yoe + era * 400;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = (doy - (153 * mp + 2) / 5 + 1) as u32;
    let m = if mp < 10 { mp + 3 } else { mp - 9 } as u32;
    (if m <= 2 { y + 1 } else { y }, m, d)
}


/// Tablas modeladas de Excel (v0.3.41): el estilo de tabla
/// (tableStyleInfo) no vive en styles.xml; sin esto una tabla
/// con estilo se veía plana. Se aplica encabezado, bandas y
/// bordes aproximados al rango, sin pisar estilos directos
/// de celda (relleno/color ya puestos mandan).
fn apply_table_styles(pkg: &mut Package, target: &str, sheet_xml: &str, sheet: &mut OfficeSheet) {
    // ids de tableParts en la hoja -> rels de la hoja -> xl/tables/*
    let mut ids: Vec<String> = Vec::new();
    for ev in Xml::new(sheet_xml) {
        if let Ev::Start { name, attrs, .. } = ev {
            if name == "tablePart" {
                if let Some(id) = attr(&attrs, "id") { ids.push(id.to_string()); }
            }
        }
    }
    if ids.is_empty() { return; }
    let (dir, file) = match target.rsplit_once('/') {
        Some((d, f)) => (d.to_string(), f.to_string()),
        None => (String::new(), target.to_string()),
    };
    let rels = read_rels(pkg, &format!("{dir}/_rels/{file}.rels"), &dir);
    for id in ids {
        let Some(part) = rels.get(&id) else { continue };
        let Some(xml) = pkg.read_xml(part) else { continue };
        let mut reference = String::new();
        let mut style_name = String::new();
        let mut stripes = true;
        let mut header_rows = 1usize;
        for ev in Xml::new(&xml) {
            if let Ev::Start { name, attrs, .. } = ev {
                match name.as_str() {
                    "table" => {
                        reference = attr(&attrs, "ref").unwrap_or("").to_string();
                        header_rows = attr(&attrs, "headerRowCount")
                            .and_then(|v| v.parse().ok()).unwrap_or(1);
                    }
                    "tableStyleInfo" => {
                        style_name = attr(&attrs, "name").unwrap_or("").to_string();
                        stripes = !matches!(attr(&attrs, "showRowStripes"), Some("0") | Some("false"));
                    }
                    _ => {}
                }
            }
        }
        let mut parts = reference.split(':');
        let (Some(a), Some(b)) = (parts.next(), parts.next()) else { continue };
        let (c1, r1) = cell_ref(a);
        let (c2, r2) = cell_ref(b);
        if r2 >= MAX_ROWS_PER_SHEET || c2 >= MAX_COLS { continue; }
        let (accent, tint) = table_palette(&style_name);
        let light = style_name.contains("Light");
        while sheet.rows.len() <= r2 {
            sheet.rows.push(OfficeRow { cells: Vec::new() });
            sheet.row_heights_pt.push(0.0);
        }
        for r in r1..=r2 {
            let row = &mut sheet.rows[r];
            while row.cells.len() <= c2 {
                row.cells.push(OfficeCell::simple(String::new(), false));
            }
            for c in c1..=c2 {
                let cell = &mut row.cells[c];
                let is_header = r < r1 + header_rows;
                if cell.fill.is_empty() {
                    cell.fill = if is_header && !light {
                        accent.to_string()
                    } else if !is_header && stripes && (r - r1) % 2 == 0 {
                        tint.to_string()
                    } else { String::new() };
                }
                if is_header {
                    cell.bold = true;
                    if cell.color.is_empty() {
                        cell.color = if light { accent.to_string() } else { "#FFFFFF".into() };
                    }
                    for run in &mut cell.runs {
                        run.bold = true;
                        if run.color.is_empty() { run.color = cell.color.clone(); }
                    }
                }
                if cell.borders.is_empty() && !light {
                    cell.borders = "lrtb".into();
                } else if cell.borders.is_empty() && is_header {
                    cell.borders = "b".into();
                }
            }
        }
    }
}

/// Acento aproximado del estilo de tabla integrado de Excel
/// por familia de color (el número final manda).
fn table_palette(style_name: &str) -> (&'static str, &'static str) {
    let n: u32 = style_name.chars().rev()
        .take_while(|c| c.is_ascii_digit())
        .collect::<String>().chars().rev().collect::<String>()
        .parse().unwrap_or(9);
    match (n - 1) % 7 {
        0 => ("#404040", "#F2F2F2"),
        1 => ("#4472C4", "#D9E2F3"),
        2 => ("#ED7D31", "#FCE4D6"),
        3 => ("#A5A5A5", "#EDEDED"),
        4 => ("#FFC000", "#FFF2CC"),
        5 => ("#5B9BD5", "#DDEBF7"),
        _ => ("#70AD47", "#E2EFDA"),
    }
}
