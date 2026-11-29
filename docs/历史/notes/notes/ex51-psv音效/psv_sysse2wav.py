# -*- coding: utf-8 -*-
"""
EX51: 把 PSV 的 syssearc（UI 音效 cursor/ok/cancel）从 sound_body.bin 里抽出来，解成 WAV。

结论（先看这里）：
  · sound_info.psb.m.json 里 syssearc = sound_body.bin[102436287, +37936]，内容是**一个 PSB 容器**
    （magic "PSB\0", ver 2, header 40B），不是裸 AT9 帧。
  · 该 PSB 里 4 个条目是 **PSV VAGp（HE-VAG ADPCM）**：0x30 字节头 + 16 字节/帧 ADPCM，
    48 kHz、单声道、28 样本/帧。名字在头的 +0x20（16 字节 ASCII）。
    ⇒ 这三个音效在 PSV 侧根本不是 ATRAC9，Atrac9.decode 吃不了（也不该吃）。
  · 作为回归，本脚本同时按 pm_bgm048/pm_bgm001 走一遍 ATRAC9 的封装路径
    （BGM 条目的 PSB 头 540 字节之后**已经是一整段 RIFF/WAVE + ATRAC9**，r i f f 偏移实测 = 540）。

用法: python psv_sysse2wav.py
"""
import json, os, struct, wave, math

ROOT = r"<工作区>"
PSV  = os.path.join(ROOT, "Android", "psv")
BODY = os.path.join(PSV, "sound_body.bin")
INFO = os.path.join(PSV, "sound_info.psb.m.json")
WORK = os.path.join(ROOT, "_ex51")
ASSET_WAV = os.path.join(ROOT, "Android", "src", "app", "src", "main", "assets", "sound", "sysse")
ASSET_VAG = os.path.join(ROOT, "Android", "assets", "sound", "sysse")
for d in (WORK, ASSET_WAV, ASSET_VAG):
    os.makedirs(d, exist_ok=True)

coefs = json.load(open(os.path.join(WORK, "hevag_coefs.json")))

def load_info():
    j = json.load(open(INFO, encoding="utf-8"))
    return {k.lower(): tuple(v) for k, v in j["file_info"].items()}

info = load_info()
body = open(BODY, "rb")

def slice_entry(name):
    off, ln = info[name.lower()]
    body.seek(off)
    return off, ln, body.read(ln)

# ---------------------------------------------------------------- A) ATRAC9 回归
def atrac9_params(buf, expect_riff_at=None):
    """完全照 atrac9_jni.cpp 的解析逻辑走一遍，返回参数；顺便校验 chunk 数学。"""
    ri = buf.find(b"RIFF")
    assert ri >= 0, "no RIFF"
    assert buf[ri+8:ri+12] == b"WAVE", "not WAVE"
    riff_size = struct.unpack_from("<I", buf, ri+4)[0]
    total = riff_size + 8
    if expect_riff_at is not None:
        assert ri == expect_riff_at, "riff at %d != %d" % (ri, expect_riff_at)
    p = ri + 12
    out = dict(riff_at=ri, riff_total=total, fmt=None, data_off=None, data_size=None, chunks=[])
    while p + 8 <= len(buf):
        cid = buf[p:p+4].decode("latin1")
        sz = struct.unpack_from("<I", buf, p+4)[0]
        b = p + 8
        out["chunks"].append((cid, sz))
        if cid == "fmt ":
            tag, ch = struct.unpack_from("<HH", buf, b)
            sr, avg, ba = struct.unpack_from("<I I H", buf, b+4)[0], struct.unpack_from("<I", buf, b+8)[0], struct.unpack_from("<H", buf, b+12)[0]
            bits = struct.unpack_from("<H", buf, b+14)[0]
            cb = struct.unpack_from("<H", buf, b+16)[0]
            ext = buf[b+18+22: b+18+22+12] if tag == 0xFFFE and sz >= 40 else b""
            out["fmt"] = dict(tag=tag, ch=ch, sr=sr, avg_bytes=avg, block_align=ba, bits=bits,
                              cbSize=cb, guid=buf[b+18+2+4:b+18+2+4+16].hex(), extradata=ext.hex())
        elif cid == "data":
            out["data_off"] = b
            out["data_size"] = sz
            break
        p = b + sz + (sz & 1)
    f = out["fmt"]
    out["frames"] = out["data_size"] // f["block_align"]
    out["samples"] = out["frames"] * 1024            # ATRAC9 每帧 1024 样本
    out["duration_s"] = out["samples"] / f["sr"]
    return out

print("=" * 78)
print("A) ATRAC9 回归（BGM：PSB 头 540B + 完整 RIFF/ATRAC9）")
print("=" * 78)
regress = {}
for nm, expect_total in (("pm_bgm001", 2454568), ("pm_bgm048", None), ("pm_bgm050", None)):
    off, ln, buf = slice_entry(nm)
    p = atrac9_params(buf, expect_riff_at=540)
    assert p["riff_total"] + p["riff_at"] == ln, "%s: %d+%d != %d" % (nm, p["riff_total"], p["riff_at"], ln)
    if expect_total is not None:
        assert p["riff_total"] == expect_total, "%s riff_total %d != %d" % (nm, p["riff_total"], expect_total)
    regress[nm] = p
    f = p["fmt"]
    print("  %-10s entry[%d,+%d]  riff@%d  tag=0x%04x ch=%d sr=%d blockAlign=%d ext=%s"
          % (nm, off, ln, p["riff_at"], f["tag"], f["ch"], f["sr"], f["block_align"], f["extradata"]))
    print("             data=%dB  frames=%d  samples=%d  %.2fs  chunks=%s"
          % (p["data_size"], p["frames"], p["samples"], p["duration_s"],
             ",".join("%s:%d" % c for c in p["chunks"])))
# pm_bgm048 落一份 .at9（= PSB 头之后那 1700648 字节，正好一整段 RIFF/ATRAC9）
off48, ln48, buf48 = slice_entry("pm_bgm048")
p48 = regress["pm_bgm048"]
at9 = buf48[p48["riff_at"]: p48["riff_at"] + p48["riff_total"]]
open(os.path.join(WORK, "pm_bgm048.at9"), "wb").write(at9)
print("  写出 %s (%d B) —— 与 pm_bgm001 的 on-device 日志 (riff@540, bytes=2454568) 同构" % (os.path.join("_ex51", "pm_bgm048.at9"), len(at9)))

# ---------------------------------------------------------------- B) syssearc
print()
print("=" * 78)
print("B) syssearc：PSB 容器里的 4 个 VAGp（HE-VAG）")
print("=" * 78)
off, ln, blob = slice_entry("syssearc")
print("  syssearc = sound_body.bin[%d, +%d]  magic=%r ver=%d hdr=%d chunks=%s"
      % (off, ln, blob[:4], struct.unpack_from("<I", blob, 4)[0], struct.unpack_from("<I", blob, 8)[0],
         struct.unpack_from("<7I", blob, 12)))

ents = []
pos = 0
while True:
    i = blob.find(b"VAGp", pos)
    if i < 0: break
    e = dict(off=i, data=i + 0x30,
             dsize=struct.unpack_from(">I", blob, i+0x0C)[0],
             rate =struct.unpack_from(">I", blob, i+0x10)[0],
             name =blob[i+0x20:i+0x30].split(b"\0")[0].decode("ascii"))
    assert e["data"] + e["dsize"] <= len(blob)
    ents.append(e); pos = i + 4
print("  条目:", ", ".join("%s(%dB)" % (e["name"], e["dsize"]) for e in ents))

def decode_hevag(data):
    """vgmstream psv_decoder.c: decode_hevag 的逐样本移植（28 样本 / 16 字节帧）。"""
    nf = len(data) // 16
    out = []
    h1 = h2 = h3 = h4 = 0
    for f in range(nf):
        fr = data[f*16: f*16+16]
        index = (fr[0] >> 4) & 0xF
        shift = fr[0] & 0xF
        index |= fr[1] & 0xF0
        flag = fr[1] & 0xF
        if index > 127: index = 0
        c = coefs[index]
        for i in range(28):
            s = 0
            if flag < 0x07:
                nb = fr[2 + (i >> 1)]
                code = ((nb >> 4) & 0xF) if (i & 1) else (nb & 0xF)
                if code >= 8: code -= 16
                code = (code << 12) >> shift
                s = int(code + (h1*c[0] + h2*c[1] + h3*c[2] + h4*c[3]))
            out.append(max(-32768, min(32767, s)))
            h4, h3, h2, h1 = h3, h2, h1, s
    return out

def stats(pcm):
    n = len(pcm)
    peak = max(abs(v) for v in pcm)
    rms = math.sqrt(sum(v*v for v in pcm) / n)
    db = lambda x: 20 * math.log10(x / 32768.0) if x > 0 else -999
    return peak, rms, db(peak), db(rms)

WANT = [("cursor", "PMSE_Z003_Cursor"), ("ok", "PMSE_Z001_OK"),
        ("cancel", "PMSE_Z002_Cancel"), ("curtain", "PMSE_Z006_okigae")]
params = {}
for e in ents:
    pcm = decode_hevag(blob[e["data"]: e["data"] + e["dsize"]])
    peak, rms, pk_db, rms_db = stats(pcm)
    e.update(samples=len(pcm), frames=len(pcm)//28, dur_s=len(pcm)/e["rate"],
             peak=peak, rms=rms, peak_dbfs=pk_db, rms_dbfs=rms_db, pcm=pcm)
    print("  %-16s %6dB  %4d 帧  %5d 样本  %6.2f ms  peak=%5d(%5.1f dB)  RMS=%5.0f(%5.1f dB)"
          % (e["name"], e["dsize"], e["frames"], e["samples"], e["dur_s"]*1000, peak, pk_db, rms, rms_db))

print()
print("  名字映射 + 落盘：")
for short, psbname in WANT:
    e = next(x for x in ents if x["name"] == psbname)
    wavp = os.path.join(ASSET_WAV, short + ".wav")
    w = wave.open(wavp, "wb")
    w.setnchannels(1); w.setsampwidth(2); w.setframerate(e["rate"])
    w.writeframes(struct.pack("<%dh" % len(e["pcm"]), *e["pcm"]))
    w.close()
    vagp = os.path.join(ASSET_VAG, short + ".vag")
    open(vagp, "wb").write(blob[e["off"]: e["data"] + e["dsize"]])
    prev = os.path.join(WORK, "preview_" + short + ".wav")
    open(prev, "wb").write(open(wavp, "rb").read())
    params[short] = dict(psv_name=psbname, sound_body_off=off + e["off"], vag_data_off=off + e["data"],
                         vag_bytes=e["dsize"], frames=e["frames"], samples=e["samples"], rate=e["rate"],
                         channels=1, dur_ms=round(e["dur_s"]*1000, 2), peak=e["peak"], rms=round(e["rms"], 1),
                         peak_dbfs=round(e["peak_dbfs"], 1), rms_dbfs=round(e["rms_dbfs"], 1),
                         wav=os.path.relpath(wavp, ROOT), wav_bytes=os.path.getsize(wavp),
                         vag=os.path.relpath(vagp, ROOT), preview=os.path.relpath(prev, ROOT))
    print("    %-6s <- %-16s  %s (%d B)   %s (%d B)"
          % (short, psbname, os.path.basename(wavp), os.path.getsize(wavp), os.path.basename(vagp), e["dsize"]))

# 读回校验（照 MainActivity.loadSysSeWav 的规则：fmt=1 / 16bit）
print()
print("  读回校验（loadSysSeWav 规则 fmt=1 & 16bit）：")
for short, _ in WANT:
    w = wave.open(os.path.join(ASSET_WAV, short + ".wav"), "rb")
    ok = (w.getnchannels() in (1, 2) and w.getsampwidth() == 2)
    print("    %-6s ch=%d width=%d sr=%d frames=%d -> %s"
          % (short, w.getnchannels(), w.getsampwidth()*8, w.getframerate(), w.getnframes(), "OK" if ok else "BAD"))
    w.close()

json.dump(dict(regress=regress, sysse=params), open(os.path.join(WORK, "psv_sysse_params.json"), "w", encoding="utf-8"),
          ensure_ascii=False, indent=1)
json.dump(params, open(os.path.join(ASSET_VAG, "psv_sysse.json"), "w", encoding="utf-8"), ensure_ascii=False, indent=1)
print("\n参数表: _ex51/psv_sysse_params.json ；随包索引: Android/assets/sound/sysse/psv_sysse.json")
