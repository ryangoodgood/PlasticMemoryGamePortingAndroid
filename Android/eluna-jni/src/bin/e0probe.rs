//! 命令行探针：在设备上用 adb shell 直接验证 arm64 版 eluna。
//!
//! 用法：e0probe <model.psb>

fn main() {
    let Some(path) = std::env::args().nth(1) else {
        eprintln!("usage: e0probe <model.psb>");
        std::process::exit(2);
    };
    let out = eluna_jni::model::summarize_here(&path);
    println!("{out}");
    if out.contains("RUNTIME_LOAD=OK") {
        println!("RESULT=PASS");
    } else {
        println!("RESULT=FAIL");
        std::process::exit(1);
    }
}
