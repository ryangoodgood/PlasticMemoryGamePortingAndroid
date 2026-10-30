//! eluna 的 Android JNI 薄壳。
//!
//! 只做一件事：把「解析一个 PSB 并返回摘要」暴露给 Kotlin，且强制在大栈线程上执行
//! （层树深度 29，默认 1 MB 栈会 overflow；Android 的 JNI 线程栈更小）。
//!
//! Kotlin 侧对应 com.plamemo.player.EmoteNative。

pub mod model;
pub mod render;

/// 解析 PSB（normalize + parse），命令行与后续 API 共用。
pub fn parse_psb(data: &[u8]) -> Result<(Vec<u8>, eluna::PsbFile), String> {
    eluna::PsbFile::parse_normalized(data, &eluna::PsbNormalizeOptions::default())
        .map_err(|e| format!("{e}"))
}

use jni::objects::{JClass, JString};
use jni::sys::jstring;
use jni::JNIEnv;

fn to_jstring(env: &mut JNIEnv<'_>, s: String) -> jstring {
    match env.new_string(s) {
        Ok(js) => js.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}

/// EmoteNative.parseModel(path: String): String
#[no_mangle]
pub extern "system" fn Java_com_plamemo_player_EmoteNative_parseModel<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    path: JString<'local>,
) -> jstring {
    let path: String = match env.get_string(&path) {
        Ok(p) => p.into(),
        Err(e) => return to_jstring(&mut env, format!("ERROR jstring: {e}")),
    };
    // catch_unwind：panic 不能带崩整个 App
    let result = std::panic::catch_unwind(|| model::summarize_here(&path))
        .unwrap_or_else(|_| "ERROR panic while parsing".to_string());
    to_jstring(&mut env, result)
}

/// EmoteNative.renderFrame(psb, motion, ticks, texPng, outPng, scale): String
///
/// 软件光栅一帧到 PNG（E2a：先把「模型+纹理+变换」验对，再谈实时）。
#[no_mangle]
pub extern "system" fn Java_com_plamemo_player_EmoteNative_renderFrame<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    psb: JString<'local>,
    motion: JString<'local>,
    ticks: jni::sys::jfloat,
    tex_png: JString<'local>,
    out_png: JString<'local>,
    scale: jni::sys::jfloat,
) -> jstring {
    let psb: String = match env.get_string(&psb) { Ok(s) => s.into(), Err(e) => return to_jstring(&mut env, format!("ERROR psb arg: {e}")) };
    let motion: String = match env.get_string(&motion) { Ok(s) => s.into(), Err(e) => return to_jstring(&mut env, format!("ERROR motion arg: {e}")) };
    let tex: String = match env.get_string(&tex_png) { Ok(s) => s.into(), Err(e) => return to_jstring(&mut env, format!("ERROR tex arg: {e}")) };
    let out: String = match env.get_string(&out_png) { Ok(s) => s.into(), Err(e) => return to_jstring(&mut env, format!("ERROR out arg: {e}")) };
    let result = std::panic::catch_unwind(|| {
        render::render_frame_here(&psb, &motion, ticks, &tex, &out, scale)
    })
    .unwrap_or_else(|_| "ERROR panic while rendering".to_string());
    to_jstring(&mut env, result)
}

/// EmoteNative.renderCharacter(bodyPsb, headPsb, bodyTex, headTex, outPng, scale): String
///
/// 把「体のみ + 頭のみ」合成成一张 PNG（skinship 用）。Kotlin 侧用 BitmapFactory 读。
#[no_mangle]
pub extern "system" fn Java_com_plamemo_player_EmoteNative_renderCharacter<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    body_psb: JString<'local>,
    head_psb: JString<'local>,
    body_tex: JString<'local>,
    head_tex: JString<'local>,
    out_png: JString<'local>,
    scale: jni::sys::jfloat,
    ticks: jni::sys::jfloat,
    timeline: JString<'local>,
    timeline_head: JString<'local>,
    driver_psb: JString<'local>,
    driver_timeline: JString<'local>,
    diff_psb: JString<'local>,
    diff_tex: JString<'local>,
    vars_spec: JString<'local>,
) -> jstring {
    let get = |env: &mut JNIEnv<'local>, s: &JString<'local>, tag: &str| -> Result<String, String> {
        env.get_string(s).map(|v| v.into()).map_err(|e| format!("ERROR {tag}: {e}"))
    };
    let body = match get(&mut env, &body_psb, "body") { Ok(v) => v, Err(e) => return to_jstring(&mut env, e) };
    let head = match get(&mut env, &head_psb, "head") { Ok(v) => v, Err(e) => return to_jstring(&mut env, e) };
    let btex = match get(&mut env, &body_tex, "bodyTex") { Ok(v) => v, Err(e) => return to_jstring(&mut env, e) };
    let htex = match get(&mut env, &head_tex, "headTex") { Ok(v) => v, Err(e) => return to_jstring(&mut env, e) };
    let out = match get(&mut env, &out_png, "out") { Ok(v) => v, Err(e) => return to_jstring(&mut env, e) };
    let timeline_s = match get(&mut env, &timeline, "timeline") { Ok(v) => v, Err(e) => return to_jstring(&mut env, e) };
    let timeline: Option<String> = if timeline_s.is_empty() { None } else { Some(timeline_s) };
    let timeline_head_s = match get(&mut env, &timeline_head, "timelineHead") { Ok(v) => v, Err(e) => return to_jstring(&mut env, e) };
    let timeline_head: Option<String> = if timeline_head_s.is_empty() { None } else { Some(timeline_head_s) };
    let driver_psb_s = match get(&mut env, &driver_psb, "driverPsb") { Ok(v) => v, Err(e) => return to_jstring(&mut env, e) };
    let driver_tl_s = match get(&mut env, &driver_timeline, "driverTimeline") { Ok(v) => v, Err(e) => return to_jstring(&mut env, e) };
    let driver: Option<String> = if driver_psb_s.is_empty() { None } else { Some(driver_psb_s) };
    let diff_psb_s = match get(&mut env, &diff_psb, "diffPsb") { Ok(v) => v, Err(e) => return to_jstring(&mut env, e) };
    let diff_tex_s = match get(&mut env, &diff_tex, "diffTex") { Ok(v) => v, Err(e) => return to_jstring(&mut env, e) };
    let vars_s = match get(&mut env, &vars_spec, "vars") { Ok(v) => v, Err(e) => return to_jstring(&mut env, e) };
    let vars_vec = render::parse_part_vars(&vars_s);
    let result = std::panic::catch_unwind(|| {
        let mut parts = vec![
            render::PartSpec { psb: body, motion: String::new(), tex: btex, attach: None, attach_xf: None, fit: None, timeline: timeline.clone(), vars: vars_vec.clone() },
            render::PartSpec {
                psb: head,
                motion: String::new(),
                tex: htex,
                // 数据挂点：头挂在 body 的 頭部全体変形（pos -183.6,-796.6 + -6°），不再手填常数
                // 挂到身体的实时骨架（世界变换由 eluna 算好），姿态变了头会跟着变
                attach: Some("頭部全体変形".to_string()),
                attach_xf: None,
                fit: None,
                timeline: timeline_head.clone(),
                vars: vars_vec.clone(),
            },
        ];
        // 頭部差分：脸部皮肤/腮红等，缺了它脸上会有一道暗带（用官方驱动验证过）
        if !diff_psb_s.is_empty() && !diff_tex_s.is_empty() {
            parts.push(render::PartSpec {
                psb: diff_psb_s.clone(),
                motion: String::new(),
                tex: diff_tex_s.clone(),
                attach: Some("頭部全体変形".to_string()),
                attach_xf: None,
                // diff 挂在 head 空间的「首傾き設定」= (0, 348)
                fit: Some([1.0, 1.0, 0.0, 348.0]),
                timeline: None,
                vars: vars_vec.clone(),
            });
        }
        render::render_parts_here(parts, &out, scale, ticks, driver.map(|d| (d, driver_tl_s)))
    })
    .unwrap_or_else(|_| "ERROR panic while rendering character".to_string());
    to_jstring(&mut env, result)
}

/// EmoteNative.abi(): String —— 确认加载到的是哪个架构的 so（排查用）。
#[no_mangle]
pub extern "system" fn Java_com_plamemo_player_EmoteNative_abi<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
) -> jstring {
    let s = format!(
        "arch={} os={} big_stack_mb={}",
        std::env::consts::ARCH,
        std::env::consts::OS,
        model::BIG_STACK_BYTES / (1024 * 1024)
    );
    to_jstring(&mut env, s)
}
