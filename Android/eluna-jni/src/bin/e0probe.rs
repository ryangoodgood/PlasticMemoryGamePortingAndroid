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
    let mut parts = Vec::new();
    let mut i = 4;
    while i + 1 < args.len() {
        let (psb, motion) = match args[i].split_once('@') {
            Some((p, m)) => (p.to_string(), m.to_string()),
            None => (args[i].clone(), String::new()),
        };
        parts.push(eluna_jni::render::PartSpec { psb, motion, tex: args[i + 1].clone() });
        i += 2;
    }
    let log = eluna_jni::render::render_parts_here(parts, &out, scale);
    println!("{log}");
    if log.contains("RENDER=OK") { println!("RESULT=PASS"); 0 } else { println!("RESULT=FAIL"); 1 }
}

fn main() {
    let args: Vec<String> = std::env::args().collect();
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
