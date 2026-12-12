// hifi/build_single.js v2 —— 「角色页 + 引擎 + 15 套模型 + 台词 + 语音」打包成单个 .html
// 用法：
//   node hifi/build_single.js                        # 15 套全带 + 99 条语音（gzip 内嵌，约 55 MB）
//   node hifi/build_single.js --suits=af --voices=none
//   node hifi/build_single.js --suits=ab,ac --voices=12 --out=hifi/a.html
// 原理：PSB 里是未压缩像素数据，gzip 后只剩 5~12% ⇒ 15 套 259 MB 压完约 20 MB。
// 运行时 DecompressionStream('gzip') 解压成 Blob URL，再喂给引擎的 XHR/fetch（file:// 也能跑）。
const fs = require('fs');
const path = require('path');
const zlib = require('zlib');

const WEB = __dirname;
const A = path.resolve(WEB, '..', 'transplant', 'Android', 'assets_eluna', 'webgl');
function arg(name, def) {
  const p = process.argv.find(function (a) { return a.startsWith('--' + name + '='); });
  return p ? p.split('=').slice(1).join('=') : def;
}
const SUITS = arg('suits', 'all');
const VOICES = arg('voices', 'all');
const OUT = path.resolve(WEB, arg('out', 'skinship_single.html'));
function mb(n) { return (n / 1048576).toFixed(1); }
const ALL = ['aa','ab','ac','ad','ae','af','ag','ah','ai','aj','ak','al','am','ao','an'];

// 语音是 48kHz/16bit/mono PCM WAV；内嵌前按整数倍降采样（默认 16kHz），体积降到 1/3，语音完全够用。
// 默认 24kHz：比 8kHz 好听很多（语音带宽 12kHz），体积又可接受；--voice-rate=48000 就是原始 PCM。
const VOICE_RATE = parseInt(arg('voice-rate', '24000'), 10) || 24000;
function downsampleWav(buf, targetRate) {
  if (buf.length < 44 || buf.toString('ascii', 0, 4) !== 'RIFF') return buf;
  const fmt = buf.readUInt16LE(20), ch = buf.readUInt16LE(22), rate = buf.readUInt32LE(24);
  const bits = buf.readUInt16LE(34);
  if (fmt !== 1 || ch !== 1 || bits !== 16 || !rate || targetRate >= rate) return buf;
  const factor = Math.round(rate / targetRate);
  if (factor < 2) return buf;
  const srcN = Math.floor((buf.length - 44) / 2);
  const n = Math.floor(srcN / factor);
  const out = Buffer.alloc(44 + n * 2);
  buf.copy(out, 0, 0, 44);
  out.writeUInt32LE(36 + n * 2, 4);
  out.writeUInt32LE(targetRate, 24);
  out.writeUInt32LE(targetRate * 2, 28);
  out.writeUInt32LE(36 + n * 2 - 36, 40);
  // 居中窗（长度 2*factor）求和再取均值：比直接 factor 点抽样少一点混叠，高频损失可接受
  const win = factor * 2;
  for (let i = 0; i < n; i++) {
    const c = i * factor + (factor >> 1);
    let s = 0, cnt = 0;
    for (let k = c - win / 2; k < c + win / 2; k++) {
      if (k < 0 || k >= srcN) continue;
      s += buf.readInt16LE(44 + k * 2); cnt++;
    }
    out.writeInt16LE(Math.max(-32768, Math.min(32767, Math.round(s / Math.max(1, cnt)))), 44 + i * 2);
  }
  return out;
}

// ---------- 1) 读页面并拆脚本 ----------
let page = fs.readFileSync(path.join(A, 'index.html'), 'utf8');
const driver = fs.readFileSync(path.join(A, 'driver', 'FreeMoteDriver.js'), 'utf8');
const player = fs.readFileSync(path.join(A, 'driver', 'emoteplayer.js'), 'utf8');

let p = page;
p = p.replace(/<script src="driver\/FreeMoteDriver\.js"><\/script>\s*/, '');
p = p.replace(/<script src="driver\/emoteplayer\.js"><\/script>\s*/, '');
let emoteCfg = '';
p = p.replace(/<script>var EmoteModule[\s\S]*?<\/script>\s*/, function (m) { emoteCfg = m; return ''; });
let bigScript = '';
const mBig = p.match(/<script>([\s\S]*)<\/script>\s*<\/body>/);
if (mBig) { bigScript = mBig[1]; p = p.replace(mBig[0], '</body>'); }
// qs() 定义在 bigScript 里（不是页面 HTML 里）⇒ 补丁要打在 bigScript 上
bigScript = bigScript.replace('function qs(k, d){', 'function qs(k, d){ if (window.__QS && window.__QS[k] !== undefined) return window.__QS[k];');
p = p.replace('<body onload="start()">', '<body>');
p = p.replace('function qs(k, d){', 'function qs(k, d){ if (window.__QS && window.__QS[k] !== undefined) return window.__QS[k];');

// ---------- 2) 模型/数据（gzip + base64）----------
const suitList = SUITS === 'all' ? ALL.slice() : SUITS.split(',').map(function (s) { return s.trim(); }).filter(Boolean);
const assets = {};
let rawBytes = 0, gzBytes = 0;
function addAsset(url, file) {
  const b = fs.readFileSync(file);
  const g = zlib.gzipSync(b, { level: 9 });
  rawBytes += b.length; gzBytes += g.length;
  assets[url] = g.toString('base64');
}
const ems4 = path.join(A, 'data', 'ems4');
addAsset('data/ems4/driver_ems.psb', path.join(ems4, 'driver_ems.psb'));
// 页面默认请求 body_ems/head_ems/diff_ems：aa 用通用文件，否则用列表里第一套
const hasAa = suitList.indexOf('aa') >= 0;
const first = hasAa ? null : (suitList[0] || 'af');
function src(name, part) { return path.join(ems4, (first === null ? '' : first + '_') + part + '_ems.psb'); }
addAsset('data/ems4/body_ems.psb', src('', 'body'));
addAsset('data/ems4/head_ems.psb', src('', 'head'));
addAsset('data/ems4/diff_ems.psb', src('', 'diff'));
for (const s of suitList) {
  if (s === 'aa') continue;   // aa = 默认私服，数据里没有 aa_*，对应通用的 body_ems/head_ems/diff_ems
  for (const part of ['body', 'head', 'diff']) {
    const f = path.join(ems4, s + '_' + part + '_ems.psb');
    if (fs.existsSync(f)) addAsset('data/ems4/' + s + '_' + part + '_ems.psb', f);
  }
}
addAsset('data/isla_timeline.json', path.join(A, 'data', 'isla_timeline.json'));
addAsset('data/curtain.png', path.join(A, 'data', 'curtain.png'));

// ---------- 3) 台词/口型/命中 ----------
const EMBED = {};
[['data/skinship_text.json', 'skinship_text.json'],
 ['data/skinship_lot.json', 'skinship_lot.json'],
 ['data/skinship_mouth.json', 'skinship_mouth.json'],
 ['data/hit_zones.json', 'hit_zones.json']].forEach(function (pair) {
  EMBED[pair[0]] = JSON.parse(fs.readFileSync(path.join(WEB, 'data', pair[1]), 'utf8'));
});

// ---------- 4) 语音（gzip）----------
const voiceMap = JSON.parse(fs.readFileSync(path.join(WEB, 'data', 'voice_map.json'), 'utf8'));
let voiceIds = Object.keys(voiceMap);
if (VOICES === 'none') voiceIds = [];
else if (VOICES !== 'all') voiceIds = voiceIds.slice(0, parseInt(VOICES, 10) || 12);
const voices = {};
let vRaw = 0, vGz = 0;
voiceIds.forEach(function (id) {
  const f = path.join(WEB, voiceMap[id]);
  if (!fs.existsSync(f)) return;
  const b = downsampleWav(fs.readFileSync(f), VOICE_RATE);
  const g = zlib.gzipSync(b, { level: 9 });
  vRaw += b.length; vGz += g.length;
  voices[id] = g.toString('base64');
});

// ---------- 5) 组装 ----------
const uiSrc = fs.readFileSync(path.join(WEB, 'ui.js'), 'utf8');
const dlgSrc = fs.readFileSync(path.join(WEB, 'dialog.js'), 'utf8');

// 把一段 JS 源码变成安全的字符串字面量：必须转义 </script（否则内联 script 会提前结束）
function jsLit(code) { return JSON.stringify(code).split('</').join('<\\/'); }

const boot = '<script>\n' +
'window.__SUITS_AVAILABLE = ' + JSON.stringify(suitList) + ';\n' +
'var __portrait = (window.screen && screen.height > screen.width) || window.innerHeight > window.innerWidth;\n' +
'window.__QS = { s: __portrait ? "0.95" : "0.72", dx: "0", dy: __portrait ? "110" : "205", tier: "0", loop: "1", pf: "0", blink: "0", rot: "1" };\n' +
'window.__EMBED__ = ' + JSON.stringify(EMBED) + ';\n' +
'var __RAW_ASSETS = ' + JSON.stringify(assets) + ';\n' +
'var __VOICES_GZ = ' + JSON.stringify(voices) + ';\n' +
'var __blobs = {};\n' +
'function __b64u8(b64){ var bin = atob(b64), n = bin.length, u = new Uint8Array(n); for (var i=0;i<n;i++) u[i]=bin.charCodeAt(i); return u; }\n' +
'function __gunzip(u8){\n' +
'  if (typeof DecompressionStream === "undefined") return Promise.reject(new Error("浏览器不支持 DecompressionStream（需要 Chrome 80+）"));\n' +
'  var ds = new DecompressionStream("gzip");\n' +
'  return new Response(new Blob([u8]).stream().pipeThrough(ds)).arrayBuffer().then(function(ab){ return new Uint8Array(ab); });\n' +
'}\n' +
'function __assetBlobUrl(key){\n' +
'  var b64 = __RAW_ASSETS[key];\n' +
'  if (!b64) return Promise.resolve(null);\n' +
'  return __gunzip(__b64u8(b64)).then(function(u8){\n' +
'    var url = URL.createObjectURL(new Blob([u8], { type: "application/octet-stream" }));\n' +
'    __blobs[key] = url; return url;\n' +
'  });\n' +
'}\n' +
'(function(){\n' +
'  function findKey(url){\n' +
'    if (!url) return null;\n' +
'    var raw = String(url);\n' +
'    raw = raw.split("aa_body_ems.psb").join("body_ems.psb").split("aa_head_ems.psb").join("head_ems.psb").split("aa_diff_ems.psb").join("diff_ems.psb");\n' +
'    var u = raw.replace(/^(\\.\\/|file:\\/\\/[^/]*\\/|https?:\\/\\/[^/]*\\/)/, "");\n' +
'    var base = u.split("?")[0].split("#")[0];\n' +
'    for (var k in __RAW_ASSETS) { var kb = k.split("/").pop(); if (base === k || base === kb || base.slice(-(kb.length + 1)) === "/" + kb) return k; }\n' +
'    return null;\n' +
'  }\n' +
'  var XO = XMLHttpRequest.prototype.open;\n' +
'  XMLHttpRequest.prototype.open = function(m, u){\n' +
'    var key = findKey(u), arr = Array.prototype.slice.call(arguments);\n' +
'    if (key && __blobs[key]) arr[1] = __blobs[key];\n' +
'    else if (key) arr[1] = "data:application/octet-stream;base64," + (__RAW_ASSETS[key] || "");\n' +
'    return XO.apply(this, arr);\n' +
'  };\n' +
'  var F = window.fetch;\n' +
'  if (F) window.fetch = function(u, o){\n' +
'    var key = findKey(typeof u === "string" ? u : (u && u.url));\n' +
'    if (key && __blobs[key]) return F.call(this, __blobs[key], o);\n' +
'    return F.call(this, u, o);\n' +
'  };\n' +
'})();\n' +
'</script>';

const loader = '<script>\n' +
'(async function(){\n' +
'  try {\n' +
'    var keys = Object.keys(__RAW_ASSETS);\n' +
'    for (var i = 0; i < keys.length; i++) await __assetBlobUrl(keys[i]);\n' +
'    __EMBED__["data/voice_map.json"] = {};\n' +
'    var vids = Object.keys(__VOICES_GZ);\n' +
'    for (var j = 0; j < vids.length; j++) {\n' +
'      var u8 = await __gunzip(__b64u8(__VOICES_GZ[vids[j]]));\n' +
'      __EMBED__["data/voice_map.json"][vids[j]] = URL.createObjectURL(new Blob([u8], { type: "audio/wav" }));\n' +
'    }\n' +
'    function inject(code){ var s = document.createElement("script"); s.textContent = code; document.body.appendChild(s); }\n' +
'    inject(' + jsLit(emoteCfg) + ');\n' +
'    inject(' + jsLit(driver) + ');\n' +
'    inject(' + jsLit(player) + ');\n' +
'    inject(' + jsLit(bigScript) + ');\n' +
'    inject(' + jsLit(uiSrc) + ');\n' +
'    inject(' + jsLit(dlgSrc) + ');\n' +
'    inject("window.SkinshipDialog && SkinshipDialog.load();");\n' +
'    try { start(); } catch (e) { document.title = "ERR"; console.log("start err " + e); }\n' +
'  } catch (e) {\n' +
'    document.title = "ERR";\n' +
'    var d = document.createElement("div");\n' +
'    d.style.cssText = "position:fixed;inset:0;display:flex;align-items:center;justify-content:center;color:#ffb4b4;text-align:center;padding:24px";\n' +
'    d.textContent = "加载失败：" + (e && e.message ? e.message : e);\n' +
'    document.body.appendChild(d);\n' +
'  }\n' +
'})();\n' +
'</script>';

let out = p;
out = out.replace('</head>', '<style>#fuki{font-size:clamp(14px, 3.6vmin, 22px) !important;max-width:min(420px,62vw) !important;padding:12px 18px !important;line-height:1.45 !important}</style>\n</head>');
out = out.replace('</body>', boot + '\n' + loader + '\n</body>');
fs.writeFileSync(OUT, out, 'utf8');

const total = fs.statSync(OUT).size;
console.log('单文件已生成: ' + OUT);
console.log('  suits=' + (SUITS === 'all' ? 'all(15)' : suitList.join(',')) + '  voices=' + voiceIds.length + '/99');
console.log('  模型/数据: raw ' + mb(rawBytes) + ' MB -> gzip ' + mb(gzBytes) + ' MB');
console.log('  语音: raw ' + mb(vRaw) + ' MB -> gzip ' + mb(vGz) + ' MB');
console.log('  单文件: ' + mb(total) + ' MB');
