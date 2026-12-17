//! Word (.docx) sobre la base comun (experimento B).
use super::office_common::*;
use super::*;
use std::collections::HashMap;

// ================= Word (.docx) =================

/// Estilo Word resuelto para maquetación.
#[derive(Default, Clone)]
struct DocxStyle {
    name: String,
    outline: Option<u32>,
    based_on: String,
    size_pt: f64,
    bold: bool,
    italic: bool,
    color: String,
    align: String,
    space_before_pt: f64,
    space_after_pt: f64,
    line_spacing: f64,
}

pub(crate) fn read_docx(pkg: &mut Package, name: &str) -> Result<OfficeDocument, PlumaError> {
    let xml = pkg.read_xml("word/document.xml").ok_or_else(|| {
        err(format!(
            "«{name}» está dañado o no es un documento Word válido."
        ))
    })?;
    let rels = read_rels(pkg, "word/_rels/document.xml.rels", "word");
    let styles = read_docx_styles(pkg);

    let mut doc = OfficeDocument::new("docx");
    let mut blocks: Vec<OfficeBlock> = Vec::new();
    let mut text_chars = 0usize;
    let mut truncated = false;

    let mut depth_tbl = 0usize;
    let mut para: Option<Para> = None;
    let mut table: Option<Vec<OfficeRow>> = None;
    let mut table_widths: Vec<f64> = Vec::new();
    let mut in_tbl_grid = false;
    let mut row: Option<Vec<OfficeCell>> = None;
    let mut cell_paras: Vec<Para> = Vec::new();
    let mut cell_span: u32 = 1;
    let mut cell_fill = String::new();
    let mut in_cell = false;
    let mut in_sect = false;
    let mut last_extent: (f64, f64) = (0.0, 0.0);
    // Geometría de la sección en curso y secciones cerradas.
    // La sectPr describe la sección que termina en ella; un
    // documento puede mezclar hojas verticales y horizontales.
    let mut sect = OfficeSection {
        block_from: 0,
        page_width_pt: 612.0,
        page_height_pt: 792.0,
        margin_top_pt: 72.0,
        margin_right_pt: 72.0,
        margin_bottom_pt: 72.0,
        margin_left_pt: 72.0,
    };
    let mut sections: Vec<OfficeSection> = Vec::new();
    // sectPr dentro de un párrafo: la sección cierra al
    // terminar ese párrafo, no antes.
    let mut pending_sect_close = false;

    for ev in Xml::new(&xml) {
        match ev {
            Ev::Start { name: tag, attrs, empty } => match tag.as_str() {
                "sectPr" => in_sect = true,
                "pgSz" if in_sect => {
                    let mut w = attr(&attrs, "w").map(twips_to_pt).unwrap_or(0.0);
                    let mut h = attr(&attrs, "h").map(twips_to_pt).unwrap_or(0.0);
                    // La orientación manda: algunos generadores
                    // dejan w/h verticales con orient="landscape"
                    // (o al revés) y la hoja salía recortada.
                    match attr(&attrs, "orient") {
                        Some("landscape") if w < h => std::mem::swap(&mut w, &mut h),
                        Some("portrait") if w > h => std::mem::swap(&mut w, &mut h),
                        _ => {}
                    }
                    if w > 100.0 && h > 100.0 {
                        sect.page_width_pt = w;
                        sect.page_height_pt = h;
                    }
                }
                "pgMar" if in_sect => {
                    if let Some(v) = attr(&attrs, "top") {
                        sect.margin_top_pt = twips_to_pt(v).clamp(0.0, 288.0);
                    }
                    if let Some(v) = attr(&attrs, "right") {
                        sect.margin_right_pt = twips_to_pt(v).clamp(0.0, 288.0);
                    }
                    if let Some(v) = attr(&attrs, "bottom") {
                        sect.margin_bottom_pt = twips_to_pt(v).clamp(0.0, 288.0);
                    }
                    if let Some(v) = attr(&attrs, "left") {
                        sect.margin_left_pt = twips_to_pt(v).clamp(0.0, 288.0);
                    }
                }
                "tbl" => {
                    depth_tbl += 1;
                    if depth_tbl == 1 {
                        table = Some(Vec::new());
                        table_widths = Vec::new();
                    }
                }
                "tblGrid" if depth_tbl == 1 => in_tbl_grid = true,
                "gridCol" if in_tbl_grid => {
                    if let Some(w) = attr(&attrs, "w") {
                        table_widths.push(twips_to_pt(w));
                    }
                }
                "tr" if depth_tbl == 1 => row = Some(Vec::new()),
                "tc" if depth_tbl == 1 => {
                    in_cell = true;
                    cell_paras.clear();
                    cell_span = 1;
                    cell_fill = String::new();
                }
                "gridSpan" if in_cell => {
                    cell_span = attr(&attrs, "val")
                        .and_then(|v| v.parse().ok())
                        .unwrap_or(1);
                }
                "shd" if in_cell => {
                    if let Some(fill) = attr(&attrs, "fill") {
                        cell_fill = hex_color(fill);
                    }
                }
                "p" => {
                    para = Some(Para::default());
                    if empty {
                        finish_para(
                            para.take().unwrap(),
                            &styles,
                            in_cell,
                            &mut cell_paras,
                            &mut blocks,
                            &mut text_chars,
                            &mut truncated,
                        );
                    }
                }
                "pStyle" => {
                    if let (Some(p), Some(v)) = (para.as_mut(), attr(&attrs, "val")) {
                        p.style = v.to_string();
                    }
                }
                "jc" => {
                    if let (Some(p), Some(v)) = (para.as_mut(), attr(&attrs, "val")) {
                        p.align = align_word(v);
                    }
                }
                "spacing" => {
                    if let Some(p) = para.as_mut() {
                        if let Some(v) = attr(&attrs, "before") {
                            p.space_before_pt = twips_to_pt(v);
                        }
                        if let Some(v) = attr(&attrs, "after") {
                            p.space_after_pt = twips_to_pt(v);
                        }
                        if let Some(v) = attr(&attrs, "line") {
                            if let Ok(line) = v.parse::<f64>() {
                                // lineRule auto: 240 = sencillo.
                                p.line_spacing = (line / 240.0).clamp(0.8, 3.0);
                            }
                        }
                    }
                }
                "ind" => {
                    if let Some(p) = para.as_mut() {
                        if let Some(v) = attr(&attrs, "left") {
                            p.indent_pt = twips_to_pt(v);
                        }
                        if let Some(v) = attr(&attrs, "firstLine") {
                            p.first_line_indent_pt = twips_to_pt(v);
                        }
                        if let Some(v) = attr(&attrs, "hanging") {
                            p.first_line_indent_pt = -twips_to_pt(v);
                        }
                    }
                }
                "pageBreakBefore" => {
                    if let Some(p) = para.as_mut() {
                        p.page_break_before = true;
                    }
                }
                "outlineLvl" => {
                    if let (Some(p), Some(v)) = (para.as_mut(), attr(&attrs, "val")) {
                        p.outline = v.parse::<u32>().ok().map(|n| n + 1);
                    }
                }
                "numPr" => {
                    if let Some(p) = para.as_mut() {
                        p.list = true;
                    }
                }
                "ilvl" => {
                    if let (Some(p), Some(v)) = (para.as_mut(), attr(&attrs, "val")) {
                        p.list_level = v.parse().unwrap_or(0);
                    }
                }
                "r" => {
                    if let Some(p) = para.as_mut() {
                        p.run = RunState::default();
                    }
                }
                "b" => {
                    if let Some(p) = para.as_mut() {
                        if attr(&attrs, "val") != Some("false")
                            && attr(&attrs, "val") != Some("0")
                        {
                            p.run.bold = true;
                        }
                    }
                }
                "i" => {
                    if let Some(p) = para.as_mut() {
                        if attr(&attrs, "val") != Some("false")
                            && attr(&attrs, "val") != Some("0")
                        {
                            p.run.italic = true;
                        }
                    }
                }
                "u" => {
                    if let Some(p) = para.as_mut() {
                        if attr(&attrs, "val") != Some("none") {
                            p.run.underline = true;
                        }
                    }
                }
                "sz" => {
                    if let (Some(p), Some(v)) = (para.as_mut(), attr(&attrs, "val")) {
                        // Medios puntos.
                        p.run.size_pt = v.parse::<f64>().unwrap_or(0.0) / 2.0;
                    }
                }
                "color" => {
                    if let (Some(p), Some(v)) = (para.as_mut(), attr(&attrs, "val")) {
                        p.run.color = hex_color(v);
                    }
                }
                "t" => {
                    if let Some(p) = para.as_mut() {
                        p.in_text = true;
                    }
                }
                "tab" => push_run_text(&mut para, "\t"),
                "br" => {
                    if attr(&attrs, "type") == Some("page") {
                        if let Some(p) = para.as_mut() {
                            p.page_break_after = true;
                        }
                    } else {
                        push_run_text(&mut para, "\n");
                    }
                }
                "cr" => push_run_text(&mut para, "\n"),
                "lastRenderedPageBreak" => {}
                "extent" => {
                    let cx = attr(&attrs, "cx")
                        .and_then(|v| v.parse::<f64>().ok())
                        .unwrap_or(0.0);
                    let cy = attr(&attrs, "cy")
                        .and_then(|v| v.parse::<f64>().ok())
                        .unwrap_or(0.0);
                    if cx > 0.0 && cy > 0.0 {
                        // EMU: 12700 por punto.
                        last_extent = (cx / 12700.0, cy / 12700.0);
                    }
                }
                "blip" => {
                    if let Some(id) = attr(&attrs, "embed") {
                        if let Some(target) = rels.get(id) {
                            if blocks.len() < MAX_BLOCKS {
                                if let Some(image) = pkg.read_image(target) {
                                    let mut block = OfficeBlock::new("image", 0);
                                    block.image = Some(image);
                                    block.image_width_pt = last_extent.0;
                                    block.image_height_pt = last_extent.1;
                                    blocks.push(block);
                                }
                            } else {
                                truncated = true;
                            }
                        }
                    }
                }
                _ => {}
            },
            Ev::Text(text) => {
                if let Some(p) = para.as_mut() {
                    if p.in_text {
                        text_chars += text.chars().count();
                        p.runs.push(OfficeRun {
                            text,
                            bold: p.run.bold,
                            italic: p.run.italic,
                            underline: p.run.underline,
                            size_pt: p.run.size_pt,
                            color: p.run.color.clone(),
                        });
                    }
                }
            }
            Ev::End { name: tag } => match tag.as_str() {
                "sectPr" => {
                    in_sect = false;
                    if para.is_some() {
                        // Cierra al terminar el párrafo que la trae.
                        pending_sect_close = true;
                    } else {
                        // sectPr final del body: cierra la última.
                        sections.push(sect.clone());
                        sect = OfficeSection {
                            block_from: blocks.len() as u32,
                            ..sect.clone()
                        };
                    }
                }
                "tblGrid" => in_tbl_grid = false,
                "t" => {
                    if let Some(p) = para.as_mut() {
                        p.in_text = false;
                    }
                }
                "p" => {
                    if let Some(p) = para.take() {
                        finish_para(
                            p,
                            &styles,
                            in_cell,
                            &mut cell_paras,
                            &mut blocks,
                            &mut text_chars,
                            &mut truncated,
                        );
                    }
                    if pending_sect_close && !in_cell {
                        pending_sect_close = false;
                        sections.push(sect.clone());
                        if !blocks.is_empty() {
                            blocks.push(OfficeBlock::new("pagebreak", 0));
                        }
                        sect = OfficeSection {
                            block_from: blocks.len() as u32,
                            ..sect.clone()
                        };
                    }
                }
                "tc" if depth_tbl == 1 => {
                    if let Some(r) = row.as_mut() {
                        r.push(build_cell(
                            std::mem::take(&mut cell_paras),
                            &styles,
                            cell_span,
                            std::mem::take(&mut cell_fill),
                        ));
                    }
                    in_cell = false;
                }
                "tr" if depth_tbl == 1 => {
                    if let (Some(t), Some(r)) = (table.as_mut(), row.take()) {
                        if !r.is_empty() {
                            t.push(OfficeRow { cells: r });
                        }
                    }
                }
                "tbl" => {
                    if depth_tbl == 1 {
                        if let Some(rows) = table.take() {
                            if !rows.is_empty() && blocks.len() < MAX_BLOCKS {
                                let mut block = OfficeBlock::new("table", 0);
                                block.rows = rows;
                                block.col_widths_pt = std::mem::take(&mut table_widths);
                                blocks.push(block);
                            }
                        }
                    }
                    depth_tbl = depth_tbl.saturating_sub(1);
                }
                _ => {}
            },
        }
        if text_chars > MAX_TEXT_CHARS {
            truncated = true;
            break;
        }
    }

    if sections.is_empty() || (sect.block_from as usize) < blocks.len() {
        sections.push(sect.clone());
    }
    // Geometría principal = primera sección (compatibilidad).
    if let Some(first) = sections.first() {
        doc.page_width_pt = first.page_width_pt;
        doc.page_height_pt = first.page_height_pt;
        doc.margin_top_pt = first.margin_top_pt;
        doc.margin_right_pt = first.margin_right_pt;
        doc.margin_bottom_pt = first.margin_bottom_pt;
        doc.margin_left_pt = first.margin_left_pt;
    }
    doc.sections = sections;
    doc.blocks = blocks;
    doc.truncated = truncated;
    Ok(doc)
}

#[derive(Default, Clone)]
struct RunState {
    bold: bool,
    italic: bool,
    underline: bool,
    size_pt: f64,
    color: String,
}

#[derive(Default, Clone)]
struct Para {
    style: String,
    outline: Option<u32>,
    list: bool,
    list_level: u32,
    runs: Vec<OfficeRun>,
    run: RunState,
    in_text: bool,
    align: String,
    space_before_pt: f64,
    space_after_pt: f64,
    line_spacing: f64,
    indent_pt: f64,
    first_line_indent_pt: f64,
    page_break_before: bool,
    page_break_after: bool,
}

fn push_run_text(para: &mut Option<Para>, text: &str) {
    if let Some(p) = para.as_mut() {
        p.runs.push(OfficeRun {
            text: text.to_string(),
            bold: p.run.bold,
            italic: p.run.italic,
            underline: p.run.underline,
            size_pt: p.run.size_pt,
            color: p.run.color.clone(),
        });
    }
}

/// Resuelve un estilo siguiendo basedOn (máx. 8 saltos).
fn resolve_style<'a>(
    styles: &'a HashMap<String, DocxStyle>,
    id: &str,
) -> DocxStyle {
    let mut out = DocxStyle::default();
    let mut current = id.to_string();
    for _ in 0..8 {
        let Some(style) = styles.get(&current) else { break };
        if out.name.is_empty() {
            out.name = style.name.clone();
        }
        if out.outline.is_none() {
            out.outline = style.outline;
        }
        if out.size_pt == 0.0 {
            out.size_pt = style.size_pt;
        }
        out.bold |= style.bold;
        out.italic |= style.italic;
        if out.color.is_empty() {
            out.color = style.color.clone();
        }
        if out.align.is_empty() {
            out.align = style.align.clone();
        }
        if out.space_before_pt == 0.0 {
            out.space_before_pt = style.space_before_pt;
        }
        if out.space_after_pt == 0.0 {
            out.space_after_pt = style.space_after_pt;
        }
        if out.line_spacing == 0.0 {
            out.line_spacing = style.line_spacing;
        }
        if style.based_on.is_empty() || style.based_on == current {
            break;
        }
        current = style.based_on.clone();
    }
    out
}

fn merge_runs(runs: Vec<OfficeRun>, style: &DocxStyle) -> Vec<OfficeRun> {
    let mut out: Vec<OfficeRun> = Vec::new();
    for mut run in runs {
        if run.text.is_empty() {
            continue;
        }
        if run.size_pt == 0.0 {
            run.size_pt = style.size_pt;
        }
        if run.color.is_empty() {
            run.color = style.color.clone();
        }
        run.bold |= style.bold;
        run.italic |= style.italic;
        if let Some(last) = out.last_mut() {
            if last.bold == run.bold
                && last.italic == run.italic
                && last.underline == run.underline
                && last.size_pt == run.size_pt
                && last.color == run.color
            {
                last.text.push_str(&run.text);
                continue;
            }
        }
        out.push(run);
    }
    out
}

fn build_cell(
    paras: Vec<Para>,
    styles: &HashMap<String, DocxStyle>,
    col_span: u32,
    fill: String,
) -> OfficeCell {
    let mut runs: Vec<OfficeRun> = Vec::new();
    let mut align = String::new();
    for (i, para) in paras.into_iter().enumerate() {
        let style = resolve_style(styles, &para.style);
        if align.is_empty() {
            align = if para.align.is_empty() {
                style.align.clone()
            } else {
                para.align.clone()
            };
        }
        if i > 0 {
            runs.push(OfficeRun::plain("\n".to_string(), false, false, false));
        }
        runs.extend(merge_runs(para.runs, &style));
    }
    let text: String = runs.iter().map(|r| r.text.as_str()).collect();
    let bold = runs.iter().any(|r| r.bold && !r.text.trim().is_empty());
    let mut cell = OfficeCell::simple(text.trim().to_string(), bold);
    cell.runs = runs;
    cell.align = align;
    cell.fill = fill;
    cell.col_span = col_span.max(1);
    cell.borders = "tblr".to_string();
    cell
}

fn finish_para(
    para: Para,
    styles: &HashMap<String, DocxStyle>,
    in_cell: bool,
    cell_paras: &mut Vec<Para>,
    blocks: &mut Vec<OfficeBlock>,
    text_chars: &mut usize,
    truncated: &mut bool,
) {
    if in_cell {
        cell_paras.push(para);
        return;
    }
    let style = resolve_style(styles, &para.style);
    let runs = merge_runs(para.runs.clone(), &style);
    let plain: String = runs.iter().map(|r| r.text.as_str()).collect();
    if para.page_break_before && !blocks.is_empty() {
        blocks.push(OfficeBlock::new("pagebreak", 0));
    }
    if plain.trim().is_empty() {
        if para.page_break_after && !blocks.is_empty() {
            blocks.push(OfficeBlock::new("pagebreak", 0));
        }
        return;
    }
    if blocks.len() >= MAX_BLOCKS {
        *truncated = true;
        return;
    }
    *text_chars += plain.chars().count();
    let heading = heading_level(&para.style)
        .or_else(|| heading_level(&style.name))
        .or(para.outline)
        .or(style.outline)
        .filter(|n| (1..=6).contains(n));
    let (kind, level) = if let Some(level) = heading {
        ("heading", level)
    } else if para.list {
        ("list", para.list_level.min(5))
    } else {
        ("paragraph", 0)
    };
    let mut block = OfficeBlock::new(kind, level);
    block.runs = runs;
    block.align = if para.align.is_empty() {
        style.align.clone()
    } else {
        para.align.clone()
    };
    block.space_before_pt = if para.space_before_pt != 0.0 {
        para.space_before_pt
    } else {
        style.space_before_pt
    };
    block.space_after_pt = if para.space_after_pt != 0.0 {
        para.space_after_pt
    } else {
        style.space_after_pt
    };
    block.line_spacing = if para.line_spacing != 0.0 {
        para.line_spacing
    } else {
        style.line_spacing
    };
    block.indent_pt = para.indent_pt;
    block.first_line_indent_pt = para.first_line_indent_pt;
    blocks.push(block);
    if para.page_break_after {
        blocks.push(OfficeBlock::new("pagebreak", 0));
    }
}

/// "Heading1", "Heading 2", "Título 3", "Title" -> nivel.
fn heading_level(style: &str) -> Option<u32> {
    let lower = style.to_lowercase();
    let compact: String = lower.chars().filter(|c| !c.is_whitespace()).collect();
    for prefix in ["heading", "título", "titulo", "überschrift"] {
        if let Some(rest) = compact.strip_prefix(prefix) {
            if let Ok(n) = rest.parse::<u32>() {
                return Some(n);
            }
        }
    }
    if compact == "title" || compact == "título" || compact == "titulo" {
        return Some(1);
    }
    None
}

/// Estilos Word con maquetación (tamaño, negrita, color,
/// alineación, espacios) y herencia basedOn.
fn read_docx_styles(pkg: &mut Package) -> HashMap<String, DocxStyle> {
    let mut map = HashMap::new();
    let Some(xml) = pkg.read_xml("word/styles.xml") else {
        return map;
    };
    let mut current: Option<String> = None;
    let mut style = DocxStyle::default();
    for ev in Xml::new(&xml) {
        match ev {
            Ev::Start { name: tag, attrs, .. } => match tag.as_str() {
                "style" => {
                    current = attr(&attrs, "styleId").map(|s| s.to_string());
                    style = DocxStyle::default();
                }
                "name" if current.is_some() => {
                    if let Some(v) = attr(&attrs, "val") {
                        style.name = v.to_string();
                    }
                }
                "basedOn" if current.is_some() => {
                    if let Some(v) = attr(&attrs, "val") {
                        style.based_on = v.to_string();
                    }
                }
                "outlineLvl" if current.is_some() => {
                    style.outline = attr(&attrs, "val")
                        .and_then(|v| v.parse::<u32>().ok())
                        .map(|n| n + 1);
                }
                "jc" if current.is_some() => {
                    if let Some(v) = attr(&attrs, "val") {
                        style.align = align_word(v);
                    }
                }
                "spacing" if current.is_some() => {
                    if let Some(v) = attr(&attrs, "before") {
                        style.space_before_pt = twips_to_pt(v);
                    }
                    if let Some(v) = attr(&attrs, "after") {
                        style.space_after_pt = twips_to_pt(v);
                    }
                    if let Some(v) = attr(&attrs, "line") {
                        if let Ok(line) = v.parse::<f64>() {
                            style.line_spacing = (line / 240.0).clamp(0.8, 3.0);
                        }
                    }
                }
                "sz" if current.is_some() => {
                    if let Some(v) = attr(&attrs, "val") {
                        style.size_pt = v.parse::<f64>().unwrap_or(0.0) / 2.0;
                    }
                }
                "b" if current.is_some() => {
                    if attr(&attrs, "val") != Some("false")
                        && attr(&attrs, "val") != Some("0")
                    {
                        style.bold = true;
                    }
                }
                "i" if current.is_some() => {
                    if attr(&attrs, "val") != Some("false")
                        && attr(&attrs, "val") != Some("0")
                    {
                        style.italic = true;
                    }
                }
                "color" if current.is_some() => {
                    if let Some(v) = attr(&attrs, "val") {
                        style.color = hex_color(v);
                    }
                }
                _ => {}
            },
            Ev::End { name: tag } if tag == "style" => {
                if let Some(id) = current.take() {
                    map.insert(id, std::mem::take(&mut style));
                }
            }
            _ => {}
        }
    }
    map
}

