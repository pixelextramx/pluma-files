//! PowerPoint (.pptx) sobre la base comun (experimento B).
use super::office_common::*;
use super::*;
use std::collections::HashMap;

// ================= PowerPoint (.pptx) =================

pub(crate) fn read_pptx(pkg: &mut Package, name: &str) -> Result<OfficeDocument, PlumaError> {
    let presentation = pkg.read_xml("ppt/presentation.xml").ok_or_else(|| {
        err(format!(
            "«{name}» está dañado o no es una presentación PowerPoint válida."
        ))
    })?;
    let rels = read_rels(pkg, "ppt/_rels/presentation.xml.rels", "ppt");

    let mut doc = OfficeDocument::new("pptx");
    let mut slide_parts: Vec<String> = Vec::new();
    let mut in_list = false;
    for ev in Xml::new(&presentation) {
        match ev {
            Ev::Start { name: tag, attrs, .. } => match tag.as_str() {
                "sldSz" => {
                    let cx = attr(&attrs, "cx")
                        .and_then(|v| v.parse::<f64>().ok())
                        .unwrap_or(0.0);
                    let cy = attr(&attrs, "cy")
                        .and_then(|v| v.parse::<f64>().ok())
                        .unwrap_or(0.0);
                    if cx > 0.0 && cy > 0.0 {
                        doc.slide_width_pt = cx / 12700.0;
                        doc.slide_height_pt = cy / 12700.0;
                    }
                }
                "sldIdLst" => in_list = true,
                "sldId" if in_list => {
                    if let Some(id) = attr_prefixed(&attrs, "r:id").or_else(|| attr(&attrs, "id")) {
                        if let Some(target) = rels.get(id) {
                            slide_parts.push(target.clone());
                        }
                    }
                }
                _ => {}
            },
            Ev::End { name: tag } if tag == "sldIdLst" => in_list = false,
            _ => {}
        }
    }
    if slide_parts.is_empty() {
        for i in 1..=MAX_SLIDES {
            let part = format!("ppt/slides/slide{i}.xml");
            if pkg.zip.by_name(&part).is_ok() {
                slide_parts.push(part);
            } else {
                break;
            }
        }
    }
    if slide_parts.is_empty() {
        return Err(err(format!(
            "«{name}» está dañado o no es una presentación PowerPoint válida."
        )));
    }

    let mut slides = Vec::new();
    let mut truncated = slide_parts.len() > MAX_SLIDES;
    for (index, part) in slide_parts.iter().take(MAX_SLIDES).enumerate() {
        let Some(xml) = pkg.read_xml(part) else {
            continue;
        };
        let slide_dir = part.rsplit_once('/').map(|(d, _)| d).unwrap_or("ppt/slides");
        let slide_file = part.rsplit('/').next().unwrap_or(part);
        let rels_part = format!("{slide_dir}/_rels/{slide_file}.rels");
        let slide_rels = read_rels(pkg, &rels_part, slide_dir);
        // Diseño de la diapositiva: los marcadores suelen heredar
        // posición/tamaño de ahí y no traer xfrm propio.
        let layout = slide_rels
            .values()
            .find(|t| t.contains("slideLayouts/"))
            .map(|part| parse_layout_placeholders(pkg, part))
            .unwrap_or_default();
        slides.push(parse_slide(
            pkg,
            index as u32 + 1,
            &xml,
            &slide_rels,
            doc.slide_width_pt,
            doc.slide_height_pt,
            &layout,
        ));
    }
    if slides.is_empty() {
        return Err(err(format!(
            "«{name}» está dañado o no es una presentación PowerPoint válida."
        )));
    }
    truncated |= pkg.truncated;
    doc.slides = slides;
    doc.truncated = truncated;
    Ok(doc)
}

/// Forma en curso al parsear una diapositiva.
#[derive(Default)]
struct ShapeState {
    is_title: bool,
    ph_type: String,
    ph_idx: String,
    x: f64,
    y: f64,
    w: f64,
    h: f64,
    fill: String,
    paras: Vec<(String, Vec<OfficeRun>)>, // (alineación, tramos)
    image: Option<OfficeImage>,
}

/// Posiciones de marcadores del diseño (slideLayout), por
/// "tipo|idx" y por "tipo": (x, y, ancho, alto) en puntos.
fn parse_layout_placeholders(
    pkg: &mut Package,
    part: &str,
) -> HashMap<String, (f64, f64, f64, f64)> {
    let mut map = HashMap::new();
    let Some(xml) = pkg.read_xml(part) else {
        return map;
    };
    let mut depth = 0usize;
    let mut ph_type = String::new();
    let mut ph_idx = String::new();
    let (mut x, mut y, mut w, mut h) = (0.0, 0.0, 0.0, 0.0);
    for ev in Xml::new(&xml) {
        match ev {
            Ev::Start { name: tag, attrs, .. } => match tag.as_str() {
                "sp" | "pic" | "graphicFrame" | "cxnSp" => {
                    if depth == 0 {
                        ph_type.clear();
                        ph_idx.clear();
                        x = 0.0;
                        y = 0.0;
                        w = 0.0;
                        h = 0.0;
                    }
                    depth += 1;
                }
                "ph" if depth == 1 => {
                    ph_type = attr(&attrs, "type").unwrap_or("body").to_string();
                    ph_idx = attr(&attrs, "idx").unwrap_or("").to_string();
                }
                "off" if depth == 1 => {
                    x = attr(&attrs, "x")
                        .and_then(|v| v.parse::<f64>().ok())
                        .unwrap_or(0.0)
                        / 12700.0;
                    y = attr(&attrs, "y")
                        .and_then(|v| v.parse::<f64>().ok())
                        .unwrap_or(0.0)
                        / 12700.0;
                }
                "ext" if depth == 1 => {
                    w = attr(&attrs, "cx")
                        .and_then(|v| v.parse::<f64>().ok())
                        .unwrap_or(0.0)
                        / 12700.0;
                    h = attr(&attrs, "cy")
                        .and_then(|v| v.parse::<f64>().ok())
                        .unwrap_or(0.0)
                        / 12700.0;
                }
                _ => {}
            },
            Ev::End { name: tag }
                if matches!(tag.as_str(), "sp" | "pic" | "graphicFrame" | "cxnSp") =>
            {
                depth = depth.saturating_sub(1);
                if depth == 0 && !ph_type.is_empty() && w > 0.0 && h > 0.0 {
                    map.entry(format!("{ph_type}|{ph_idx}"))
                        .or_insert((x, y, w, h));
                    map.entry(ph_type.clone()).or_insert((x, y, w, h));
                }
            }
            _ => {}
        }
    }
    map
}

/// Da geometría visible a formas sin xfrm (heredan del diseño
/// o el archivo no trae posiciones): título arriba, cuerpo
/// debajo e imagen a la derecha. Todo dentro del lienzo.
fn layout_missing_shapes(shapes: &mut [OfficeShape], slide_w: f64, slide_h: f64) {
    let w = if slide_w > 0.0 { slide_w } else { 960.0 };
    let h = if slide_h > 0.0 { slide_h } else { 540.0 };
    let margin = w * 0.06;
    let has_image = shapes.iter().any(|s| s.kind == "image");
    let body_count = shapes
        .iter()
        .filter(|s| s.kind == "text" && !s.is_title)
        .count()
        .max(1) as f64;
    let mut body_i = 0.0f64;
    let mut title_i = 0.0f64;
    let shape_count = shapes.len();
    for s in shapes.iter_mut() {
        if s.width_pt <= 0.0 || s.height_pt <= 0.0 {
            if s.kind == "image" {
                if has_image && body_count >= 1.0 && shape_count > 1 {
                    s.x_pt = w * 0.58;
                    s.y_pt = h * 0.30;
                    s.width_pt = w * 0.36;
                    s.height_pt = h * 0.56;
                } else {
                    s.x_pt = margin;
                    s.y_pt = h * 0.18;
                    s.width_pt = w - margin * 2.0;
                    s.height_pt = h * 0.68;
                }
            } else if s.is_title {
                s.x_pt = margin;
                s.y_pt = h * 0.05 + title_i * h * 0.14;
                s.width_pt = w - margin * 2.0;
                s.height_pt = h * 0.15;
                title_i += 1.0;
            } else {
                let top = h * 0.26;
                let region = h * 0.66;
                s.x_pt = margin;
                s.y_pt = top + region * (body_i / body_count);
                s.width_pt = if has_image {
                    w * 0.46
                } else {
                    w - margin * 2.0
                };
                s.height_pt = region / body_count;
                body_i += 1.0;
            }
        }
        // Nunca fuera del lienzo.
        s.width_pt = s.width_pt.min(w).max(1.0);
        s.height_pt = s.height_pt.min(h).max(1.0);
        s.x_pt = s.x_pt.clamp(0.0, (w - s.width_pt).max(0.0));
        s.y_pt = s.y_pt.clamp(0.0, (h - s.height_pt).max(0.0));
    }
}

fn parse_slide(
    pkg: &mut Package,
    number: u32,
    xml: &str,
    rels: &HashMap<String, String>,
    slide_w: f64,
    slide_h: f64,
    layout: &HashMap<String, (f64, f64, f64, f64)>,
) -> OfficeSlide {
    let mut title = String::new();
    let mut blocks: Vec<OfficeBlock> = Vec::new();
    let mut shapes: Vec<OfficeShape> = Vec::new();
    let mut background = String::new();

    let mut in_bg = false;
    let mut shape: Option<ShapeState> = None;
    let mut shape_depth = 0usize; // sp/pic/graphicFrame anidados en grpSp
    let mut in_para = false;
    let mut para_align = String::new();
    let mut para_runs: Vec<OfficeRun> = Vec::new();
    let mut run_bold = false;
    let mut run_italic = false;
    let mut run_size = 0.0f64;
    let mut run_color = String::new();
    let mut in_run_props = false;
    let mut in_text = false;
    // Relleno sólido en curso: ¿es de fondo, forma o texto?
    let mut in_solid_fill = false;

    for ev in Xml::new(xml) {
        match ev {
            Ev::Start { name: tag, attrs, empty } => match tag.as_str() {
                "bg" => in_bg = true,
                "sp" | "pic" | "graphicFrame" | "cxnSp" => {
                    if shape_depth == 0 {
                        shape = Some(ShapeState::default());
                    }
                    shape_depth += 1;
                }
                "ph" => {
                    if let Some(s) = shape.as_mut() {
                        s.ph_type = attr(&attrs, "type").unwrap_or("body").to_string();
                        s.ph_idx = attr(&attrs, "idx").unwrap_or("").to_string();
                        if matches!(attr(&attrs, "type"), Some("title") | Some("ctrTitle")) {
                            s.is_title = true;
                        }
                    }
                }
                "off" => {
                    if let Some(s) = shape.as_mut() {
                        s.x = attr(&attrs, "x")
                            .and_then(|v| v.parse::<f64>().ok())
                            .unwrap_or(0.0)
                            / 12700.0;
                        s.y = attr(&attrs, "y")
                            .and_then(|v| v.parse::<f64>().ok())
                            .unwrap_or(0.0)
                            / 12700.0;
                    }
                }
                "ext" => {
                    if let Some(s) = shape.as_mut() {
                        s.w = attr(&attrs, "cx")
                            .and_then(|v| v.parse::<f64>().ok())
                            .unwrap_or(0.0)
                            / 12700.0;
                        s.h = attr(&attrs, "cy")
                            .and_then(|v| v.parse::<f64>().ok())
                            .unwrap_or(0.0)
                            / 12700.0;
                    }
                }
                "solidFill" => in_solid_fill = true,
                "srgbClr" if in_solid_fill => {
                    if let Some(v) = attr(&attrs, "val") {
                        let color = hex_color(v);
                        if in_bg {
                            background = color;
                        } else if in_run_props {
                            run_color = color;
                        } else if let Some(s) = shape.as_mut() {
                            if s.fill.is_empty() {
                                s.fill = color;
                            }
                        }
                    }
                }
                "p" => {
                    in_para = true;
                    para_align = String::new();
                    para_runs.clear();
                }
                "pPr" if in_para => {
                    para_align = match attr(&attrs, "algn") {
                        Some("ctr") => "center",
                        Some("r") => "right",
                        Some("just") | Some("dist") => "justify",
                        _ => "left",
                    }
                    .to_string();
                }
                "rPr" | "defRPr" | "endParaRPr" => {
                    // <a:rPr .../> vacío no genera End: no quedarse dentro.
                    in_run_props = !empty;
                    run_bold = attr(&attrs, "b") == Some("1");
                    run_italic = attr(&attrs, "i") == Some("1");
                    run_size = attr(&attrs, "sz")
                        .and_then(|v| v.parse::<f64>().ok())
                        .map(|v| v / 100.0)
                        .unwrap_or(0.0);
                    run_color = String::new();
                }
                "t" => in_text = in_para,
                "blip" => {
                    if let Some(id) = attr(&attrs, "embed") {
                        if let Some(target) = rels.get(id) {
                            if let Some(image) = pkg.read_image(target) {
                                if let Some(s) = shape.as_mut() {
                                    s.image = Some(image.clone());
                                }
                                let mut block = OfficeBlock::new("image", 0);
                                block.image = Some(image);
                                blocks.push(block);
                            }
                        }
                    }
                }
                _ => {}
            },
            Ev::Text(text) => {
                if in_text && !text.is_empty() {
                    para_runs.push(OfficeRun {
                        text,
                        bold: run_bold,
                        italic: run_italic,
                        underline: false,
                        size_pt: run_size,
                        color: run_color.clone(),
                    });
                }
            }
            Ev::End { name: tag } => match tag.as_str() {
                "bg" => in_bg = false,
                "solidFill" => in_solid_fill = false,
                "rPr" | "defRPr" | "endParaRPr" => in_run_props = false,
                "t" => in_text = false,
                "p" => {
                    in_para = false;
                    let plain: String =
                        para_runs.iter().map(|r| r.text.as_str()).collect();
                    if !plain.trim().is_empty() {
                        if let Some(s) = shape.as_mut() {
                            s.paras.push((para_align.clone(), para_runs.clone()));
                        }
                        let is_title = shape.as_ref().map(|s| s.is_title).unwrap_or(false);
                        if is_title && title.is_empty() {
                            title = plain.trim().to_string();
                        } else {
                            let mut block = OfficeBlock::new("paragraph", 0);
                            block.runs = para_runs.clone();
                            block.align = para_align.clone();
                            blocks.push(block);
                        }
                    }
                    para_runs.clear();
                }
                "sp" | "pic" | "graphicFrame" | "cxnSp" => {
                    shape_depth = shape_depth.saturating_sub(1);
                    if shape_depth == 0 {
                        if let Some(mut s) = shape.take() {
                            // Sin xfrm propio: hereda del diseño.
                            if s.w <= 0.0 || s.h <= 0.0 {
                                let inherited = layout
                                    .get(&format!("{}|{}", s.ph_type, s.ph_idx))
                                    .or_else(|| layout.get(&s.ph_type));
                                if let Some(&(lx, ly, lw, lh)) = inherited {
                                    s.x = lx;
                                    s.y = ly;
                                    s.w = lw;
                                    s.h = lh;
                                }
                            }
                            // Una forma por párrafo conserva alineación;
                            // la imagen va como forma propia.
                            if let Some(image) = s.image {
                                shapes.push(OfficeShape {
                                    kind: "image".to_string(),
                                    x_pt: s.x,
                                    y_pt: s.y,
                                    width_pt: s.w,
                                    height_pt: s.h,
                                    runs: Vec::new(),
                                    align: String::new(),
                                    fill: s.fill.clone(),
                                    image: Some(image),
                                    is_title: false,
                                });
                            }
                            let para_count = s.paras.len().max(1) as f64;
                            for (i, (align, runs)) in s.paras.into_iter().enumerate() {
                                // Tamaño por defecto según rol.
                                let runs: Vec<OfficeRun> = runs
                                    .into_iter()
                                    .map(|mut r| {
                                        if r.size_pt == 0.0 {
                                            r.size_pt = if s.is_title { 32.0 } else { 18.0 };
                                        }
                                        if s.is_title {
                                            r.bold = true;
                                        }
                                        r
                                    })
                                    .collect();
                                shapes.push(OfficeShape {
                                    kind: "text".to_string(),
                                    x_pt: s.x,
                                    y_pt: s.y + s.h * (i as f64 / para_count),
                                    width_pt: s.w,
                                    height_pt: s.h / para_count,
                                    runs,
                                    align,
                                    fill: s.fill.clone(),
                                    image: None,
                                    is_title: s.is_title,
                                });
                            }
                        }
                    }
                }
                _ => {}
            },
        }
    }
    layout_missing_shapes(&mut shapes, slide_w, slide_h);
    if title.is_empty() {
        if let Some(first) = blocks.iter().position(|b| b.kind == "paragraph") {
            let block = blocks.remove(first);
            title = block
                .runs
                .iter()
                .map(|r| r.text.as_str())
                .collect::<String>()
                .trim()
                .to_string();
        }
    }
    OfficeSlide {
        number,
        title,
        blocks,
        shapes,
        background,
    }
}

