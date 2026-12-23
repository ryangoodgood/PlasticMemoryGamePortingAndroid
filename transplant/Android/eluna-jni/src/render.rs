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

#[derive(Clone, Copy)]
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

/// 引擎语义的单条目 warp（对应 eluna 的 MeshChainEntry::warp_world_point）：
/// 世界点 → 该层局部（逆矩阵）→ 按 patch.domain 归一化取 u,v → 贝塞尔采样 → 回世界。
fn warp_chain_entry(entry: &eluna::MeshChainEntry, p: [f32; 2]) -> Option<[f32; 2]> {
    let m = entry.transform;
    let det = m[0] * m[3] - m[1] * m[2];
    if !det.is_finite() || det.abs() < 1e-9 {
        return None;
    }
    let inv = [m[3] / det, -m[1] / det, -m[2] / det, m[0] / det];
    let (px, py) = (p[0] - m[4], p[1] - m[5]);
    let local = [inv[0] * px + inv[1] * py, inv[2] * px + inv[3] * py];
    let [l, t, w, h] = entry.patch.domain?;
    if !w.is_finite() || !h.is_finite() || w.abs() < 1e-6 || h.abs() < 1e-6 {
        return None;
    }
    let q = entry.patch.sample((local[0] - l) / w, (local[1] - t) / h);
    let warped = [l + q[0] * w, t + q[1] * h];
    Some([
        m[0] * warped[0] + m[1] * warped[1] + m[4],
        m[2] * warped[0] + m[3] * warped[1] + m[5],
    ])
}
/// E0_ICON="label:old:new" 的图标替换：克隆 sprite 并按新 icon 重算 UV。
/// 遮罩 pre-pass 与主绘制都要用同一套替换，否则「被遮罩的层换了图、遮罩还是旧的」——
/// 这正是「0074→0081 + 眼白模板」那次看着像没生效的原因。
fn apply_icon_override(
    s: &eluna::EmoteStaticSprite,
    psb: &str,
    tex: &Rgba,
    ov: &Option<(String, String, String)>,
) -> Option<eluna::EmoteStaticSprite> {
    let (lab, old, new) = ov.as_ref()?;
    if s.label.as_deref() != Some(lab.as_str()) || s.icon_name != *old {
        return None;
    }
    let rt = eluna::EmoteRuntime::from_path(psb, eluna::EmoteLoadOptions::default()).ok()?;
    let (_n, src) = rt.texture_sources().iter().next()?;
    let icon = src.icons.get(new)?;
    let mut c = s.clone();
    let tw = tex.w as f32;
    let th = tex.h as f32;
    c.uv_left = icon.left / tw;
    c.uv_right = (icon.left + icon.width) / tw;
    c.uv_top = icon.top / th;
    c.uv_bottom = (icon.top + icon.height) / th;
    // 只换 UV 不够：sprite 的 width/height 是建场时按旧 icon 定死的，
    // 换成 72×72 的眼白却还用 39×27 的四边形，遮罩/绘制都会变形。
    c.width = icon.resolved_width();
    c.height = icon.resolved_height();
    c.icon_name = new.clone();
    Some(c)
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
    use_mesh: bool,
) {
    let clip = s.draw_frame_info.clip_rect;
    let colors = [
        corner_color(s, s.corner_colors[0]),
        corner_color(s, s.corner_colors[1]),
        corner_color(s, s.corner_colors[2]),
        corner_color(s, s.corner_colors[3]),
    ];

    // 引擎语义（MMotionPlayer::StepFrameMeshChain）：祖先链上的每个 (patch, world) 条目
    // 在**世界空间逐层** warp（叶子→根），而不是把 patch 折成一个再套一次。
    // E0_MESH_CHAIN=1 打开；打开后不再使用上面那个累积 patch。
    if use_mesh && std::env::var("E0_MESH_CHAIN").is_ok() && !s.mesh_chain.is_empty() {
        let div_cap: u32 = std::env::var("E0_MESH_DIV")
            .ok()
            .and_then(|v| v.parse::<u32>().ok())
            .unwrap_or(8);
        let (ddx, ddy) = s
            .mesh
            .as_ref()
            .map(|m| {
                if div_cap == 0 {
                    (m.division_x.max(1) as usize, m.division_y.max(1) as usize)
                } else {
                    (m.division_x.clamp(1, div_cap) as usize, m.division_y.clamp(1, div_cap) as usize)
                }
            })
            .unwrap_or((8, 8));
        let (left, top) = (s.left(), s.top());
        let vertex_at = |ix: usize, iy: usize| -> Vtx {
            let u = ix as f32 / ddx as f32;
            let v = iy as f32 / ddy as f32;
            let mut p = transform_point_extra(s, [left + u * s.width, top + v * s.height], attach);
            for entry in s.mesh_chain.iter().rev() {
                if let Some(np) = warp_chain_entry(entry, p) {
                    p = np;
                }
            }
            if std::env::var("E0_CHAINDBG").is_ok() && ix == 0 && iy == 0 {
                eprintln!(
                    "CHAINDBG {} label={:?} chain={} p0=({:.1},{:.1}) -> ({:.1},{:.1}) first={:?}",
                    s.icon_name, s.label, s.mesh_chain.len(),
                    s.center_x, s.center_y, p[0], p[1],
                    s.mesh_chain.first().map(|e| (e.transform, e.patch.domain))
                );
            }
            Vtx {
                x: p[0],
                y: p[1],
                u: s.uv_left + (s.uv_right - s.uv_left) * u,
                v: s.uv_top + (s.uv_bottom - s.uv_top) * v,
                c: bilerp_color(colors, u, v),
            }
        };
        for y in 0..ddy {
            for x in 0..ddx {
                let tl = vertex_at(x, y);
                let bl = vertex_at(x, y + 1);
                let tr = vertex_at(x + 1, y);
                let br = vertex_at(x + 1, y + 1);
                tri(img, tex, &tl, &bl, &tr, ox, oy, scale, clip, mask);
                tri(img, tex, &tr, &bl, &br, ox, oy, scale, clip, mask);
            }
        }
        return;
    }
    // E0_NOMESH=1：忽略网格变形，按四边形画（判定网格是否是画面错乱的来源）
    // 默认不套 mesh（见上），E0_MESH=1 才启用
    let mesh_opt = if use_mesh { s.mesh.as_ref() } else { None };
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
    // 细分上限：数据里是 20×20（每 sprite 400 格 = 800 三角形）。静态皮影不需要这么细，
    // 8×8 与 20×20 在 0.5~0.75 倍画布上几乎看不出差别，但三角形数掉到 1/6、预渲染快很多。
    // E0_MESH_DIV=N 可覆盖（默认 8，设 0 = 用数据原值）。
    let div_cap: u32 = std::env::var("E0_MESH_DIV")
        .ok()
        .and_then(|v| v.parse::<u32>().ok())
        .unwrap_or(8);
    let dx = if div_cap == 0 { mesh.division_x.max(1) } else { mesh.division_x.clamp(1, div_cap) } as usize;
    let dy = if div_cap == 0 { mesh.division_y.max(1) } else { mesh.division_y.clamp(1, div_cap) } as usize;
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
        draw_sprite(&mut img, &tex, s, None, bounds.min_x, bounds.min_y, scale, None, false);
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

/// selectorControl（互斥选项）的默认值。
///
/// 本作 metadata.selectorControl 是 { label:"arm_type", optionList:[fade_a..fade_e] }，
/// 每个选项写 onValue=0 / offValue=1：arm_type == i 时第 i 个选项打开，其余关闭。
/// 不实现这条，身体包会把「手臂垂下」和「手抬起」两套手臂同时画出来
/// （实测：肩上多一个拳头、袖子重叠、肩线缺口）；只设 arm_type 不起作用，
/// 真正被参数化的是 fade_a..fade_e 这五个变量。
/// 默认取 0 号选项 ≈ PC 的待机姿势（垂手）；E0_SELECTOR=n 可切到其它选项做对照。
fn selector_defaults(vars: &mut std::collections::BTreeMap<String, f32>) {
    let on = std::env::var("E0_SELECTOR")
        .ok()
        .and_then(|v| v.parse::<usize>().ok())
        .unwrap_or(0);
    for (i, name) in ["fade_a", "fade_b", "fade_c", "fade_d", "fade_e"].iter().enumerate() {
        vars.insert((*name).to_string(), if i == on { 0.0 } else { 1.0 });
    }
}

/// 已解析 runtime 的缓存（按 psb 路径 + 时间线名）。
///
/// 一帧的耗时里 **建场（解析 PSB）占约 82%**（桌面实测 294 ms vs 光栅 64 ms），
/// 而 26 帧里 body/head/diff 是同一批文件 —— 每次都重新读+解析 28 MB 纯属浪费。
/// EmoteRuntime 是 Clone 的，缓存一个「播好时间线、还没推进」的模板，每帧 clone 再走时间。
thread_local! {
    static RT_CACHE: std::cell::RefCell<std::collections::HashMap<(String, String), EmoteRuntime>> =
        std::cell::RefCell::new(std::collections::HashMap::new());
}

fn runtime_template(psb: &str, timeline: &str) -> Result<EmoteRuntime, String> {
    let key = (psb.to_string(), timeline.to_string());
    if let Some(hit) = RT_CACHE.with(|c| c.borrow().get(&key).cloned()) {
        return Ok(hit);
    }
    let mut rt = EmoteRuntime::from_path(psb, EmoteLoadOptions::default())
        .map_err(|e| format!("runtime load {psb}: {e}"))?;
    if !timeline.is_empty() {
        match rt.play_timeline(timeline, eluna::TimelinePlayMode::LOOP) {
            Ok(()) => eprintln!("[eluna] play_timeline OK: {timeline} <- {psb}"),
            Err(e) => eprintln!(
                "[eluna] play_timeline FAILED: {timeline} <- {psb}: {e}; known={}",
                rt.timeline_names().len()
            ),
        }
    }
    RT_CACHE.with(|c| {
        let mut m = c.borrow_mut();
        if m.len() < 8 {
            m.insert(key, rt.clone());
        }
    });
    Ok(rt)
}
/// 每个线程一份「已解析 PSB」缓存（Rc 共享，不拷贝）。
type ParsedPsb = std::rc::Rc<(Vec<u8>, eluna::PsbFile, eluna::EmoteModelSchema)>;

thread_local! {
    static PSB_CACHE: std::cell::RefCell<std::collections::HashMap<String, ParsedPsb>> =
        std::cell::RefCell::new(std::collections::HashMap::new());
}

fn parsed_psb(path: &str) -> Result<ParsedPsb, String> {
    if let Some(hit) = PSB_CACHE.with(|c| c.borrow().get(path).cloned()) {
        return Ok(hit);
    }
    let data = std::fs::read(path).map_err(|e| format!("read {path}: {e}"))?;
    let (norm, psb) = eluna::PsbFile::parse_normalized(&data, &eluna::PsbNormalizeOptions::default())
        .map_err(|e| format!("parse {path}: {e}"))?;
    let schema = eluna::EmoteModelSchema::from_psb(&psb).map_err(|e| format!("schema: {e}"))?;
    let rc = std::rc::Rc::new((norm, psb, schema));
    PSB_CACHE.with(|c| {
        let mut m = c.borrow_mut();
        if m.len() < 8 {
            m.insert(path.to_string(), rc.clone());
        }
    });
    Ok(rc)
}

thread_local! {
    /// 序列模式：同一个 runtime 跨帧保留，逐帧小步推进 —— 这样 physics（发丝/胸部）才会累积惯性。
    static SEQ_RT: std::cell::RefCell<std::collections::HashMap<(String, String), EmoteRuntime>> =
        std::cell::RefCell::new(std::collections::HashMap::new());
    static SEQ_STEP: std::cell::Cell<f32> = std::cell::Cell::new(0.0);
    static SEQ_ON: std::cell::Cell<bool> = std::cell::Cell::new(false);
}

pub static SEQ_REUSE: std::sync::atomic::AtomicUsize = std::sync::atomic::AtomicUsize::new(0);
pub static SEQ_FRESH: std::sync::atomic::AtomicUsize = std::sync::atomic::AtomicUsize::new(0);

thread_local! {
    static DRV_VARS: std::cell::RefCell<Option<std::collections::BTreeMap<String, f32>>> =
        std::cell::RefCell::new(None);
}

pub fn seq_begin(step: f32) {
    SEQ_REUSE.store(0, std::sync::atomic::Ordering::Relaxed);
    SEQ_FRESH.store(0, std::sync::atomic::Ordering::Relaxed);
    SEQ_ON.with(|c| c.set(true));
    SEQ_STEP.with(|c| c.set(step));
    SEQ_RT.with(|m| m.borrow_mut().clear());
    // 审查项 5：上一段序列残留的驱动变量不能污染新序列（池化线程复用）
    DRV_VARS.with(|c| *c.borrow_mut() = None);
}

pub fn seq_end() {
    SEQ_ON.with(|c| c.set(false));
    SEQ_RT.with(|m| m.borrow_mut().clear());
    // 审查项 5：序列结束清掉 DRV_VARS；否则同一个池化线程下次独立导出会读到旧驱动变量
    DRV_VARS.with(|c| *c.borrow_mut() = None);
}
fn build_part_scene(spec: &PartSpec, ticks: f32, driver_vars: Option<&std::collections::BTreeMap<String, f32>>) -> Result<PartScene, String> {
    let force_runtime = std::env::var("E0_RUNTIME").is_ok();
    if spec.timeline.is_some() || force_runtime {
        let tl_name = spec.timeline.clone().unwrap_or_default();
        let seq_key = (spec.psb.clone(), tl_name.clone());
        let in_seq = SEQ_ON.with(|c| c.get());
        // 序列模式优先复用上一帧留下的 runtime（这样 physics 状态是连续的）；
        // 否则用缓存模板 clone 一份（解析只做一次）。
        let mut rt = if in_seq {
            let cached = SEQ_RT.with(|m| m.borrow_mut().remove(&seq_key));
            if cached.is_some() {
                SEQ_REUSE.fetch_add(1, std::sync::atomic::Ordering::Relaxed);
            } else {
                SEQ_FRESH.fetch_add(1, std::sync::atomic::Ordering::Relaxed);
            }
            match cached {
                Some(r) => r,
                None => runtime_template(&spec.psb, &tl_name)?,
            }
        } else {
            runtime_template(&spec.psb, &tl_name)?
        };
        if !spec.motion.is_empty() {
            rt.set_motion(spec.motion.clone()).map_err(|e| format!("set_motion: {e}"))?;
        }
        if spec.timeline.is_none() {
            let _ = rt.rebuild_scene();
        }
        // 把驱动包的变量同步给这个部件的 runtime（PC 的多镜像合成就是靠共享变量）
        if let Some(vars) = driver_vars {
            for (k, v) in vars.iter() {
                rt.set_variable_immediate(k, *v);
            }
        }
        let mut sel = std::collections::BTreeMap::new();
        selector_defaults(&mut sel);
        for (k, v) in sel.iter() {
            let _ = rt.set_variable_immediate(k, *v);
        }
        for (k, v) in spec.vars.iter() {
            let _ = rt.set_variable_immediate(k, *v);
        }
        // 序列模式：runtime 留在 SEQ_RT 里跨帧复用，每帧只推进 SEQ_STEP ——
        // physics 需要连续小步才能累积出发丝/衣摆的惯性（一次大跳等于没动）。
        if let Some(()) = SEQ_ON.with(|c| if c.get() { Some(()) } else { None }) {
            let key = (spec.psb.clone(), spec.timeline.clone().unwrap_or_default());
            let step = SEQ_STEP.with(|c| c.get());
            if step > 0.0 {
                rt.progress_ticks(step).map_err(|e| format!("seq progress({step}): {e}"))?;
            }
            // 推进之后再灌的**只能**是本部件显式指定的变量（varsSpec）。
            // driver（待机姿势）的变量必须在 progress 之前灌：它是"底姿"，之后由循环时间线在自己
            // 的轨道上叠加动画；如果推进后再灌 driver，就会把循环的每一帧都覆盖成同一个姿势值
            // —— 那正是"姿势会变、但一个姿势里完全不动"的原因。
            for (k, v) in spec.vars.iter() { let _ = rt.set_variable_immediate(k, *v); }
            let scene = rt.scene().clone();
            SEQ_RT.with(|m| { m.borrow_mut().insert(key, rt); });
            return Ok(PartScene { scene });
        }

        if ticks > 0.0 {
            rt.progress_ticks(ticks).map_err(|e| format!("progress({ticks}): {e}"))?;
            // 同序列分支：driver 在 progress 前灌（底姿），这里只补本部件显式变量
            for (k, v) in spec.vars.iter() { let _ = rt.set_variable_immediate(k, *v); }
        }
        return Ok(PartScene { scene: rt.scene().clone() });
    }
    // 线程内缓存：同一 PSB 只解析一次（见 parsed_psb 的注释）。
    let parsed = parsed_psb(&spec.psb)?;
    let (norm, psb, schema) = (&parsed.0, &parsed.1, &parsed.2);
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
    selector_defaults(&mut vars);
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

/// 导出「几何」而不是像素（A 方案：GL 实时绘制用）。
///
/// 与 `render_parts` 共用同一套建场/挂点/跳层/遮罩规则，但把三角形写进二进制而不是光栅化：
/// 每帧一份，Kotlin 侧一次性上传成 VBO，之后每帧只画。
///
/// 格式（小端）：
///   "EMG1" u32 version
///   u32 partCount
///   每个部件: f32 union[4], u32 spriteTriCount, 顶点...,
///            u32 maskOwnerCount, (u32 triCount, 顶点...)*,
///            u32 maskedTriCount, (u32 ownerIdx, 顶点[3])*
///   顶点 = f32 x,y,u,v,r,g,b,a（世界坐标）
pub fn export_geometry(
    parts: &[PartSpec],
    out_bin: &str,
    ticks: f32,
    driver: Option<(&str, &str)>,
) -> String {
    let mut log = String::new();
    if parts.is_empty() {
        return "ERROR no parts".to_string();
    }
    let mut driver_vars: Option<std::collections::BTreeMap<String, f32>> = None;
    if driver.is_none() {
        driver_vars = DRV_VARS.with(|c| c.borrow().clone());
    }
    if let Some((drv_psb, drv_tl)) = driver {
        if let Ok(mut rt) = EmoteRuntime::from_path(drv_psb, EmoteLoadOptions::default()) {
            if !drv_tl.is_empty() {
                let _ = rt.play_timeline(drv_tl, eluna::TimelinePlayMode::LOOP);
            }
            if ticks > 0.0 {
                let _ = rt.progress_ticks(ticks);
            }
            let mut m = std::collections::BTreeMap::new();
            for n in rt.variable_names() {
                if let Some(v) = rt.variable_value(n) {
                    m.insert(n.to_string(), v);
                }
            }
            driver_vars = Some(m);
        }
    }
    let mut built: Vec<PartScene> = Vec::new();
    let mut raw_bbox: Vec<[f32; 4]> = Vec::new();
    for (i, spec) in parts.iter().enumerate() {
        match build_part_scene(spec, ticks, driver_vars.as_ref()) {
            Ok(p) => {
                let bb = scene_bbox(&p.scene).unwrap_or([0.0, 0.0, 1.0, 1.0]);
                let _ = writeln!(log, "part[{i}] sprites={} bbox=({:.1},{:.1})-({:.1},{:.1})", p.scene.sprites.len(), bb[0], bb[1], bb[2], bb[3]);
                raw_bbox.push(bb);
                built.push(p);
            }
            Err(e) => return format!("{log}ERROR part[{i}]: {e}"),
        }
    }
    let mut attach_matrix: Option<[f32; 6]> = None;
    if let Some(m) = parts.iter().find_map(|p| p.attach_xf) {
        attach_matrix = Some(m);
    }
    if attach_matrix.is_none() {
        if let Some(suffix) = parts.iter().find_map(|p| p.attach.clone()) {
            let exact = built[0]
                .scene
                .layer_states
                .iter()
                .filter(|st| st.path == suffix || st.path.ends_with(&format!("/{suffix}")))
                .min_by_key(|st| st.path.len());
            if let Some(st) = exact {
                attach_matrix = Some([st.transform[0], st.transform[1], st.transform[2], st.transform[3], st.position[0], st.position[1]]);
            }
        }
    }
    let mut part_matrix: Vec<Option<[f32; 6]>> = Vec::with_capacity(parts.len());
    for (pi, spec) in parts.iter().enumerate() {
        if pi == 0 {
            part_matrix.push(None);
            continue;
        }
        let mut m = attach_matrix;
        if let Some([sx, sy, dx, dy]) = spec.fit {
            let fit = [sx, 0.0, 0.0, sy, dx, dy];
            m = Some(match m { Some(a) => compose(a, fit), None => fit });
        }
        part_matrix.push(m);
    }
    // 画布并集：每个部件的 bbox 四角过它自己的挂点矩阵（与 render_parts 同口径）
    let mut union = [f32::MAX, f32::MAX, f32::MIN, f32::MIN];
    for (pi, bb0) in raw_bbox.iter().enumerate() {
        let m = part_matrix.get(pi).and_then(|x| *x);
        for (x, y) in [(bb0[0], bb0[1]), (bb0[2], bb0[1]), (bb0[0], bb0[3]), (bb0[2], bb0[3])] {
            let (tx, ty) = match m {
                Some(mm) => (mm[0] * x + mm[1] * y + mm[4], mm[2] * x + mm[3] * y + mm[5]),
                None => (x, y),
            };
            union[0] = union[0].min(tx);
            union[1] = union[1].min(ty);
            union[2] = union[2].max(tx);
            union[3] = union[3].max(ty);
        }
    }
    // 收集：遮罩批次 + 绘制批次（按 pass0 z<11 / pass1 其余，部件间全局交错）
    struct Batch {
        part: u32,
        mask_owner: i32,
        tris: Vec<[Vtx; 3]>,
    }
    let mut mask_batches: Vec<(u32, u32, Vec<[Vtx; 3]>)> = Vec::new();
    let mut draw_batches: Vec<Batch> = Vec::new();
    let passes = if std::env::var("E0_NO_ZSPLIT").is_ok() { 1 } else { 2 };
    for pass in 0..passes {
        for (pi, part) in built.iter().enumerate() {
            let attach = part_matrix.get(pi).and_then(|x| *x);
            if pass == 0 {
                // 遮罩 owner 列表（只在第一趟登记一次）
                let mut owners: Vec<String> = Vec::new();
                for s in &part.scene.sprites {
                    if let Some(o) = s.draw_frame_info.parent_mask_path.clone() {
                        if !owners.contains(&o) {
                            owners.push(o);
                        }
                    }
                }
                for (oi, owner) in owners.iter().enumerate() {
                    let mut tris: Vec<[Vtx; 3]> = Vec::new();
                    if let Some(list) = part.scene.composite_mask_owners.get(owner) {
                        for src in part.scene.sprites.iter().filter(|s| s.visible && (s.opacity > 0.001 || s.stencil_only)) {
                            let hit = list.iter().any(|p| {
                                let q = src.draw_frame_info.path.as_str();
                                q == p || q.starts_with(&format!("{p}/")) || q.ends_with(&format!("/{p}"))
                            });
                            if hit {
                                tris.extend(sprite_triangles(src, attach, MESH_ON_FOR_PART(pi)));
                            }
                        }
                    }
                    mask_batches.push((pi as u32, oi as u32, tris));
                }
            }
            let mut sprites: Vec<&eluna::EmoteStaticSprite> = part
                .scene
                .sprites
                .iter()
                .filter(|s| s.visible && s.opacity > 0.001 && !s.feedback_history && !s.stencil_only)
                .filter(|s| if passes == 1 { true } else { (s.z < 11.0) == (pass == 0) })
                .collect();
            sprites.sort_by(|a, b| a.z.partial_cmp(&b.z).unwrap_or(std::cmp::Ordering::Equal));
            for s in sprites {
                let lbl = s.label.clone().unwrap_or_default();
                if lbl.contains("追加パーツ") && pi > 0 && std::env::var("E0_KEEPADDS").is_err() {
                    continue;
                }
                // 眼部图层默认不套遮罩（与 render_parts 的 eye_mask_off 保持一致），
                // 否则几何回读时左眼会被 39×27 的眼白模板裁成一条缝。
                let eye_lbl = s.label.as_deref().map(|l| {
                    l.starts_with("eye_") || l.starts_with("hi_") || l.contains("shirome")
                }).unwrap_or(false);
                let eye_mask_on = std::env::var("E0_EYE_MASK").is_ok();
                let owner_idx = s
                    .draw_frame_info
                    .parent_mask_path
                    .as_ref()
                    .filter(|_| !(eye_lbl && !eye_mask_on))
                    .and_then(|o| {
                        let mut owners: Vec<String> = Vec::new();
                        for q in &part.scene.sprites {
                            if let Some(oo) = q.draw_frame_info.parent_mask_path.clone() {
                                if !owners.contains(&oo) {
                                    owners.push(oo);
                                }
                            }
                        }
                        owners.iter().position(|x| x == o)
                    })
                    .map(|v| v as i32)
                    .unwrap_or(-1);
                draw_batches.push(Batch {
                    part: pi as u32,
                    mask_owner: owner_idx,
                    tris: sprite_triangles(s, attach, MESH_ON_FOR_PART(pi)),
                });
            }
        }
    }
    let mut buf: Vec<u8> = Vec::new();
    buf.extend_from_slice(b"EMG2");
    buf.extend_from_slice(&2u32.to_le_bytes());
    buf.extend_from_slice(&(built.len() as u32).to_le_bytes());
    for k in 0..4 {
        buf.extend_from_slice(&union[k].to_le_bytes());
    }
    let push_tri = |buf: &mut Vec<u8>, v: &[Vtx; 3]| {
        for vv in v {
            buf.extend_from_slice(&vv.x.to_le_bytes());
            buf.extend_from_slice(&vv.y.to_le_bytes());
            buf.extend_from_slice(&vv.u.to_le_bytes());
            buf.extend_from_slice(&vv.v.to_le_bytes());
            for k in 0..4 {
                buf.extend_from_slice(&vv.c[k].to_le_bytes());
            }
        }
    };
    buf.extend_from_slice(&(mask_batches.len() as u32).to_le_bytes());
    for (part, owner, tris) in &mask_batches {
        buf.extend_from_slice(&part.to_le_bytes());
        buf.extend_from_slice(&owner.to_le_bytes());
        buf.extend_from_slice(&(tris.len() as u32).to_le_bytes());
        for tri in tris {
            push_tri(&mut buf, tri);
        }
    }
    buf.extend_from_slice(&(draw_batches.len() as u32).to_le_bytes());
    for b in &draw_batches {
        buf.extend_from_slice(&b.part.to_le_bytes());
        buf.extend_from_slice(&b.mask_owner.to_le_bytes());
        buf.extend_from_slice(&(b.tris.len() as u32).to_le_bytes());
        for tri in &b.tris {
            push_tri(&mut buf, tri);
        }
    }
    match std::fs::write(out_bin, &buf) {
        Ok(_) => {
            let _ = writeln!(
                log,
                "masks={} draws={} union=({:.1},{:.1})-({:.1},{:.1}) bytes={} saved={out_bin}\nGEOM=OK",
                mask_batches.len(), draw_batches.len(), union[0], union[1], union[2], union[3], buf.len()
            );
            log
        }
        Err(e) => format!("{log}ERROR write: {e}"),
    }
}
/// 每个部件是否开网格（与 render_parts 的默认策略一致：头/差分开，身体关）。
fn MESH_ON_FOR_PART(pi: usize) -> bool {
    if std::env::var("E0_NO_MESH").is_ok() {
        false
    } else if std::env::var("E0_MESH").is_ok() {
        true
    } else {
        // 身体（part 0）以前只画 2 个三角形 ⇒ 顶点级形变完全体现不出来，
        // 看着就是“身体无动态”。改成所有部件都开网格，身体才能跟着参数/物理变形。
        true
    }
}

/// 把一个 sprite 展开成三角形（世界坐标 + uv + 颜色），与 draw_sprite 的几何口径一致。
fn sprite_triangles(s: &eluna::EmoteStaticSprite, attach: Option<[f32; 6]>, use_mesh: bool) -> Vec<[Vtx; 3]> {
    let colors = [
        corner_color(s, s.corner_colors[0]),
        corner_color(s, s.corner_colors[1]),
        corner_color(s, s.corner_colors[2]),
        corner_color(s, s.corner_colors[3]),
    ];
    let mut out = Vec::new();
    let mesh_opt = if use_mesh { s.mesh.as_ref() } else { None };
    let Some(mesh) = mesh_opt else {
        let mk = |x: f32, y: f32, u: f32, v: f32, c: [f32; 4]| -> Vtx {
            let p = transform_point_extra(s, [x, y], attach);
            Vtx { x: p[0], y: p[1], u, v, c }
        };
        let tl = mk(s.left(), s.top(), s.uv_left, s.uv_top, colors[0]);
        let tr = mk(s.right(), s.top(), s.uv_right, s.uv_top, colors[1]);
        let bl = mk(s.left(), s.bottom(), s.uv_left, s.uv_bottom, colors[2]);
        let br = mk(s.right(), s.bottom(), s.uv_right, s.uv_bottom, colors[3]);
        out.push([tl, bl, tr]);
        out.push([tr, bl, br]);
        return out;
    };
    let div_cap: u32 = std::env::var("E0_MESH_DIV").ok().and_then(|v| v.parse::<u32>().ok()).unwrap_or(8);
    let dx = if div_cap == 0 { mesh.division_x.max(1) } else { mesh.division_x.clamp(1, div_cap) } as usize;
    let dy = if div_cap == 0 { mesh.division_y.max(1) } else { mesh.division_y.clamp(1, div_cap) } as usize;
    let (left, top) = (s.left(), s.top());
    let at = |ix: usize, iy: usize| -> Vtx {
        let u = ix as f32 / dx as f32;
        let v = iy as f32 / dy as f32;
        let q = mesh.sample(u, v);
        let p = transform_point_extra(s, [left + q[0] * s.width, top + q[1] * s.height], attach);
        Vtx {
            x: p[0],
            y: p[1],
            u: s.uv_left + (s.uv_right - s.uv_left) * u,
            v: s.uv_top + (s.uv_bottom - s.uv_top) * v,
            c: bilerp_color(colors, u, v),
        }
    };
    for y in 0..dy {
        for x in 0..dx {
            let tl = at(x, y);
            let bl = at(x, y + 1);
            let tr = at(x + 1, y);
            let br = at(x + 1, y + 1);
            out.push([tl, bl, tr]);
            out.push([tr, bl, br]);
        }
    }
    out
}
/// `export_geometry` 的大栈包装。
/// 导出一段连续的几何帧（同一个线程、runtime 持续复用）—— 这是 physics 能累积惯性的前提。
pub fn export_geometry_sequence(
    parts: &[PartSpec],
    prefix: &str,
    count: usize,
    step: f32,
    driver: Option<(&str, &str)>,
) -> String {
    let mut log = String::new();
    seq_begin(step);
    // 双驱动：timeline 字符串写成 "循环名|姿势名" 时，
    //   姿势 = 静态底姿（PC 的 main timeline），循环 = 每帧推进的增量（PC 的 diff timeline）。
    // 单驱动（没有 '|'）时行为与以前完全一致。
    let mut drv_rt: Option<EmoteRuntime> = None;
    let mut blink_mode = false;
    let mut pose_vars: std::collections::BTreeMap<String, f32> = std::collections::BTreeMap::new();
    let mut loop_t0: std::collections::BTreeMap<String, f32> = std::collections::BTreeMap::new();
    if let Some((psb, tl)) = driver {
        let mut it = tl.split('|');
        let a = it.next().unwrap_or("");
        let b = it.next().unwrap_or("");
        let c = it.next().unwrap_or("");
        let (loop_name, pose_name) = if b.is_empty() { (a, "") } else { (a, b) };
        blink_mode = c.trim() == "blink";
        if !pose_name.is_empty() {
            if let Ok(mut prt) = EmoteRuntime::from_path(psb, EmoteLoadOptions::default()) {
                let _ = prt.play_timeline(pose_name, eluna::TimelinePlayMode::LOOP);
                let _ = prt.progress_ticks(1.0);
                for n in prt.variable_names() {
                    if let Some(v) = prt.variable_value(n) {
                        pose_vars.insert(n.to_string(), v);
                    }
                }
                let _ = writeln!(log, "pose {pose_name}: {} vars", pose_vars.len());
            }
        }
        let mut rt = match EmoteRuntime::from_path(psb, EmoteLoadOptions::default()) {
            Ok(r) => r,
            Err(e) => {
                seq_end();
                return format!("ERROR driver: {e}");
            }
        };
        if !loop_name.is_empty() {
            let _ = rt.play_timeline(loop_name, eluna::TimelinePlayMode::LOOP);
        }
        for n in rt.variable_names() {
            if let Some(v) = rt.variable_value(n) {
                loop_t0.insert(n.to_string(), v);
            }
        }
        drv_rt = Some(rt);
    }
    for f in 0..count {
        // 驱动包也跟着小步推进，变量才会平滑变化
        let mut vars: Option<std::collections::BTreeMap<String, f32>> = None;
        if let Some(rt) = drv_rt.as_mut() {
            if step > 0.0 && f > 0 {
                let _ = rt.progress_ticks(step);
            }
            let mut m = std::collections::BTreeMap::new();
            for n in rt.variable_names() {
                if let Some(v) = rt.variable_value(n) {
                    // diff 语义：循环给的是"相对它自己第 0 帧的增量"，叠在姿势底姿上
                    let base = *pose_vars.get(n).unwrap_or(&0.0);
                    let t0 = *loop_t0.get(n).unwrap_or(&v);
                    m.insert(n.to_string(), base + (v - t0));
                }
            }
            for (k, v) in pose_vars.iter() {
                m.entry(k.clone()).or_insert(*v);
            }
            if blink_mode {
                // 合成眨眼：每 40 帧闭一次眼（约 4 帧 ≈ 200 ms，落在 16 tick 的眨眼长度附近）。
                // eluna 的 eyeControl 需要在同一 runtime 里连续 tick，这里显式注入更可控。
                let phase = f % 40;
                let v = if phase >= 20 && phase < 24 { 10.0 } else if phase == 24 { 5.0 } else { 0.0 };
                m.insert("face_eye_open".to_string(), v);
            }
            vars = Some(m);
        }
        DRV_VARS.with(|c| *c.borrow_mut() = vars.clone());
        let out = format!("{prefix}_{f}.bin");
        let r = export_geometry(parts, &out, 0.0, None);
        if r.contains("ERROR") {
            let _ = writeln!(log, "frame {f}: {}", r.lines().next().unwrap_or(""));
        } else if std::env::var("E0_SEQDBG").is_ok() {
            // 调试：打印每帧 head 部件第一层的位移量，确认 physics 在走
            let _ = writeln!(log, "frame {f} ok");
        }
        // export_geometry 内部仍会走 build_part_scene → 序列模式下复用 runtime
        if f == 0 {
            let _ = writeln!(log, "seq start step={step}");
        }
    }
    seq_end();
    let reuse = SEQ_REUSE.load(std::sync::atomic::Ordering::Relaxed);
    let fresh = SEQ_FRESH.load(std::sync::atomic::Ordering::Relaxed);
    let _ = writeln!(log, "SEQ=OK count={count} reuse={reuse} fresh={fresh}");
    log
}

/// `export_geometry_sequence` 的大栈包装。
pub fn export_geometry_sequence_here(
    parts: Vec<PartSpec>,
    prefix: &str,
    count: usize,
    step: f32,
    driver: Option<(String, String)>,
) -> String {
    let prefix = prefix.to_string();
    match crate::model::on_big_stack(move || {
        let d = driver.as_ref().map(|(a, b)| (a.as_str(), b.as_str()));
        export_geometry_sequence(&parts, &prefix, count, step, d)
    }) {
        Ok(s) => s,
        Err(e) => format!("ERROR big stack: {e}"),
    }
}
pub fn export_geometry_here(
    parts: Vec<PartSpec>,
    out: &str,
    ticks: f32,
    driver: Option<(String, String)>,
) -> String {
    let out = out.to_string();
    match crate::model::on_big_stack(move || {
        let d = driver.as_ref().map(|(a, b)| (a.as_str(), b.as_str()));
        export_geometry(&parts, &out, ticks, d)
    }) {
        Ok(s) => s,
        Err(e) => format!("ERROR big stack: {e}"),
    }
}
/// 把 `export_geometry` 的二进制重新光栅化回 PNG —— 用来证明「导出的几何是完整的」
/// （与直接渲染逐像素对照，作为 GL 侧实现前的回归锚点）。
pub fn rasterize_geometry(bin_path: &str, tex_paths: &[String], out_png: &str) -> String {
    let data = match std::fs::read(bin_path) {
        Ok(d) => d,
        Err(e) => return format!("ERROR read {bin_path}: {e}"),
    };
    if data.len() < 8 || &data[0..4] != b"EMG2" {
        return "ERROR bad magic (expect EMG2)".to_string();
    }
    let mut o = 4usize;
    let rd_u32 = |d: &[u8], o: &mut usize| -> u32 {
        let v = u32::from_le_bytes([d[*o], d[*o + 1], d[*o + 2], d[*o + 3]]);
        *o += 4;
        v
    };
    let rd_i32 = |d: &[u8], o: &mut usize| -> i32 {
        let v = i32::from_le_bytes([d[*o], d[*o + 1], d[*o + 2], d[*o + 3]]);
        *o += 4;
        v
    };
    let rd_f32 = |d: &[u8], o: &mut usize| -> f32 {
        let v = f32::from_le_bytes([d[*o], d[*o + 1], d[*o + 2], d[*o + 3]]);
        *o += 4;
        v
    };
    let _ver = rd_u32(&data, &mut o);
    let part_count = rd_u32(&data, &mut o) as usize;
    let union = [rd_f32(&data, &mut o), rd_f32(&data, &mut o), rd_f32(&data, &mut o), rd_f32(&data, &mut o)];
    let w = ((union[2] - union[0]).ceil() as usize).max(1).min(4096);
    let h = ((union[3] - union[1]).ceil() as usize).max(1).min(4096);
    let read_vtx = |d: &[u8], o: &mut usize| -> Vtx {
        let mut f = [0f32; 8];
        for slot in f.iter_mut() {
            *slot = rd_f32(d, o);
        }
        Vtx { x: f[0], y: f[1], u: f[2], v: f[3], c: [f[4], f[5], f[6], f[7]] }
    };
    let mut texs: Vec<Rgba> = Vec::new();
    for i in 0..part_count {
        match tex_paths.get(i).map(|s| load_png(s)) {
            Some(Ok(t)) => texs.push(t),
            Some(Err(e)) => return format!("ERROR tex[{i}]: {e}"),
            None => return format!("ERROR missing texture for part {i}"),
        }
    }
    let mut img = Rgba::new(w, h);
    let mut masks: std::collections::HashMap<(u32, u32), Vec<u8>> = std::collections::HashMap::new();
    let n_mask = rd_u32(&data, &mut o) as usize;
    for _ in 0..n_mask {
        let part = rd_u32(&data, &mut o);
        let owner = rd_u32(&data, &mut o);
        let n = rd_u32(&data, &mut o) as usize;
        let mut mimg = Rgba::new(w, h);
        for _ in 0..n {
            let a = read_vtx(&data, &mut o);
            let b = read_vtx(&data, &mut o);
            let c = read_vtx(&data, &mut o);
            let tex = &texs[part as usize];
            tri(&mut mimg, tex, &a, &b, &c, union[0], union[1], 1.0, None, None);
        }
        masks.insert((part, owner), mimg.px.chunks(4).map(|q| q[3]).collect());
    }
    let n_draw = rd_u32(&data, &mut o) as usize;
    let mut drawn = 0usize;
    for _ in 0..n_draw {
        let part = rd_u32(&data, &mut o);
        let owner = rd_i32(&data, &mut o);
        let n = rd_u32(&data, &mut o) as usize;
        let tex = &texs[part as usize];
        let mask = if owner >= 0 { masks.get(&(part, owner as u32)).map(|v| v.as_slice()) } else { None };
        for _ in 0..n {
            let a = read_vtx(&data, &mut o);
            let b = read_vtx(&data, &mut o);
            let c = read_vtx(&data, &mut o);
            tri(&mut img, tex, &a, &b, &c, union[0], union[1], 1.0, None, mask);
            drawn += 1;
        }
    }
    if let Err(e) = save_png(out_png, &img) {
        return format!("ERROR save: {e}");
    }
    format!("canvas={w}x{h} origin=({:.1},{:.1}) masks={n_mask} draws={n_draw} tris={drawn} saved={out_png}\nGEOMCHECK=OK", union[0], union[1])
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

    // 计时（E0_PROF=1）：把「建场（解析+求值）」和「光栅」分开，用来决定优化方向。
    let prof = std::env::var("E0_PROF").is_ok();
    let t_prof_build = std::time::Instant::now();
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
            // 默认 attach∘fit（fit 在该部件自身空间里先位移再挂到骨骼上）。
            // E0_FIT_AFTER=1 改成 fit∘attach（位移按**世界**加），用于校准「差分盖住眼睛」这类问题。
            let after = std::env::var("E0_FIT_AFTER").is_ok();
            m = Some(match m {
                Some(a) => if after { compose(fit, a) } else { compose(a, fit) },
                None => fit,
            });
        }
        part_matrix.push(m);
    }

    if prof {
        let _ = writeln!(log, "PROF build={} ms", t_prof_build.elapsed().as_millis());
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

    let t_prof_draw = std::time::Instant::now();
    let mut img = Rgba::new(w, h);
    let mut total = 0usize;
    let mut meshed = 0usize;
    // 调试：E0_SKIP="label1,label2" 追加跳过（定位图层用），对所有部件生效。
    let extra_skip: Vec<String> = std::env::var("E0_SKIP")
        .unwrap_or_default()
        .split(',')
        .filter(|s| !s.trim().is_empty())
        .map(|s| s.trim().to_string())
        .collect();
    // 默认跳过 ■追加パーツ 子树**只对头部（part>0）生效**：头部那棵子树是引擎
    // "Filtered" pass 的渐变/影层，没实现该 pass 硬画会在额头压出一条硬边深色带（盖掉左眼）。
    // 但把它按 label 包含全局跳过会**误伤身体**：身体的 ■追加パーツ揺れ 是真实的袖子/手部件，
    // 跳过就直接露出裸肩（实测：肩线缺口、前臂少半截袖子）。E0_KEEPADDS=1 连头部也不跳。
    let keep_adds = std::env::var("E0_KEEPADDS").is_ok();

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
        let mut skip: Vec<String> = if keep_adds || pi == 0 {
            Vec::new()
        } else {
            vec!["■追加パーツ".to_string()]
        };
        skip.extend(extra_skip.iter().cloned());
        // 网格变形：**默认只对 part>0（头/差分）开**，身体关。
        // 依据（2026-10-31 离线实测）：
        //  - 头 45/45 个 sprite 全是 mesh 层，关掉就成「尖刺头发/歪折脸」；
        //  - 身体包的累积 patch 会把袖子压没（6 层 patch 相加，u 到 1.5 ≈ 50% 横移），
        //    所以身体目前关着，等 patch 语义（domain / meshCombine 折叠范围）坐实再开。
        // E0_MESH=1 全开对照；E0_NO_MESH=1 全关（旧行为）。
        let use_mesh = if std::env::var("E0_NO_MESH").is_ok() {
            false
        } else if std::env::var("E0_MESH").is_ok() {
            true
        } else {
            pi > 0
        };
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
            // stencil 填充用的 1×1 白图：blank 层（如眼部 add_mask）没有贴图，
            // 只把它的四边形涂成不透明，作为模板区域的一部分。
            let white = Rgba { w: 1, h: 1, px: vec![255, 255, 255, 255] };
            if let Some(list) = sources {
                for src in part.scene.sprites.iter() {
                    // stencil_only 的层 opa 常是 0（引擎只拿它写模板），这里不能按不透明度丢。
                    if !src.visible || (!src.stencil_only && src.opacity <= 0.001) {
                        continue;
                    }
                    // 遮罩源列表里给的有时是**整条路径**，有时只是**层名**（本作眼部就是 "shirome" / "add_mask"）。
                    // 三种都要认：完全相同 / 以它开头（子树）/ 以 /它 结尾（同名的具体层）。
                    let hit = list.iter().any(|path| {
                        let p = src.draw_frame_info.path.as_str();
                        p == path
                            || p.starts_with(&format!("{path}/"))
                            || p.ends_with(&format!("/{path}"))
                    });
                    if hit {
                        if src.stencil_only {
                            let mut c = src.clone();
                            c.opacity = 1.0;
                            c.corner_colors = [0xFFFF_FFFF; 4];
                            draw_sprite(&mut buf, &white, &c, attach, union[0], union[1], scale, None, false);
                        } else {
                            let owned_mask = apply_icon_override(src, &parts[pi].psb, tex, &icon_override);
                            let draw_ref = owned_mask.as_ref().unwrap_or(src);
                            draw_sprite(&mut buf, tex, draw_ref, attach, union[0], union[1], scale, None, use_mesh);
                        }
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
            // 2026-10-31：eluna 的 icon-pivot 修好之后，左眼白不再偏移，眼部遮罩可以正常用了。
            // 默认：眼部图层**保留**遮罩但按眼睛大小拉伸（见下方 stretched 逻辑）
            // 现状：眼部遮罩先关掉（左眼才看得见）；E0_EYE_MASK=1 恢复原遮罩，
            // E0_EYE_DILATE=1 用「膨胀后的遮罩」（实验，会溢白）。
            let eye_mask_off = std::env::var("E0_EYE_MASK").is_err();
            // 调试：E0_NOMASK=1 完全不套遮罩（排查「整层被遮成透明」用）
            let no_mask = std::env::var("E0_NOMASK").is_ok() || (eye_label && eye_mask_off);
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

            let owned = apply_icon_override(s, &parts[pi].psb, tex, &icon_override);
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
            draw_sprite(&mut img, tex, sprite_ref, attach, union[0], union[1], scale, mm, use_mesh);
        }
    }
    }

    if prof {
        let _ = writeln!(log, "PROF draw={} ms canvas={}x{}", t_prof_draw.elapsed().as_millis(), w, h);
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
/// 一次调用渲一串连续帧（`prefix_from.png` … `prefix_{to-1}.png`）。
///
/// 关键差别：**同一个线程里连着渲**，所以 `parsed_psb` 的线程内缓存能命中 ——
/// 逐帧单独调 JNI 时每次都是新线程、缓存永远空，解析开销每帧付一遍。
pub fn render_range(
    parts: &[PartSpec],
    out_prefix: &str,
    from: usize,
    to: usize,
    step: f32,
    scale: f32,
    driver: Option<(&str, &str)>,
) -> String {
    let mut log = String::new();
    let mut worst = 0u128;
    for f in from..to {
        let out = format!("{out_prefix}_{f}.png");
        let t0 = std::time::Instant::now();
        let r = render_parts(parts, &out, scale, f as f32 * step, driver);
        let ms = t0.elapsed().as_millis();
        if ms > worst {
            worst = ms;
        }
        if r.contains("ERROR") {
            let _ = writeln!(log, "frame {f} FAILED: {r}");
        } else if let Some(pos) = r.find("canvas=") {
            // 把每帧的画布/原点回给 Kotlin（多帧贴图要各自定位）
            let rest = &r[pos..];
            let line = rest.split('\n').next().unwrap_or("");
            let _ = writeln!(log, "F{f} {line}");
        }
    }
    let _ = writeln!(log, "range {from}..{to} worst={worst} ms\nRANGE=OK");
    log
}

/// `render_range` 的大栈包装。
pub fn render_range_here(
    parts: Vec<PartSpec>,
    out_prefix: &str,
    from: usize,
    to: usize,
    step: f32,
    scale: f32,
    driver: Option<(String, String)>,
) -> String {
    let prefix = out_prefix.to_string();
    match crate::model::on_big_stack(move || {
        let d = driver.as_ref().map(|(a, b)| (a.as_str(), b.as_str()));
        render_range(&parts, &prefix, from, to, step, scale, d)
    }) {
        Ok(s) => s,
        Err(e) => format!("ERROR big stack: {e}"),
    }
}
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
