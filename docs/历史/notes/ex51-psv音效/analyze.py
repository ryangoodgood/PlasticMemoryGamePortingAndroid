# -*- coding: utf-8 -*-
import wave, struct, os, json, numpy as np
from PIL import Image, ImageDraw

ROOT = r"<工作区>"
W = os.path.join(ROOT, "_ex51")
names = ["cursor", "ok", "cancel"]
rows = []
for n in names:
    w = wave.open(os.path.join(ROOT, "Android", "src", "app", "src", "main", "assets", "sound", "sysse", n + ".wav"), "rb")
    sr = w.getframerate(); nf = w.getnframes()
    a = np.frombuffer(w.readframes(nf), dtype="<i2").astype(np.float64)
    w.close()
    # 谱心 & 主频（Hann 窗，整段）
    x = a * np.hanning(len(a))
    sp = np.abs(np.fft.rfft(x))
    fr = np.fft.rfftfreq(len(a), 1.0/sr)
    cent = float((sp*fr).sum()/max(sp.sum(), 1e-9))
    peakf = float(fr[int(np.argmax(sp[1:])+1)])
    # 包络：每 5 ms 的 RMS
    hop = int(sr*0.005)
    env = [float(np.sqrt((a[i:i+hop]**2).mean())) for i in range(0, len(a), hop)]
    t60 = next((i*0.005 for i,v in enumerate(env) if i > 2 and v < max(env)*0.05), None)
    rows.append((n, sr, len(a), len(a)/sr*1000, cent, peakf, max(env), t60, a))
    print("%-6s %dHz %d smp %7.2fms  谱心=%6.0fHz  主频=%6.0fHz  包络峰=%6.1f  衰减到5%%用时=%s ms"
          % (n, sr, len(a), len(a)/sr*1000, cent, peakf, max(env), None if t60 is None else round(t60*1000,1)))

# 画图：每行 波形 + 频谱
Wpx, ROWH, PAD = 900, 150, 18
img = Image.new("RGB", (Wpx, ROWH*len(rows)+PAD), "white")
d = ImageDraw.Draw(img)
for r,(n, sr, ns, ms, cent, peakf, env, t60, a) in enumerate(rows):
    y0 = r*ROWH + PAD//2
    d.text((4, y0-14), "%s  %.1f ms  %d Hz  peak=%.1f dBFS" % (n, ms, sr, 20*np.log10(np.abs(a).max()/32768)), fill="black")
    # 波形
    mid = y0 + 55
    h = 45
    step = max(1, ns//(Wpx-80))
    for x in range(Wpx-80):
        seg = a[x*step:(x+1)*step]
        if len(seg)==0: break
        lo, hi = seg.min(), seg.max()
        d.line([(40+x, mid - hi/32768*h), (40+x, mid - lo/32768*h)], fill=(60,120,200))
    d.line([(40, mid), (Wpx-40, mid)], fill=(200,200,200))
    # 频谱
    x2 = a * np.hanning(len(a))
    sp = np.abs(np.fft.rfft(x2)); fr = np.fft.rfftfreq(len(a), 1.0/sr)
    m = fr <= 8000
    spn = sp[m]/max(sp[m].max(),1e-9)
    for x in range(Wpx-80):
        i0 = int(x*len(spn)/(Wpx-80)); i1 = int((x+1)*len(spn)/(Wpx-80))
        v = spn[i0:i1+1].max() if i1 > i0 else spn[i0]
        d.line([(40+x, y0+ROWH-10), (40+x, y0+ROWH-10-v*40)], fill=(200,90,60))
    d.text((Wpx-78, y0+ROWH-16), "8k", fill="gray")
    d.text((40, y0+ROWH-26), "0", fill="gray")
img.save(os.path.join(W, "psv_sysse_check.png"))
print("png ->", os.path.join(W, "psv_sysse_check.png"))
