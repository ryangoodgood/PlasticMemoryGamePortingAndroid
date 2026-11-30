//! 设备/桌面命令行探针。
//!
//! 用法：
//!   e0probe <model.psb>                                    解析摘要（E0/E1 对账）
//!   e0probe render <psb> <tex.png> <out.png> [motion] [ticks] [scale]   单部件光栅一帧
//!   e0probe parts <out.png> <scale> <psb>[@motion] <tex> [<psb>[@motion] <tex> ...]
//!                                                          多部件合成（体+頭+顔パーツ）
//!
//! 注意：Windows 下若 exe 放在工作区内，子进程写文件可能被拒（os error 5）；
//! 把 exe 拷到工作区外再跑。

fn render_parts_cli(args: &[String]) -> i32 {
    if args.len() < 5 {
        eprintln!("usage: e0probe parts <out.png> <scale> <psb>[@motion] <tex> [...]");
        return 2;
    }
    let out = args[2].clone();
    let scale: f32 = args[3].parse().unwrap_or(1.0);
    // 可选：--driver=<master.psb>|<timeline>，给部件灌变量（PC 的做法）
    let mut driver: Option<(String, String)> = None;
    let mut filtered: Vec<String> = Vec::new();
    for a in &args[4..] {
        if let Some(rest) = a.strip_prefix("--driver=") {
            match rest.split_once('|') {
                Some((p, t)) => driver = Some((p.to_string(), t.to_string())),
                None => driver = Some((rest.to_string(), String::new())),
            }
            continue;
        }
        filtered.push(a.clone());
    }
    let mut parts = Vec::new();
    let mut i = 0;
    while i + 1 < filtered.len() {
        let raw = filtered[i].clone();
        // psb[@motion][#anchor][%sx,sy,dx,dy]
        let (raw, fit) = match raw.split_once('%') {
            Some((r, spec)) => {
                let v: Vec<f32> = spec.split(',').filter_map(|s| s.trim().parse().ok()).collect();
                if v.len() == 4 {
                    (r.to_string(), Some([v[0], v[1], v[2], v[3]]))
                } else {
                    (r.to_string(), None)
                }
            }
            None => (raw, None),
        };
        // psb~k=v;k=v：给该部件单独设变量（表情调试用）
        let (raw, vars) = match raw.split_once('~') {
            Some((r, vs)) => {
                let mut m = Vec::new();
                for kv in vs.split(';').filter(|s| !s.trim().is_empty()) {
                    if let Some((k, v)) = kv.split_once('=') {
                        if let Ok(val) = v.trim().parse::<f32>() {
                            m.push((k.trim().to_string(), val));
                        }
                    }
                }
                (r.to_string(), m)
            }
            None => (raw, Vec::new()),
        };
        let (raw, attach) = match raw.split_once('#') {
            Some((r, a)) => (r.to_string(), Some(a.to_string())),
            None => (raw, None),
        };
        // psb^timeline：给该部件播时间线（表情等）
        let (raw, timeline) = match raw.split_once('^') {
            Some((r, t)) => (r.to_string(), Some(t.to_string())),
            None => (raw, None),
        };
        let (psb, motion) = match raw.split_once('@') {
            Some((p, m)) => (p.to_string(), m.to_string()),
            None => (raw, String::new()),
        };
        parts.push(eluna_jni::render::PartSpec { psb, motion, tex: filtered[i + 1].clone(), attach, attach_xf: None, fit, timeline, vars });
        i += 2;
    }
    let ticks: f32 = std::env::var("E0_TICKS").ok().and_then(|v| v.parse().ok()).unwrap_or(0.0);
    let log = eluna_jni::render::render_parts_here(parts, &out, scale, ticks, driver);
    println!("{log}");
    if log.contains("RENDER=OK") { println!("RESULT=PASS"); 0 } else { println!("RESULT=FAIL"); 1 }
}

/// 列出 scene 里所有层的路径（找锚点用）。
fn layers_cli(args: &[String]) -> i32 {
    let Some(psb) = args.get(2) else {
        eprintln!("usage: e0probe layers <psb>");
        return 2;
    };
    // 深递归（层树 380 层）必须在大栈线程上跑，否则 0xC00000FD 直接崩。
    let path = psb.clone();
    let joined = eluna_jni::model::on_big_stack(move || layers_body(&path));
    match joined {
        Ok(0) => 0,
        Ok(code) => code,
        Err(e) => { eprintln!("{e}"); 1 }
    }
}

fn layers_body(psb: &str) -> i32 {
    let data = match std::fs::read(psb) {
        Ok(d) => d,
        Err(e) => { eprintln!("read: {e}"); return 1 }
    };
    let (norm, file) = match eluna_jni::parse_psb(&data) {
        Ok(v) => v,
        Err(e) => { eprintln!("parse: {e}"); return 1 }
    };
    let schema = match eluna::EmoteModelSchema::from_psb(&file) {
        Ok(s) => s,
        Err(e) => { eprintln!("schema: {e}"); return 1 }
    };
    let motion = match schema.default_motion_name(&file) {
        Ok(Some(m)) => m,
        _ => { eprintln!("no default motion"); return 1 }
    };
    let vars = std::collections::BTreeMap::new();
    match schema.build_motion_scene_at_with_resources_and_variables(&file, &norm, &motion, 0.0, &vars) {
        Ok(scene) => {
            println!("motion={motion} layers={}", scene.layer_states.len());
            for st in &scene.layer_states {
                println!("{} pos=({:.1},{:.1}) opa={:.2} xf=[{:.3},{:.3},{:.3},{:.3}]", st.path, st.position[0], st.position[1], st.opacity, st.transform[0], st.transform[1], st.transform[2], st.transform[3]);
            }
            0
        }
        Err(e) => { eprintln!("scene: {e}"); 1 }
    }
}

/// 列出 scene 里的 sprite（label / src / 位置 / 尺寸 / uv），找占位槽用。
fn sprites_cli(args: &[String]) -> i32 {
    let Some(psb) = args.get(2) else {
        eprintln!("usage: e0probe sprites <psb>");
        return 2;
    };
    let path = psb.clone();
    match eluna_jni::model::on_big_stack(move || sprites_body(&path)) {
        Ok(code) => code,
        Err(e) => { eprintln!("{e}"); 1 }
    }
}

fn sprites_body(psb: &str) -> i32 {
    let data = match std::fs::read(psb) {
        Ok(d) => d,
        Err(e) => { eprintln!("read: {e}"); return 1 }
    };
    let (norm, file) = match eluna_jni::parse_psb(&data) {
        Ok(v) => v,
        Err(e) => { eprintln!("parse: {e}"); return 1 }
    };
    let schema = match eluna::EmoteModelSchema::from_psb(&file) {
        Ok(s) => s,
        Err(e) => { eprintln!("schema: {e}"); return 1 }
    };
    let motion = match schema.default_motion_name(&file) {
        Ok(Some(m)) => m,
        _ => { eprintln!("no default motion"); return 1 }
    };
    let vars = std::collections::BTreeMap::new();
    match schema.build_motion_scene_at_with_resources_and_variables(&file, &norm, &motion, 0.0, &vars) {
        Ok(scene) => {
            println!("motion={motion} sprites={}", scene.sprites.len());
            if std::env::var("E0_MASKS").is_ok() {
                for (owner, sources) in &scene.composite_mask_owners {
                    println!("MASK owner={owner} sources={sources:?}");
                }
            }
            for (i, s) in scene.sprites.iter().enumerate() {
                let dfi = &s.draw_frame_info;
                println!(
                    "[{i}] z={:.1} label={:?} icon={:?} bb=({:.1},{:.1},{:.1},{:.1}) bm=0x{:x} opa={:.2} pass={:?} mask={:?}",
                    s.z, s.label, s.icon_name,
                    s.bounds_rect().0, s.bounds_rect().1, s.bounds_rect().2, s.bounds_rect().3,
                    s.blend_mode, s.opacity, dfi.pass, dfi.parent_mask_path.is_some()
                );
                println!("    color0=0x{:08X} color1=0x{:08X} bm=0x{:X} bp={:.3} clip={:?}", s.corner_colors[0], s.corner_colors[1], s.blend_mode, s.blend_parameter, dfi.clip_rect);
                if let Some(m) = s.mesh.as_ref() {
                    println!(
                        "    mesh {}x{} domain={:?} cp0={:?} quad={:?}",
                        m.division_x, m.division_y, m.domain, m.control_points[0],
                        (s.width, s.height)
                    );
                    println!(
                        "    geom left={:.2} top={:.2} w={:.2} h={:.2} center=({:.2},{:.2}) scl=({:.3},{:.3}) rot={:.3} wm=[{:.3},{:.3},{:.3},{:.3},{:.1},{:.1}]",
                        s.left(), s.top(), s.width, s.height, s.center_x, s.center_y,
                        s.scale_x, s.scale_y, s.rotation_degrees,
                        s.world_transform[0], s.world_transform[1], s.world_transform[2],
                        s.world_transform[3], s.world_transform[4], s.world_transform[5]
                    );
                    let mut cps = String::new();
                    for (i, p) in m.control_points.iter().enumerate() {
                        cps.push_str(&format!("({:.3},{:.3})", p[0], p[1]));
                        if i % 4 == 3 { cps.push(' '); }
                    }
                    println!("    cp {cps}");
                }
            }
            0
        }
        Err(e) => { eprintln!("scene: {e}"); 1 }
    }
}

/// geom <out.bin> <scale> <psb>[@motion] <tex> [<psb>[@motion] <tex> ...]
fn geom_cli(args: &[String]) -> i32 {
    if args.len() < 6 {
        eprintln!("usage: e0probe geom <out.bin> <scale> <psb>[@motion] <tex> [...]");
        return 2;
    }
    let out = args[2].clone();
    let scale: f32 = args[3].parse().unwrap_or(1.0);
    let _ = scale;
    let filtered: Vec<String> = args[4..].to_vec();
    let mut parts = Vec::new();
    let mut i = 0usize;
    while i + 1 < filtered.len() {
        let raw = filtered[i].clone();
        let (raw, fit) = match raw.split_once('%') {
            Some((a, b)) => {
                let v: Vec<f32> = b.split(',').filter_map(|s| s.trim().parse().ok()).collect();
                let fit = if v.len() == 4 { Some([v[0], v[1], v[2], v[3]]) } else { None };
                (a.to_string(), fit)
            }
            None => (raw, None),
        };
        let (raw, attach) = match raw.split_once('#') {
            Some((a, b)) => (a.to_string(), Some(b.to_string())),
            None => (raw, None),
        };
        let (raw, timeline) = match raw.split_once('^') {
            Some((a, b)) => (a.to_string(), Some(b.to_string())),
            None => (raw, None),
        };
        let (psb, motion) = match raw.split_once('@') {
            Some((a, b)) => (a.to_string(), b.to_string()),
            None => (raw, String::new()),
        };
        let ticks: f32 = std::env::var("E0_TICKS").ok().and_then(|v| v.parse().ok()).unwrap_or(0.0);
        parts.push(eluna_jni::render::PartSpec {
            psb,
            motion,
            tex: filtered[i + 1].clone(),
            attach,
            attach_xf: None,
            fit,
            timeline,
            vars: Vec::new(),
        });
        let _ = ticks;
        i += 2;
    }
    let ticks: f32 = std::env::var("E0_TICKS").ok().and_then(|v| v.parse().ok()).unwrap_or(0.0);
    let log = eluna_jni::render::export_geometry_here(parts, &out, ticks, None);
    println!("{log}");
    if log.contains("GEOM=OK") { 0 } else { 1 }
}
fn main() {
    let args: Vec<String> = std::env::args().collect();
    if args.len() >= 2 && args[1] == "sprites" {
        std::process::exit(sprites_cli(&args));
    }
    if args.len() >= 2 && args[1] == "icons" {
        if args.len() < 4 {
            eprintln!("usage: e0probe icons <psb> <icon,icon,...>");
            std::process::exit(2);
        }
        let path = args[2].clone();
        let want: Vec<String> = args[3].split(',').map(|s| s.trim().to_string()).collect();
        let r = eluna_jni::model::on_big_stack(move || {
            match eluna::EmoteRuntime::from_path(&path, eluna::EmoteLoadOptions::default()) {
                Ok(rt) => {
                    let mut out = String::new();
                    for (name, src) in rt.texture_sources().iter() {
                        for (iname, icon) in src.icons.iter() {
                            if want.iter().any(|w| w == iname) {
                                out.push_str(&format!(
                                    "{} tex={} icon={} l={} t={} w={} h={} ox={} oy={} res={}\n",
                                    name, src.name, iname, icon.left, icon.top, icon.width, icon.height,
                                    icon.origin_x, icon.origin_y, icon.resolution
                                ));
                            }
                        }
                    }
                    out
                }
                Err(e) => format!("ERROR {e}"),
            }
        });
        match r {
            Ok(s) => println!("{s}"),
            Err(e) => println!("ERROR {e}"),
        }
        return;
    }
    // vars <psb> [timeline]：打印运行时变量（找眨眼/表情的变量名）
    if args.len() >= 3 && args[1] == "vars" {
        let psb = &args[2];
        match eluna::EmoteRuntime::from_path(psb, eluna::EmoteLoadOptions::default()) {
            Ok(mut rt) => {
                if args.len() >= 4 {
                    let _ = rt.play_timeline(&args[3], eluna::TimelinePlayMode::LOOP);
                    if let Some(ticks) = args.get(4).and_then(|s| s.parse::<f32>().ok()) {
                        let _ = rt.progress_ticks(ticks);
                    }
                }
                let mut names: Vec<&str> = rt.variable_names().to_vec();
                names.sort();
                println!("vars={}", names.len());
                for n in names {
                    let v = rt.variable_value(n).unwrap_or(f32::NAN);
                    println!("  {n} = {v:.3}");
                }
            }
            Err(e) => println!("ERROR {e}"),
        }
        return;
    }
    if args.len() >= 2 && args[1] == "hits" {
        if args.len() < 3 {
            eprintln!("usage: e0probe hits <psb>");
            std::process::exit(2);
        }
        let path = args[2].clone();
        match eluna_jni::model::on_big_stack(move || eluna_jni::render::hit_zones(&path)) {
            Ok(s) => println!("{s}"),
            Err(e) => println!("ERROR {e}"),
        }
        return;
    }
    if args.len() >= 2 && args[1] == "layers" {
        std::process::exit(layers_cli(&args));
    }
    if args.len() >= 2 && args[1] == "geom" {
        std::process::exit(geom_cli(&args));
    }
    // geomseq <prefix> <count> <step> <scale> <psb>^timeline <tex> [psb^tl tex ...] --driver=psb|tl
    if args.len() >= 2 && args[1] == "geomseq" {
        let out_prefix = args[2].clone();
        let count: usize = args[3].parse().unwrap_or(12);
        let step: f32 = args[4].parse().unwrap_or(2.0);
        let mut parts: Vec<eluna_jni::render::PartSpec> = Vec::new();
        let mut driver: Option<(String, String)> = None;
        let mut i = 6;
        while i + 1 < args.len() {
            let raw = &args[i];
            let tex = args[i + 1].clone();
            i += 2;
            if raw.starts_with("--driver=") {
                if let Some((p, tl)) = raw["--driver=".len()..].split_once('|') {
                    driver = Some((p.to_string(), tl.to_string()));
                }
                continue;
            }
            let (raw2, timeline) = match raw.split_once('^') {
                Some((a, b)) => (a.to_string(), Some(b.to_string())),
                None => (raw.clone(), None),
            };
            let (psb, motion) = match raw2.split_once('#') {
                Some((a, b)) => (a.to_string(), b.to_string()),
                None => (raw2.clone(), String::new()),
            };
            parts.push(eluna_jni::render::PartSpec {
                psb, motion, tex, attach: None, attach_xf: None, fit: None, timeline, vars: Vec::new(),
            });
        }
        let log = eluna_jni::render::export_geometry_sequence_here(parts, &out_prefix, count, step, driver);
        println!("{log}");
        return;
    }
    if args.len() >= 2 && args[1] == "geomcheck" {
        // geomcheck <bin> <out.png> <tex0> [tex1 ...]
        let bin = args[2].clone();
        let out = args[3].clone();
        let texs: Vec<String> = args[4..].to_vec();
        let r = eluna_jni::model::on_big_stack(move || {
            eluna_jni::render::rasterize_geometry(&bin, &texs, &out)
        });
        match r {
            Ok(s) => println!("{s}"),
            Err(e) => println!("ERROR {e}"),
        }
        return;
    }
    if args.len() >= 2 && args[1] == "parts" {
        std::process::exit(render_parts_cli(&args));
    }
    if args.len() >= 2 && args[1] == "render" {
        if args.len() < 5 {
            eprintln!("usage: e0probe render <psb> <tex.png> <out.png> [motion] [ticks] [scale]");
            std::process::exit(2);
        }
        let psb = args[2].clone();
        let tex = args[3].clone();
        let out = args[4].clone();
        let motion = args.get(5).cloned().unwrap_or_default();
        let ticks: f32 = args.get(6).and_then(|s| s.parse().ok()).unwrap_or(0.0);
        let scale: f32 = args.get(7).and_then(|s| s.parse().ok()).unwrap_or(1.0);
        let log = eluna_jni::render::render_frame_here(&psb, &motion, ticks, &tex, &out, scale);
        println!("{log}");
        if log.contains("RENDER=OK") { println!("RESULT=PASS"); } else { println!("RESULT=FAIL"); std::process::exit(1); }
        return;
    }

    let Some(path) = args.get(1).cloned() else {
        eprintln!("usage: e0probe <model.psb> | render ... | parts ...");
        std::process::exit(2);
    };
    let out = eluna_jni::model::summarize_here(&path);
    println!("{out}");
    if out.contains("RUNTIME_LOAD=OK") { println!("RESULT=PASS"); } else { println!("RESULT=FAIL"); std::process::exit(1); }
}
