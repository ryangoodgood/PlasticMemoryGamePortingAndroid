//! E0/E1 的模型解析摘要：给 JNI 和命令行探针共用。
//!
//! 全部逻辑都是「读一个 PSB -> 打印可对账的数字」，不含任何渲染。

use eluna::{
    collect_emote_runtime_pipeline, collect_emote_timelines, collect_emote_variables,
    normalize_psb_input, EmoteLoadOptions, EmoteRuntime, PsbFile, PsbNormalizeOptions, PsbValue,
};
use std::collections::BTreeMap;
use std::fmt::Write as _;

/// 层树深度实测 29（全身変形基礎 一条链 320 层），默认 1 MB 栈会在
/// EmoteRuntime::from_path 里直接 overflow。Android 的 JNI 线程栈更小，
/// 所以所有加载都必须走这个 64 MB 栈的线程。
pub const BIG_STACK_BYTES: usize = 64 * 1024 * 1024;

/// 在 64 MB 栈的线程上跑 f 并等它结束。
/// 常驻大栈线程池。
///
/// 之前每次调用都 `spawn` 一个新线程：线程里的 thread_local 缓存（解析后的 PSB，9~17 MB）、
/// 以及 glibc 给新线程分配的 malloc arena 都不会及时归还 —— 实测每进出一次房间 PSS 涨 ~139 MB。
/// 改成固定 4 个 64 MB 栈的常驻线程轮转派活，线程复用后缓存也复用。
type Job = Box<dyn FnOnce() + Send + 'static>;

fn pool() -> &'static Vec<std::sync::mpsc::Sender<Job>> {
    static POOL: std::sync::OnceLock<Vec<std::sync::mpsc::Sender<Job>>> = std::sync::OnceLock::new();
    POOL.get_or_init(|| {
        let mut v = Vec::new();
        for _ in 0..4 {
            let (tx, rx) = std::sync::mpsc::channel::<Job>();
            std::thread::Builder::new()
                .stack_size(BIG_STACK_BYTES)
                .spawn(move || {
                    while let Ok(job) = rx.recv() {
                        let _ = std::panic::catch_unwind(std::panic::AssertUnwindSafe(job));
                    }
                })
                .expect("spawn big-stack worker");
            v.push(tx);
        }
        v
    })
}

static POOL_RR: std::sync::atomic::AtomicUsize = std::sync::atomic::AtomicUsize::new(0);

pub fn on_big_stack<F, R>(f: F) -> Result<R, String>
where
    F: FnOnce() -> R + Send + 'static,
    R: Send + 'static,
{
    let (rtx, rrx) = std::sync::mpsc::sync_channel::<Result<R, String>>(0);
    let idx = POOL_RR.fetch_add(1, std::sync::atomic::Ordering::Relaxed) % pool().len();
    let job: Job = Box::new(move || {
        let out = std::panic::catch_unwind(std::panic::AssertUnwindSafe(f));
        let _ = rtx.send(out.map_err(|_| "panic in worker".to_string()));
    });
    pool()[idx].send(job).map_err(|e| format!("pool send: {e}"))?;
    rrx.recv().map_err(|e| format!("pool recv: {e}"))?
}

#[derive(Default)]
struct Stats {
    layers: usize,
    depth_max: usize,
    frames: usize,
    mesh_frames: usize,
    types: BTreeMap<String, usize>,
    content_keys: BTreeMap<String, usize>,
}

fn field<'a>(fields: &'a [(String, PsbValue)], key: &str) -> Option<&'a PsbValue> {
    fields.iter().find(|(k, _)| k == key).map(|(_, v)| v)
}

fn walk_layer(v: &PsbValue, depth: usize, s: &mut Stats) {
    let Some(fields) = v.as_object() else { return };
    s.layers += 1;
    if depth > s.depth_max {
        s.depth_max = depth;
    }
    let ty = field(fields, "type").and_then(|x| x.as_i64()).unwrap_or(-1);
    *s.types.entry(ty.to_string()).or_default() += 1;

    if let Some(list) = field(fields, "frameList").and_then(|x| x.as_list()) {
        for fr in list {
            s.frames += 1;
            let Some(ff) = fr.as_object() else { continue };
            let Some(cf) = field(ff, "content").and_then(|x| x.as_object()) else {
                continue;
            };
            for (k, _) in cf {
                *s.content_keys.entry(k.clone()).or_default() += 1;
                if k == "mesh" {
                    s.mesh_frames += 1;
                }
            }
        }
    }
    if let Some(list) = field(fields, "children").and_then(|x| x.as_list()) {
        for c in list {
            walk_layer(c, depth + 1, s);
        }
    }
}

/// 解析一个 PSB 并返回多行摘要（含 E0 对账用的全部数字）。
pub fn summarize(path: &str) -> String {
    let mut out = String::new();
    let _ = writeln!(out, "file={path}");

    let data = match std::fs::read(path) {
        Ok(d) => d,
        Err(e) => return format!("{out}ERROR read: {e}"),
    };
    let _ = writeln!(out, "bytes={}", data.len());

    let norm = match normalize_psb_input(&data, &PsbNormalizeOptions::default()) {
        Ok(n) => n,
        Err(e) => return format!("{out}ERROR normalize: {e}"),
    };
    let _ = writeln!(out, "normalized={}", norm.len());

    let psb = match PsbFile::parse(&norm) {
        Ok(p) => p,
        Err(e) => return format!("{out}ERROR parse: {e}"),
    };
    let _ = writeln!(
        out,
        "psb_version={} encrypted={} names={} strings={} resources={}",
        psb.version,
        psb.encrypted,
        psb.names.len(),
        psb.strings.len(),
        psb.resources.len()
    );

    let mut st = Stats::default();
    if let Some(root) = psb.root.as_object() {
        if let Some(obj) = field(root, "object").and_then(|x| x.as_object()) {
            for (part, pv) in obj {
                let Some(pf) = pv.as_object() else { continue };
                let Some(motion) = field(pf, "motion").and_then(|x| x.as_object()) else {
                    continue;
                };
                for (label, mv) in motion {
                    let Some(mf) = mv.as_object() else { continue };
                    let before = st.layers;
                    if let Some(list) = field(mf, "layer").and_then(|x| x.as_list()) {
                        for l in list {
                            walk_layer(l, 1, &mut st);
                        }
                    }
                    let _ = writeln!(out, "motion[{part}/{label}] layers={}", st.layers - before);
                }
            }
        }
    }
    let _ = writeln!(out, "layers={}", st.layers);
    let _ = writeln!(out, "depth={}", st.depth_max);
    let _ = writeln!(out, "frames={}", st.frames);
    let _ = writeln!(out, "mesh_frames={}", st.mesh_frames);
    let _ = writeln!(out, "types={:?}", st.types);
    let _ = writeln!(out, "content_keys={:?}", st.content_keys);

    let tls = collect_emote_timelines(&psb);
    let real = tls.iter().filter(|t| !t.name.starts_with("-----")).count();
    let _ = writeln!(out, "timelines={} timelines_real={real}", tls.len());
    let vars = collect_emote_variables(&psb);
    let _ = writeln!(out, "variables={}", vars.len());

    let pipe = collect_emote_runtime_pipeline(&psb);
    let _ = writeln!(
        out,
        "controls: selector={} clamp={} loop={} mirror={} stereovision={} transition={} physics={} parts={} eye={} eyebrow={} mouth={} unsupported={:?}",
        pipe.selector_controls.len(),
        pipe.clamp_controls.len(),
        pipe.loop_controls.len(),
        pipe.mirror_control.is_some(),
        pipe.stereovision_control.is_some(),
        pipe.transition_controls.len(),
        pipe.physics_controls.len(),
        pipe.parts_controls.len(),
        pipe.eye_controls.len(),
        pipe.eyebrow_controls.len(),
        pipe.mouth_controls.len(),
        pipe.unsupported_fields
    );

    match EmoteRuntime::from_path(path, EmoteLoadOptions::default()) {
        Ok(mut rt) => {
            let motions = rt.motion_names().unwrap_or_default();
            let _ = writeln!(out, "runtime motions={} {:?}", motions.len(), motions);
            let _ = writeln!(out, "runtime timelines={}", rt.timeline_names().len());
            let _ = writeln!(out, "runtime vars={}", rt.variable_names().len());
            let _ = rt.progress_seconds(0.5);
            let _ = writeln!(out, "state head_UD={}", rt.state_value("head_UD"));
            let _ = writeln!(out, "RUNTIME_LOAD=OK");
        }
        Err(e) => {
            let _ = writeln!(out, "RUNTIME_LOAD=ERR {e}");
        }
    }
    out
}

/// summarize 的大栈版本：JNI 与命令行都用这个入口。
pub fn summarize_here(path: &str) -> String {
    let owned = path.to_string();
    match on_big_stack(move || summarize(&owned)) {
        Ok(s) => s,
        Err(e) => format!("ERROR big stack: {e}"),
    }
}
