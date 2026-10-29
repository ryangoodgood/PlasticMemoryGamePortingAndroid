//! eluna 的 Android JNI 薄壳。
//!
//! 只做一件事：把「解析一个 PSB 并返回摘要」暴露给 Kotlin，且强制在大栈线程上执行
//! （层树深度 29，默认 1 MB 栈会 overflow；Android 的 JNI 线程栈更小）。
//!
//! Kotlin 侧对应 com.plamemo.player.EmoteNative。

pub mod model;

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
