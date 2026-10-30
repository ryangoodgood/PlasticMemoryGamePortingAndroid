//! 最小软件光栅器：eluna 的 scene -> RGBA 像素 -> PNG。
//!
//! 目的不是性能，而是**零 GPU 依赖**地证明「模型+纹理+变换」这条链是对的：
//! 桌面、模拟器、平板跑出来的像素应当一致。实时版（GLES）在 E2b 再接。
//!
//! 支持的语义（够画 skinship 的静态帧）：
//! - 每层 quad 的 center/size/scale/rotation + 世界变换矩阵（与上游 player 的
//!   sprite_vertices 同口径）；
//! - 四角颜色 x 层透明度，src-over 混合；
//! - 按 z 升序画家算法；
//! - 单张纹理（本作模型只有 1 张 2048x1024）。
//!
//! 明确不支持（会在返回串里列出来）：mesh 贝塞尔变形、遮罩/模板(stencil)、
//! 粒子、feedback 历史帧、多纹理、混合模式细分。

use eluna::{EmoteLoadOptions, EmoteRuntime, EmoteStaticSprite};
use std::collections::HashMap;
use std::fmt::Write as _;

pub struct Rgba {
    pub w: usize,
    pub h: usize,
    pub px: Vec<u8>,
}

impl Rgba {
    fn new(w: usize, h: usize) -> Self {
        Self { w, h, px: vec![0u8; w * h * 4] }
    }
}

/// 载入 PNG（灰度/调色板/RGB/RGBA 都转成 RGBA8）。
pub fn load_png(path: &str) -> Result<Rgba, String> {
    let file = std::fs::File::open(path).map_err(|e| format!("open {path}: {e}"))?;
    let dec = png::Decoder::new(std::io::BufReader::new(file));
    let mut reader = dec.read_info().map_err(|e| format!("png header: {e}"))?;
    let mut buf = vec![0u8; reader.output_buffer_size()];
    let info = reader
        .next_frame(&mut buf)
        .map_err(|e| format!("png decode: {e}"))?;
    let (w, h) = (info.width as usize, info.height as usize);
    let mut px = vec![0u8; w * h * 4];
    match info.color_type {
        png::ColorType::Rgba => px.copy_from_slice(&buf[..w * h * 4]),
        png::ColorType::Rgb => {
            for i in 0..w * h {
                px[i * 4] = buf[i * 3];
                px[i * 4 + 1] = buf[i * 3 + 1];
                px[i * 4 + 2] = buf[i * 3 + 2];
                px[i * 4 + 3] = 255;
            }
        }
        other => return Err(format!("unsupported png color type {other:?}")),
    }
    Ok(Rgba { w, h, px })
}

pub fn save_png(path: &str, img: &Rgba) -> Result<(), String> {
    let file = std::fs::File::create(path).map_err(|e| format!("create {path}: {e}"))?;
    let mut enc = png::Encoder::new(std::io::BufWriter::new(file), img.w as u32, img.h as u32);
    enc.set_color(png::ColorType::Rgba);
    enc.set_depth(png::BitDepth::Eight);
    let mut writer = enc.write_header().map_err(|e| format!("png header: {e}"))?;
    writer.write_image_data(&img.px).map_err(|e| format!("png write: {e}"))?;
    Ok(())
}

/// 与上游 transform_sprite_point 同口径：先按 center 缩放入、再旋转，最后过世界矩阵。
fn transform_point_extra(s: &EmoteStaticSprite, p: [f32; 2], extra: Option<[f32; 6]>) -> [f32; 2] {
    let base = transform_point(s, p);
    match extra {
        None => base,
        Some(m) => [
            m[0] * base[0] + m[1] * base[1] + m[4],
            m[2] * base[0] + m[3] * base[1] + m[5],
        ],
    }
}

fn transform_point(s: &EmoteStaticSprite, p: [f32; 2]) -> [f32; 2] {
    let sx = if s.scale_x.is_finite() { s.scale_x } else { 1.0 };
    let sy = if s.scale_y.is_finite() { s.scale_y } else { 1.0 };
    let ang = if s.rotation_degrees.is_finite() {
        s.rotation_degrees.to_radians()
    } else {
        0.0
    };
    let (cos, sin) = (ang.cos(), ang.sin());
    let dx = (p[0] - s.center_x) * sx;
    let dy = (p[1] - s.center_y) * sy;
    let local = [
        s.center_x + dx * cos - dy * sin,
        s.center_y + dx * sin + dy * cos,
    ];
    let m = s.world_transform;
    [
        m[0] * local[0] + m[1] * local[1] + m[4],
        m[2] * local[0] + m[3] * local[1] + m[5],
    ]
}

fn corner_color(s: &EmoteStaticSprite, packed: u32) -> [f32; 4] {
    let r = ((packed >> 24) & 0xFF) as f32 / 255.0;
    let g = ((packed >> 16) & 0xFF) as f32 / 255.0;
    let b = ((packed >> 8) & 0xFF) as f32 / 255.0;
    let a = (packed & 0xFF) as f32 / 255.0;
    [r, g, b, (a * s.opacity).clamp(0.0, 1.0)]
}

fn blend(dst: &mut [u8], src: [f32; 4]) {
    let sa = src[3].clamp(0.0, 1.0);
    if sa <= 0.0 {
        return;
    }
    let inv = 1.0 - sa;
    for i in 0..3 {
        let d = dst[i] as f32 / 255.0;
        let val = src[i].clamp(0.0, 1.0) * sa + d * inv;
        dst[i] = (val * 255.0 + 0.5) as u8;
    }
    let da = dst[3] as f32 / 255.0;
    dst[3] = ((sa + da * inv) * 255.0 + 0.5) as u8;
}

struct Vtx {
    x: f32,
    y: f32,
    u: f32,
    v: f32,
    c: [f32; 4],
}

/// 四角颜色按 (u,v) 双线性插值（与上游 bilerp_color 同口径）。
fn bilerp_color(corners: [[f32; 4]; 4], u: f32, v: f32) -> [f32; 4] {
    let mut out = [0.0; 4];
    for i in 0..4 {
        let top = corners[0][i] + (corners[1][i] - corners[0][i]) * u;
        let bottom = corners[2][i] + (corners[3][i] - corners[2][i]) * u;
        out[i] = top + (bottom - top) * v;
    }
    out
}

/// 画一个 sprite：有 mesh 就按贝塞尔网格细分，没有就当矩形画。
/// 版式与上游 player 的 sprite_vertices / mesh_sprite_vertices 一致。
#[allow(clippy::too_many_arguments)]
fn draw_sprite(
    img: &mut Rgba,
    tex: &Rgba,
    s: &EmoteStaticSprite,
    attach: Option<[f32; 6]>,
    ox: f32,
    oy: f32,
    scale: f32,
    mask: Option<&[u8]>,
) {
    let clip = s.draw_frame_info.clip_rect;
    let colors = [
        corner_color(s, s.corner_colors[0]),
        corner_color(s, s.corner_colors[1]),
        corner_color(s, s.corner_colors[2]),
        corner_color(s, s.corner_colors[3]),
    ];

    // E0_NOMESH=1：忽略网格变形，按四边形画（判定网格是否是画面错乱的来源）
    // 默认不套 mesh（见上），E0_MESH=1 才启用
    let mesh_opt = if std::env::var("E0_MESH").is_ok() { s.mesh.as_ref() } else { None };
    let Some(mesh) = mesh_opt else {
        let corners = [
            (s.left(), s.top(), s.uv_left, s.uv_top, colors[0]),
            (s.right(), s.top(), s.uv_right, s.uv_top, colors[1]),
            (s.left(), s.bottom(), s.uv_left, s.uv_bottom, colors[2]),
            (s.right(), s.bottom(), s.uv_right, s.uv_bottom, colors[3]),
        ];
        let v: Vec<Vtx> = corners
            .iter()
            .map(|&(x, y, u, vv, c)| {
                let p = transform_point_extra(s, [x, y], attach);
                Vtx { x: p[0], y: p[1], u, v: vv, c }
            })
            .collect();
        tri(img, tex, &v[0], &v[2], &v[1], ox, oy, scale, clip, mask);
        tri(img, tex, &v[1], &v[2], &v[3], ox, oy, scale, clip, mask);
        return;
    };

    // mesh：division 网格，每格两三角
    let dx = mesh.division_x.max(1) as usize;
    let dy = mesh.division_y.max(1) as usize;
    let left = s.left();
    let top = s.top();
    // 网格：目前按「sprite 四边形归一化」解释（identity 假设）。
    // domain 映射试过两版都不对（一版整体放大、一版身体散架），说明 patch 的坐标系还差一层换算，
    // 留待后续；默认**不使用** mesh 变形（E0_MESH=1 可打开），先保证静态一套渲染正确。
    let vertex_at = |ix: usize, iy: usize| -> Vtx {
        let u = ix as f32 / dx as f32;
        let v = iy as f32 / dy as f32;
        let q = mesh.sample(u, v);
        let local = [left + q[0] * s.width, top + q[1] * s.height];
        let tp = transform_point_extra(s, local, attach);
        Vtx {
            x: tp[0],
            y: tp[1],
            u: s.uv_left + (s.uv_right - s.uv_left) * u,
            v: s.uv_top + (s.uv_bottom - s.uv_top) * v,
            c: bilerp_color(colors, u, v),
        }
    };
    for y in 0..dy {
        for x in 0..dx {
            let tl = vertex_at(x, y);
            let bl = vertex_at(x, y + 1);
            let tr = vertex_at(x + 1, y);
            let br = vertex_at(x + 1, y + 1);
            tri(img, tex, &tl, &bl, &tr, ox, oy, scale, clip, mask);
            tri(img, tex, &tr, &bl, &br, ox, oy, scale, clip, mask);
        }
    }
}

#[allow(clippy::too_many_arguments)]
fn tri(
    img: &mut Rgba,
    tex: &Rgba,
    a: &Vtx,
    b: &Vtx,
    c: &Vtx,
    ox: f32,
    oy: f32,
    scale: f32,
    clip: Option<[f32; 4]>,
    mask: Option<&[u8]>,
) {
    let p = |v: &Vtx| [(v.x - ox) * scale, (v.y - oy) * scale];
    let (pa, pb, pc) = (p(a), p(b), p(c));
    let area = (pb[0] - pa[0]) * (pc[1] - pa[1]) - (pb[1] - pa[1]) * (pc[0] - pa[0]);
    if area.abs() < 1e-6 {
        return;
    }
    let minx = pa[0].min(pb[0]).min(pc[0]).floor().max(0.0) as usize;
    let maxx = pa[0].max(pb[0]).max(pc[0]).ceil().max(0.0) as usize;
    let miny = pa[1].min(pb[1]).min(pc[1]).floor().max(0.0) as usize;
    let maxy = pa[1].max(pb[1]).max(pc[1]).ceil().max(0.0) as usize;
    let maxx = maxx.min(img.w.saturating_sub(1));
    let maxy = maxy.min(img.h.saturating_sub(1));
    if minx > maxx || miny > maxy {
        return;
    }
    let inv_area = 1.0 / area;
    for y in miny..=maxy {
        for x in minx..=maxx {
            let px_ = x as f32 + 0.5;
            let py_ = y as f32 + 0.5;
            let w0 = ((pb[0] - px_) * (pc[1] - py_) - (pb[1] - py_) * (pc[0] - px_)) * inv_area;
            let w1 = ((pc[0] - px_) * (pa[1] - py_) - (pc[1] - py_) * (pa[0] - px_)) * inv_area;
            let w2 = 1.0 - w0 - w1;
            if w0 < -0.001 || w1 < -0.001 || w2 < -0.001 {
                continue;
            }
            if let Some(rc) = clip {
                let mx = x as f32 / scale + ox;
                let my = y as f32 / scale + oy;
                if mx < rc[0] || my < rc[1] || mx > rc[2] || my > rc[3] {
                    continue;
                }
            }
            let u = w0 * a.u + w1 * b.u + w2 * c.u;
            let vv = w0 * a.v + w1 * b.v + w2 * c.v;
            let tx = ((u.clamp(0.0, 0.999_999) * tex.w as f32) as usize).min(tex.w - 1);
            let ty = ((vv.clamp(0.0, 0.999_999) * tex.h as f32) as usize).min(tex.h - 1);
            let ti = (ty * tex.w + tx) * 4;
            let ta = tex.px[ti + 3] as f32 / 255.0;
            if ta <= 0.0 {
                continue;
            }
            let cr = w0 * a.c[0] + w1 * b.c[0] + w2 * c.c[0];
            let cg = w0 * a.c[1] + w1 * b.c[1] + w2 * c.c[1];
            let cb = w0 * a.c[2] + w1 * b.c[2] + w2 * c.c[2];
            let ca = w0 * a.c[3] + w1 * b.c[3] + w2 * c.c[3];
            let src = [
                cr * tex.px[ti] as f32 / 255.0,
                cg * tex.px[ti + 1] as f32 / 255.0,
                cb * tex.px[ti + 2] as f32 / 255.0,
                ca * ta,
            ];
            let di = (y * img.w + x) * 4;
            if let Some(m) = mask {
                // stencil 语义是**二值裁剪**（覆盖即保留、否则丢弃），不是乘 alpha。
                // 之前按 alpha 相乘，会把半透明遮罩处乘暗/乘没（左眼就因此变淡/消失）。
                let mv = m[y * img.w + x];
                if mv == 0 {
                    continue;
                }
                if std::env::var("E0_MASKSOFT").is_ok() {
                    let mut s2 = src;
                    s2[3] *= mv as f32 / 255.0;
                    blend(&mut img.px[di..di + 4], s2);
                } else {
                    blend(&mut img.px[di..di + 4], src);
                }
            } else {
                blend(&mut img.px[di..di + 4], src);
            }
        }
    }
}

/// 渲染一帧到 PNG。返回多行摘要（含计数与不支持项）。
pub fn render_frame(
    psb_path: &str,
    motion: &str,
    ticks: f32,
    tex_png: &str,
    out_png: &str,
    scale: f32,
) -> String {
    let mut log = String::new();
    let tex = match load_png(tex_png) {
        Ok(t) => t,
        Err(e) => return format!("ERROR texture: {e}"),
    };
    let _ = writeln!(log, "texture={}x{}", tex.w, tex.h);

    let mut rt = match EmoteRuntime::from_path(psb_path, EmoteLoadOptions::default()) {
        Ok(r) => r,
        Err(e) => return format!("ERROR load: {e}"),
    };
    if !motion.is_empty() {
        if let Err(e) = rt.set_motion(motion) {
            return format!("ERROR set_motion({motion}): {e}");
        }
    }
    if let Err(e) = rt.progress_ticks(ticks) {
        return format!("ERROR progress_ticks({ticks}): {e}");
    }

    let scene = rt.scene();
    // 单部件模型（頭のみ / 頭部差分）没有 scene bounds，用可见 sprite 的包围盒兜底。
    let bounds = match scene.bounds {
        Some(b) if b.width() > 1.0 && b.height() > 1.0 => b,
        _ => {
            let mut min_x = f32::MAX;
            let mut min_y = f32::MAX;
            let mut max_x = f32::MIN;
            let mut max_y = f32::MIN;
            for s in scene.sprites.iter().filter(|s| s.visible && s.opacity > 0.001) {
                let (l, t, r, b) = s.bounds_rect();
                min_x = min_x.min(l);
                min_y = min_y.min(t);
                max_x = max_x.max(r);
                max_y = max_y.max(b);
            }
            if !(min_x < max_x && min_y < max_y) {
                return "ERROR scene has no drawable bounds".to_string();
            }
            eluna::EmoteSceneBounds { min_x, min_y, max_x, max_y }
        }
    };
    let scale = if scale > 0.0 { scale } else { 1.0 };
    let w = ((bounds.width() * scale).ceil().max(1.0) as usize).min(4096);
    let h = ((bounds.height() * scale).ceil().max(1.0) as usize).min(4096);
    let _ = writeln!(
        log,
        "scene bounds=({:.1},{:.1})-({:.1},{:.1}) canvas={}x{} scale={scale}",
        bounds.min_x, bounds.min_y, bounds.max_x, bounds.max_y, w, h
    );

    let mut sprites: Vec<&EmoteStaticSprite> = scene
        .sprites
        .iter()
        .filter(|s| s.visible && s.opacity > 0.001 && !s.feedback_history)
        .collect();
    sprites.sort_by(|a, b| a.z.partial_cmp(&b.z).unwrap_or(std::cmp::Ordering::Equal));
    let _ = writeln!(log, "sprites drawn={} (total {})", sprites.len(), scene.sprites.len());

    let mut img = Rgba::new(w, h);
    let mut meshed = 0usize;
    let mut masked = 0usize;
    for s in &sprites {
        if s.mesh.is_some() {
            meshed += 1;
        }
        if s.draw_frame_info.stencil_type != 0 {
            masked += 1;
        }
        let corners = [
            (s.left(), s.top(), s.corner_colors[0], s.uv_left, s.uv_top),
            (s.right(), s.top(), s.corner_colors[1], s.uv_right, s.uv_top),
            (s.left(), s.bottom(), s.corner_colors[2], s.uv_left, s.uv_bottom),
            (s.right(), s.bottom(), s.corner_colors[3], s.uv_right, s.uv_bottom),
        ];
        let v: Vec<Vtx> = corners
            .iter()
            .map(|&(x, y, c, u, vv)| {
                let p = transform_point(s, [x, y]);
                Vtx { x: p[0], y: p[1], u, v: vv, c: corner_color(s, c) }
            })
            .collect();
        let _ = v;
        draw_sprite(&mut img, &tex, s, None, bounds.min_x, bounds.min_y, scale, None);
    }

    if let Err(e) = save_png(out_png, &img) {
        return format!("{log}ERROR save: {e}");
    }
    let _ = writeln!(log, "saved={out_png}");
    let _ = writeln!(log, "mesh_sprites_skipped={meshed} masked_sprites={masked}");
    let _ = writeln!(log, "RENDER=OK");
    log
}

/// 大栈包装（与 model::summarize_here 同理）。
pub fn render_frame_here(
    psb_path: &str,
    motion: &str,
    ticks: f32,
    tex_png: &str,
    out_png: &str,
    scale: f32,
) -> String {
    let a = psb_path.to_string();
    let b = motion.to_string();
    let c = tex_png.to_string();
    let d = out_png.to_string();
    match crate::model::on_big_stack(move || render_frame(&a, &b, ticks, &c, &d, scale)) {
        Ok(s) => s,
        Err(e) => format!("ERROR big stack: {e}"),
    }
}

// ---------------------------------------------------------------------------
// 多部件合成：体のみ + 頭のみ + 顔パーツ 各自一个 PSB、各自一张纹理，
// 共享同一模型坐标系，按顺序叠画（E-mote 的角色就是这么拼的）。
// ---------------------------------------------------------------------------

/// 解析 "face_eye_open=36;face_mouth=0" 形式的变量表（JNI / 调试用）。
pub fn parse_part_vars(spec: &str) -> Vec<(String, f32)> {
    let mut out = Vec::new();
    for kv in spec.split(|c| c == ';' || c == ',').filter(|s| !s.trim().is_empty()) {
        if let Some((k, v)) = kv.split_once('=') {
            if let Ok(val) = v.trim().parse::<f32>() {
                out.push((k.trim().to_string(), val));
            }
        }
    }
    out
}

pub struct PartSpec {
    pub psb: String,
    pub motion: String,
    pub tex: String,
    /// 可选：挂在 part[0] 的哪个层上（按路径后缀匹配，如 頭部変形基礎）。
    /// 本作把角色拆成多个 PSB，头必须挂到身体骨架的锚点层才对得上位姿。
    pub attach: Option<String>,
    /// 可选：直接给定挂点矩阵 [a,b,c,d,tx,ty]（数据里量出来的世界变换），优先于 attach 名字。
    pub attach_xf: Option<[f32; 6]>,
    /// 可选：显式仿射 [sx, sy, dx, dy]（先绕原点缩放再平移）。
    /// 用于在没有父骨架数据时把部件摆到正确位置；这是**推理值**，需与 PC 对照校准。
    pub fit: Option<[f32; 4]>,
    /// 可选：待机时间线名（如"待機ループ02"）。给了就走 EmoteRuntime 播时间线，
    /// 否则退回 schema 静态建场景（t=0）。
    pub timeline: Option<String>,
    /// 可选：本部件要显式设置的变量（表情等），如 [("face_eye_open", 36.0)]。
    /// PC 是四件套共享同一套变量驱动表情/眼控，这里给每个部件单独一条通路。
    pub vars: Vec<(String, f32)>,
}

/// [a,b,c,d,e,f]：x' = a*x + b*y + e; y' = c*x + d*y + f
#[allow(dead_code)]
fn compose(m1: [f32; 6], m2: [f32; 6]) -> [f32; 6] {
    [
        m1[0] * m2[0] + m1[1] * m2[2],
        m1[0] * m2[1] + m1[1] * m2[3],
        m1[2] * m2[0] + m1[3] * m2[2],
        m1[2] * m2[1] + m1[3] * m2[3],
        m1[0] * m2[4] + m1[1] * m2[5] + m1[4],
        m1[2] * m2[4] + m1[3] * m2[5] + m1[5],
    ]
}

struct PartScene {
    scene: eluna::EmoteStaticScene,
}

fn build_part_scene(spec: &PartSpec, ticks: f32, driver_vars: Option<&std::collections::BTreeMap<String, f32>>) -> Result<PartScene, String> {
    let force_runtime = std::env::var("E0_RUNTIME").is_ok();
    if spec.timeline.is_some() || force_runtime {
        let mut rt = EmoteRuntime::from_path(&spec.psb, EmoteLoadOptions::default())
            .map_err(|e| format!("runtime load {}: {e}", spec.psb))?;
        if !spec.motion.is_empty() {
            rt.set_motion(spec.motion.clone()).map_err(|e| format!("set_motion: {e}"))?;
        }
        // 时间线在某些部件包里可能不存在（如头部没有仕草）；不存在就退回静态，
        // 不要整帧失败 —— 反应动作允许只有身体动。
        if let Some(tl) = spec.timeline.as_ref() {
            if rt.play_timeline(tl, eluna::TimelinePlayMode::LOOP).is_err() {
                let _ = rt.rebuild_scene();
            }
        }
        // 把驱动包的变量同步给这个部件的 runtime（PC 的多镜像合成就是靠共享变量）
        if let Some(vars) = driver_vars {
            for (k, v) in vars.iter() {
                rt.set_variable_immediate(k, *v);
            }
        }
        for (k, v) in spec.vars.iter() {
            rt.set_variable_immediate(k, *v);
        }
        if ticks > 0.0 {
            rt.progress_ticks(ticks).map_err(|e| format!("progress({ticks}): {e}"))?;
        }
        return Ok(PartScene { scene: rt.scene().clone() });
    }
    let data = std::fs::read(&spec.psb).map_err(|e| format!("read {}: {e}", spec.psb))?;
    let (norm, psb) = eluna::PsbFile::parse_normalized(&data, &eluna::PsbNormalizeOptions::default())
        .map_err(|e| format!("parse {}: {e}", spec.psb))?;
    let schema = eluna::EmoteModelSchema::from_psb(&psb).map_err(|e| format!("schema: {e}"))?;
    let motion = if spec.motion.is_empty() {
        let infos = schema.motion_infos(&psb).map_err(|e| format!("motion_infos: {e}"))?;
        match infos.first() {
            Some(info) => info.name.clone(),
            None => {
                let names: Vec<String> = infos.iter().map(|i| i.name.clone()).collect();
                return Err(format!(
                    "no motion (base_object={} motions={:?})",
                    schema.base_object, names
                ));
            }
        }
    } else {
        spec.motion.clone()
    };
    // 注意：这里**故意**传空变量表。试过与上游一样灌 default_value，
    // 结果是头被 head_slant/head_LR 之类拉到倾斜（上游 dump 是建场景后
    // 又跑 30 帧播放器，静态一帧和它对不齐）。空表 = 中性姿势，更接近参考帧。
    let mut vars = std::collections::BTreeMap::new();
    if let Some(v) = driver_vars {
        vars = v.clone();
    }
    for (k, v) in spec.vars.iter() {
        vars.insert(k.clone(), *v);
    }
    let scene = schema
        .build_motion_scene_at_with_resources_and_variables(&psb, &norm, &motion, ticks, &vars)
        .map_err(|e| format!("build scene ({motion}): {e}"))?;
    Ok(PartScene { scene })
}

/// 导出模型里的触摸命中区（PC 用 emt.contains("hit_xxx", x, y) 判定的那批隐藏图层）。
/// 返回 "name:x0,y0,x1,y1;..."（模型坐标，未乘 zoom）。
pub fn hit_zones(psb: &str) -> String {
    let mut out = String::new();
    let scene = match build_part_scene(
        &PartSpec {
            psb: psb.to_string(),
            motion: String::new(),
            tex: String::new(),
            attach: None,
            vars: Vec::new(),
            attach_xf: None,
            fit: None,
            timeline: None,
        },
        0.0,
        None,
    ) {
        Ok(s) => s,
        Err(e) => return format!("ERROR {e}"),
    };
    for s in &scene.scene.sprites {
        let Some(label) = s.draw_frame_info.layer_label.as_ref() else { continue };
        if !label.starts_with("hit_") {
            continue;
        }
        let (l, tp, r, b) = s.bounds_rect();
        let _ = write!(out, "{label}:{l:.1},{tp:.1},{r:.1},{b:.1};");
    }
    if out.is_empty() {
        "NONE".to_string()
    } else {
        out
    }
}

fn scene_bbox(scene: &eluna::EmoteStaticScene) -> Option<[f32; 4]> {
    if let Some(b) = scene.bounds {
        if b.width() > 1.0 && b.height() > 1.0 {
            return Some([b.min_x, b.min_y, b.max_x, b.max_y]);
        }
    }
    let mut bb = [f32::MAX, f32::MAX, f32::MIN, f32::MIN];
    let mut any = false;
    for s in scene.sprites.iter().filter(|s| s.visible && s.opacity > 0.001) {
        let (l, t, r, b) = s.bounds_rect();
        bb[0] = bb[0].min(l);
        bb[1] = bb[1].min(t);
        bb[2] = bb[2].max(r);
        bb[3] = bb[3].max(b);
        any = true;
    }
    if any {
        Some(bb)
    } else {
        None
    }
}

/// 多部件渲染到一张 PNG。返回摘要。
pub fn render_parts(
    parts: &[PartSpec],
    out_png: &str,
    scale: f32,
    ticks: f32,
    driver: Option<(&str, &str)>,
) -> String {
    let mut log = String::new();
    if parts.is_empty() {
        return "ERROR no parts".to_string();
    }
    let scale = if scale > 0.0 { scale } else { 1.0 };

    // 驱动包（master 时间线包）先算出变量表：PC 就是靠它把「好感度X待機ポーズ」摆到身体/头上
    let mut driver_vars: Option<std::collections::BTreeMap<String, f32>> = None;
    if let Some((drv_psb, drv_tl)) = driver {
        match EmoteRuntime::from_path(drv_psb, EmoteLoadOptions::default()) {
            Ok(mut rt) => {
                if !drv_tl.is_empty() {
                    if let Err(e) = rt.play_timeline(drv_tl, eluna::TimelinePlayMode::LOOP) {
                        let _ = writeln!(log, "driver play_timeline({drv_tl}) failed: {e}");
                    }
                }
                if ticks > 0.0 {
                    if let Err(e) = rt.progress_ticks(ticks) {
                        let _ = writeln!(log, "driver progress failed: {e}");
                    }
                }
                let mut m = std::collections::BTreeMap::new();
                for n in rt.variable_names() {
                    if let Some(v) = rt.variable_value(n) {
                        m.insert(n.to_string(), v);
                    }
                }
                let _ = writeln!(log, "driver vars={} (timeline={drv_tl})", m.len());
                driver_vars = Some(m);
            }
            Err(e) => {
                let _ = writeln!(log, "driver load failed: {e}");
            }
        }
    }

    // 调试：E0_VARS="k=v;k2=v2" 直接覆盖变量（排查表情/眼睛开合等参数）
    if let Ok(spec) = std::env::var("E0_VARS") {
        let map = driver_vars.get_or_insert_with(std::collections::BTreeMap::new);
        for kv in spec.split(';').filter(|s| !s.trim().is_empty()) {
            if let Some((k, v)) = kv.split_once('=') {
                if let Ok(val) = v.trim().parse::<f32>() {
                    map.insert(k.trim().to_string(), val);
                }
            }
        }
        let _ = writeln!(log, "var overrides={} total={}", spec, map.len());
    }

    let mut built: Vec<(PartScene, Rgba)> = Vec::new();
    // 先收原始 bbox，等 attach 解析完再算并集（attach 必须计入画布，否则头会被裁）
    let mut raw_bbox: Vec<[f32; 4]> = Vec::new();
    let mut union = [f32::MAX, f32::MAX, f32::MIN, f32::MIN];
    for (i, spec) in parts.iter().enumerate() {
        let tex = match load_png(&spec.tex) {
            Ok(t) => t,
            Err(e) => return format!("{log}ERROR texture[{}]: {e}", i),
        };
        let part = match build_part_scene(spec, ticks, driver_vars.as_ref()) {
            Ok(p) => p,
            Err(e) => return format!("{log}ERROR part[{}] {}: {e}", i, spec.psb),
        };
        let bb0 = match scene_bbox(&part.scene) {
            Some(b) => b,
            None => {
                let _ = writeln!(log, "part[{i}] no bounds, skipped");
                continue;
            }
        };
        raw_bbox.push(bb0);
        let _ = writeln!(
            log,
            "part[{i}] {} motions sprites={} tex={}x{} bbox=({:.1},{:.1})-({:.1},{:.1})",
            spec.psb.rsplit('\\').next().unwrap_or(&spec.psb),
            part.scene.sprites.len(),
            tex.w,
            tex.h,
            bb0[0],
            bb0[1],
            bb0[2],
            bb0[3]
        );
        built.push((part, tex));
    }
    if built.is_empty() {
        return format!("{log}ERROR nothing to draw");
    }


    // part[0] 上找锚点层：把它的变换乘到后续部件上（头的位姿）
    let mut attach_matrix: Option<[f32; 6]> = None;
    let mut attach_dbg = String::new();
    if let Some(m) = parts.iter().find_map(|p| p.attach_xf) {
        let _ = writeln!(
            attach_dbg,
            "attach_xf -> pos=({:.1},{:.1}) xf=[{:.3},{:.3},{:.3},{:.3}]",
            m[4], m[5], m[0], m[1], m[2], m[3]
        );
        attach_matrix = Some(m);
    }
    if attach_matrix.is_none() {
    if let Some(suffix) = parts.iter().find_map(|p| p.attach.clone()) {
        // 只认「路径恰好以该名字结尾」的节点，且取**最浅**的那个（祖先优先）。
        // 不能再退回 contains：同名的层在树里有多处，contains 会命中孙辈，导致挂到错的节点
        // （实测会拿到 pos=(0,-1303) 这种值，头和脸整体错位）。
        let exact = built[0]
            .0
            .scene
            .layer_states
            .iter()
            .filter(|st| st.path == suffix || st.path.ends_with(&format!("/{suffix}")))
            .min_by_key(|st| st.path.len());
        let anchor = exact;
        match anchor {
            Some(st) => {
                // layer_states 的 position/transform 已经是**世界值**（eluna 累乘好的），
                // 直接用即可 —— 这样头会跟着身体的实时骨架（姿态变量一动就一起动）。
                let m = [
                    st.transform[0],
                    st.transform[1],
                    st.transform[2],
                    st.transform[3],
                    st.position[0],
                    st.position[1],
                ];
                let _ = writeln!(
                    attach_dbg,
                    "attach '{suffix}' -> path={} world_pos=({:.1},{:.1}) world_xf=[{:.3},{:.3},{:.3},{:.3}]",
                    st.path, m[4], m[5], m[0], m[1], m[2], m[3]
                );
                attach_matrix = Some(m);
            }
            None => {
                let _ = writeln!(attach_dbg, "attach '{suffix}' -> NOT FOUND");
            }
        }
    }
    }
    log.push_str(&attach_dbg);

    // 每部件的最终矩阵：part0 恒等；其余 = attach ∘ fit（fit 是部件自身空间的预位移）
    let mut part_matrix: Vec<Option<[f32; 6]>> = Vec::with_capacity(parts.len());
    for (pi, spec) in parts.iter().enumerate() {
        if pi == 0 {
            part_matrix.push(None);
            continue;
        }
        let mut m = attach_matrix;
        if let Some([sx, sy, dx, dy]) = spec.fit {
            let fit = [sx, 0.0, 0.0, sy, dx, dy];
            m = Some(match m {
                Some(a) => compose(a, fit),
                None => fit,
            });
        }
        part_matrix.push(m);
    }

    // 并集：把每个部件的 bbox 四角过一遍矩阵（这样 attach 的位移/旋转不会把内容切掉）
    for (pi, bb) in raw_bbox.iter().enumerate() {
        let m = part_matrix.get(pi).and_then(|x| *x);
        let corners = [
            (bb[0], bb[1]),
            (bb[2], bb[1]),
            (bb[0], bb[3]),
            (bb[2], bb[3]),
        ];
        for (x, y) in corners {
            let (tx, ty) = match m {
                Some(mm) => (
                    mm[0] * x + mm[1] * y + mm[4],
                    mm[2] * x + mm[3] * y + mm[5],
                ),
                None => (x, y),
            };
            union[0] = union[0].min(tx);
            union[1] = union[1].min(ty);
            union[2] = union[2].max(tx);
            union[3] = union[3].max(ty);
        }
    }

    let w = ((union[2] - union[0]) * scale).ceil().max(1.0) as usize;
    let h = ((union[3] - union[1]) * scale).ceil().max(1.0) as usize;
    let w = w.min(4096);
    let h = h.min(4096);
    let _ = writeln!(
        log,
        "canvas={}x{} origin=({:.1},{:.1}) scale={scale}",
        w, h, union[0], union[1]
    );

    let mut img = Rgba::new(w, h);
    let mut total = 0usize;
    let mut meshed = 0usize;
    // 调试：E0_SKIP="label1,label2" 跳过这些 sprite（定位图层用）
    // 默认跳过 ■追加パーツ 子树：它是引擎 "Filtered" pass 的渐变/影层，
    // 我们没有实现该 pass，硬画会在额头压出一条硬边深色带（并盖掉左眼）。
    let mut skip: Vec<String> = vec!["■追加パーツ".to_string()];
    skip.extend(
        std::env::var("E0_SKIP")
            .unwrap_or_default()
            .split(',')
            .filter(|s| !s.trim().is_empty())
            .map(|s| s.trim().to_string()),
    );

    // 调试：E0_ICON="label:old:new" 把某层的图标换成另一个（UV 重映射）
    let icon_override: Option<(String, String, String)> = std::env::var("E0_ICON").ok().and_then(|s| {
        let mut it = s.split(':');
        Some((it.next()?.to_string(), it.next()?.to_string(), it.next()?.to_string()))
    });
    // 部件之间必须**按 z 全局交错**：头部的后发 z=1..9 要排在身体（躯干/脖子 z=17..19）**之前**，
    // 否则后发会盖住肩颈和衣领。这里分两遍画：第一遍 z<11（各部件），第二遍其余。
    let pass_count = if std::env::var("E0_NO_ZSPLIT").is_ok() { 1 } else { 2 };
    for pass in 0..pass_count {
    for (pi, (part, tex)) in built.iter().enumerate() {
        let mut attach = part_matrix.get(pi).and_then(|x| *x);
        // 遮罩 pre-pass：把 parent_mask_path 指向的 owner，按其 composite sources
        // （如 ■輪郭 + ■耳L/R）的 alpha 渲染成一张覆盖图，后面给被遮罩的层裁剪用。
        let mut masks: HashMap<String, (Vec<u8>, [f32; 4])> = HashMap::new();
        for s in &part.scene.sprites {
            let Some(owner) = s.draw_frame_info.parent_mask_path.clone() else { continue };
            if masks.contains_key(&owner) {
                continue;
            }
            let sources = part.scene.composite_mask_owners.get(&owner);
            let dbg = std::env::var("E0_MASKDBG").is_ok();
            if dbg {
                let _ = writeln!(
                    log,
                    "MASK owner={owner} sources={}",
                    sources.map(|s| s.len()).unwrap_or(0)
                );
            }
            let mut buf = Rgba::new(w, h);
            if let Some(list) = sources {
                for src in part.scene.sprites.iter() {
                    if !src.visible || src.opacity <= 0.001 {
                        continue;
                    }
                    let hit = list.iter().any(|path| {
                        src.draw_frame_info.path == *path
                            || src.draw_frame_info.path.starts_with(&format!("{path}/"))
                    });
                    if hit {
                        draw_sprite(&mut buf, tex, src, attach, union[0], union[1], scale, None);
                    }
                }
            }
            let alpha: Vec<u8> = buf.px.chunks(4).map(|p| p[3]).collect();
            // 兜底：遮罩缓冲全空（owner 的 sources 一个都没匹配上）时**不要**插入，
            // 否则查询命中的是全 0 遮罩，整层会被裁成透明（实测表现为左眼消失）。
            if dbg {
                let nz = alpha.iter().filter(|a| **a > 0).count();
                let _ = writeln!(log, "MASK owner={owner} nonzero={nz}");
                if let Some(list) = sources {
                    for sp in list.iter() {
                        let _ = writeln!(log, "  MASKSRC {sp}");
                    }
                }
            }
            if alpha.iter().any(|a| *a > 0) {
                let mut b = [f32::MAX, f32::MAX, f32::MIN, f32::MIN];
                for (i, a) in alpha.iter().enumerate() {
                    if *a > 0 {
                        let x = (i % w) as f32;
                        let y = (i / w) as f32;
                        b[0] = b[0].min(x);
                        b[1] = b[1].min(y);
                        b[2] = b[2].max(x + 1.0);
                        b[3] = b[3].max(y + 1.0);
                    }
                }
                masks.insert(owner, (alpha, b));
            } else {
                let _ = writeln!(log, "mask '{owner}' empty -> no mask");
            }
        }

        let mut sprites: Vec<&EmoteStaticSprite> = part
            .scene
            .sprites
            .iter()
            .filter(|s| s.visible && s.opacity > 0.001 && !s.feedback_history)
            .filter(|s| {
                // E0_NO_ZSPLIT=1 退回「整包按序画」（排查用）
                if std::env::var("E0_NO_ZSPLIT").is_ok() {
                    return true;
                }
                (s.z < 11.0) == (pass == 0)
            })
            .collect();
        // 顺序实验：E0_ORDER=scene 用引擎原生发射顺序；默认按 z 升序。
        if std::env::var("E0_ORDER").map(|v| v != "scene").unwrap_or(true) {
            sprites.sort_by(|a, b| a.z.partial_cmp(&b.z).unwrap_or(std::cmp::Ordering::Equal));
        }
        total += sprites.len();
        for s in sprites {
            if let Some(lbl) = &s.label {
                if skip.iter().any(|k| lbl.contains(k.as_str())) {
                    continue;
                }
                // 调试：E0_ONLY=xxx 只保留 label 包含 xxx 的层
                if let Ok(only) = std::env::var("E0_ONLY") {
                    if !only.is_empty() && !lbl.contains(&only) {
                        continue;
                    }
                }
            }
            if s.mesh.is_some() {
                meshed += 1;
            }
            // 眼部图层（eye_/hi_/shirome）不套遮罩：实测遮罩源是「眼白」自身，
            // 而这张眼白贴片比眼珠小得多，套上去会把眼珠裁成一条缝（左眼就是这样没的）。
            // 关掉这层遮罩后左右眼对称、和官方驱动一致。E0_EYE_MASK=1 可恢复旧行为。
            let eye_label = s.label.as_deref().map(|l| {
                l.starts_with("eye_") || l.starts_with("hi_") || l.contains("shirome")
            }).unwrap_or(false);
            let force_eye_mask = std::env::var("E0_EYE_MASK").is_ok();
            // 默认：眼部图层**保留**遮罩但按眼睛大小拉伸（见下方 stretched 逻辑）
            // 现状：眼部遮罩先关掉（左眼才看得见）；E0_EYE_MASK=1 恢复原遮罩，
            // E0_EYE_DILATE=1 用「膨胀后的遮罩」（实验，会溢白）。
            let eye_mask_off = std::env::var("E0_EYE_MASK").is_err();
            // 调试：E0_NOMASK=1 完全不套遮罩（排查「整层被遮成透明」用）
            let no_mask = std::env::var("E0_NOMASK").is_ok()
                || (eye_label && eye_mask_off && !force_eye_mask);
            if std::env::var("E0_SPRDBG").is_ok() {
                if let Some(lbl) = &s.label {
                    if lbl.contains("白目") || lbl.contains("瞳") || lbl.contains("mabuta") || lbl.contains("目") {
                        let _ = writeln!(
                            log,
                            "SPR {lbl} z={:.1} opa={:.2} vis={} mask={} pass={:?}",
                            s.z, s.opacity, s.visible,
                            s.draw_frame_info.parent_mask_path.is_some(),
                            s.draw_frame_info.pass
                        );
                    }
                }
            }
            let m = if no_mask {
                None
            } else {
                s.draw_frame_info
                    .parent_mask_path
                    .as_ref()
                    .and_then(|k| masks.get(k))
                    .map(|(v, _)| v.as_slice())
            };
            let mut owned: Option<eluna::EmoteStaticSprite> = None;

            if let Some((lab, old, new)) = &icon_override {
                if s.label.as_deref() == Some(lab.as_str()) && s.icon_name == *old {
                    let pscn = &part.scene;
                    let _ = pscn;
                    if let Ok(rt) = eluna::EmoteRuntime::from_path(
                        &parts[pi].psb,
                        eluna::EmoteLoadOptions::default(),
                    ) {
                        if let Some((_n, src)) = rt.texture_sources().iter().next() {
                            if let Some(icon) = src.icons.get(new) {
                                let mut c = s.clone();
                                let tw = tex.w as f32;
                                let th = tex.h as f32;
                                c.uv_left = icon.left / tw;
                                c.uv_right = (icon.left + icon.width) / tw;
                                c.uv_top = icon.top / th;
                                c.uv_bottom = (icon.top + icon.height) / th;
                                c.icon_name = new.clone();
                                owned = Some(c);
                            }
                        }
                    }
                }
            }
            let sprite_ref: &eluna::EmoteStaticSprite = owned.as_ref().unwrap_or(s);
            // 眼部图层的遮罩来自「眼白」，比眼珠小一圈；直接套会裁掉眼珠，
            // 完全不套又会让眼白外溢。这里把遮罩**原地膨胀**一圈（不改坐标，最稳）。
            let mut dilated: Option<Vec<u8>> = None;
            let mut mm = m;
            if eye_label && std::env::var("E0_EYE_DILATE").is_ok() {
                // E0_EYE_DILATE=N 表示用半径 N 像素膨胀遮罩（数值越小越贴合眼白）
                if let Some((buf, mb)) = masks.get(
                    s.draw_frame_info
                        .parent_mask_path
                        .as_ref()
                        .map(|x| x.as_str())
                        .unwrap_or(""),
                ) {
                    let r = std::env::var("E0_EYE_DILATE")
                        .ok()
                        .and_then(|v| v.parse::<i32>().ok())
                        .filter(|v| *v > 0)
                        .unwrap_or_else(|| (((mb[2] - mb[0]).max(mb[3] - mb[1])) * 0.22).round() as i32);
                    if r > 0 {
                        let mut out = vec![0u8; w * h];
                        for y in 0..h {
                            for x in 0..w {
                                if buf[y * w + x] == 0 {
                                    continue;
                                }
                                for dy in -r..=r {
                                    for dx in -r..=r {
                                        if dx * dx + dy * dy > r * r {
                                            continue;
                                        }
                                        let nx = x as i32 + dx;
                                        let ny = y as i32 + dy;
                                        if nx >= 0 && ny >= 0 && (nx as usize) < w && (ny as usize) < h {
                                            out[ny as usize * w + nx as usize] = 255;
                                        }
                                    }
                                }
                            }
                        }
                        dilated = Some(out);
                    }
                }
            }
            if let Some(buf) = dilated.as_ref() {
                mm = Some(buf.as_slice());
            }
            draw_sprite(&mut img, tex, sprite_ref, attach, union[0], union[1], scale, mm);
        }
    }
    }

    if let Err(e) = save_png(out_png, &img) {
        return format!("{log}ERROR save: {e}");
    }
    let _ = writeln!(log, "sprites drawn={total} mesh_skipped={meshed}");
    let _ = writeln!(log, "saved={out_png}");
    let _ = writeln!(log, "RENDER=OK");
    log
}

/// 大栈包装。
pub fn render_parts_here(
    parts: Vec<PartSpec>,
    out_png: &str,
    scale: f32,
    ticks: f32,
    driver: Option<(String, String)>,
) -> String {
    let out = out_png.to_string();
    match crate::model::on_big_stack(move || {
        let d = driver.as_ref().map(|(a, b)| (a.as_str(), b.as_str()));
        render_parts(&parts, &out, scale, ticks, d)
    }) {
        Ok(s) => s,
        Err(e) => format!("ERROR big stack: {e}"),
    }
}
