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
