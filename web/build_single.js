// web/build_single.js —— 把「角色页 + 引擎 + 一套模型 + 台词/语音」打包成**单个 .html**
// 用法：
//   node web/build_single.js                       # 默认 suit=af（最小一套≈15MB）、内嵌 12 条语音
//   node web/build_single.js --suit=ab --voices=all
//   node web/build_single.js --voices=none --out=web/skinship_novoices.html
// 说明：模型/语音以 base64 内嵌，运行时用 Blob URL 喂给引擎的 XHR/fetch；否则 file:// 下无法读本地文件。
const fs = require('fs');
const path = require('path');

const WEB = __dirname;
const A = path.resolve(WEB, '..', 'transplant', 'Android', 'assets_eluna', 'webgl');

function arg(name, def) {
  const p = process.argv.find(a => a.startsWith('--' + name + '='));
  return p ? p.split('=').slice(1).join('=') : def;
}

const SUIT = arg('suit', 'af');
const VOICES = arg('voices', '12');
const OUT = path.resolve(WEB, arg('out', 'skinship_single.html'));

function b64(file) { return fs.readFileSync(file).toString('base64'); }
function mb(n) { return (n / 1048576).toFixed(1); }

// ---- 1) 角色页 HTML ----
let page = fs.readFileSync(path.join(A, 'index.html'), 'utf8');
const driver = fs.readFileSync(path.join(A, 'driver', 'FreeMoteDriver.js'), 'utf8');
const player = fs.readFileSync(path.join(A, 'driver', 'emoteplayer.js'), 'utf8');

// 去掉两个外链 script，改成内联
page = page.replace('<script src="driver/FreeMoteDriver.js"></script>', '<script>/* FreeMoteDriver.js 内联 */' + '\n' + driver + '\n' + '</script>');
page = page.replace('<script src="driver/emoteplayer.js"></script>', '<script>/* emoteplayer.js 内联 */' + '\n' + player + '\n' + '</script>');

// 单文件没有 location.search ⇒ 给 qs() 打补丁，用 window.__QS 的默认值
page = page.replace(
  'function qs(k, d){',
  'function qs(k, d){ if (window.__QS && window.__QS[k] !== undefined) return window.__QS[k];'
);

// ---- 2) 需要内嵌的模型/数据/语音 ----
const suitFiles = {
  'data/ems4/driver_ems.psb': 'driver_ems.psb',
  'data/ems4/body_ems.psb': SUIT + '_body_ems.psb',
  'data/ems4/head_ems.psb': SUIT + '_head_ems.psb',
  'data/ems4/diff_ems.psb': SUIT + '_diff_ems.psb',
  'data/isla_timeline.json': 'isla_timeline.json'
};
const assets = {};   // url -> base64
let rawBytes = 0;
for (const [url, file] of Object.entries(suitFiles)) {
  const full = file.endsWith('.json') ? path.join(A, 'data', file) : path.join(A, 'data', 'ems4', file);
  if (!fs.existsSync(full)) { console.error('缺文件: ' + full); process.exit(1); }
  const b = fs.readFileSync(full);
  rawBytes += b.length;
  assets[url] = b.toString('base64');
}

// ---- 3) 台词/口型/命中 数据（JSON 直接内嵌成对象）----
const EMBED = {};
for (const [url, file] of [
  ['data/skinship_text.json', 'skinship_text.json'],
  ['data/skinship_lot.json', 'skinship_lot.json'],
  ['data/skinship_mouth.json', 'skinship_mouth.json'],
  ['data/hit_zones.json', 'hit_zones.json']
]) {
  EMBED[url] = JSON.parse(fs.readFileSync(path.join(WEB, 'data', file), 'utf8'));
}
EMBED['data/voice_map.json'] = {};

// 语音（默认只内嵌前 N 条，--voices=all 全带、none 不带）
const voiceMap = JSON.parse(fs.readFileSync(path.join(WEB, 'data', 'voice_map.json'), 'utf8'));
const voiceIds = Object.keys(voiceMap);
let picked = [];
if (VOICES === 'all') picked = voiceIds;
else if (VOICES !== 'none') picked = voiceIds.slice(0, parseInt(VOICES, 10) || 12);
let voiceBytes = 0;
for (const id of picked) {
  const f = path.join(WEB, voiceMap[id]);
  if (!fs.existsSync(f)) continue;
  const b = fs.readFileSync(f);
  voiceBytes += b.length;
  EMBED['data/voice_map.json'][id] = 'data:audio/wav;base64,' + b.toString('base64');
}

// ---- 4) 注入 loader 补丁 + 内嵌数据 + dialog.js ----
const loader = '<script>\n' +
  'window.__QS = { s: "0.36", dx: "0", dy: "-70", tier: "0" };\n' +
  'window.__EMBED__ = ' + JSON.stringify(EMBED) + ';\n' +
  'var __RAW_ASSETS = ' + JSON.stringify(assets) + ';\n' +
  '(function(){\n' +
  '  var map = {};\n' +
  '  function b64u8(b64){ var bin = atob(b64), n = bin.length, u = new Uint8Array(n); for (var i=0;i<n;i++) u[i]=bin.charCodeAt(i); return u; }\n' +
  '  function blobFor(key){ if (map[key]) return map[key]; var b64 = __RAW_ASSETS[key]; if (!b64) return null; var blob = new Blob([b64u8(b64)], { type: "application/octet-stream" }); map[key] = URL.createObjectURL(blob); return map[key]; }\n' +
  '  function rew(url){\n' +
  '    if (typeof url !== "string") return url;\n' +
  '    for (var k in __RAW_ASSETS) { if (url.indexOf(k.split("/").pop()) >= 0) { var b = blobFor(k); if (b) return b; } }\n' +
  '    return url;\n' +
  '  }\n' +
  '  var XO = XMLHttpRequest.prototype.open;\n' +
  '  XMLHttpRequest.prototype.open = function(m, u){ var a = Array.prototype.slice.call(arguments); a[1] = rew(u); a[1] = (__RAW_ASSETS[(u||"").replace(/^\\.?\\//,"")] ? blobFor((u||"").replace(/^\\.?\\//,"")) : a[1]); return XO.apply(this, a); };\n' +
  '  var F = window.fetch;\n' +
  '  if (F) window.fetch = function(u, o){ var r = typeof u === "string" ? rew(u) : u; return F.call(this, r, o); };\n' +
  '})();\n' +
  '</script>';
const dialog = '<script>\n' + fs.readFileSync(path.join(WEB, 'dialog.js'), 'utf8') + '\n</script>';

// loader 必须在 driver 之前；dialog 放在页面脚本之后
page = page.replace('<head>', '<head>\n' + loader);
page = page.replace('</body>', dialog + '\n' + '<script>document.addEventListener("DOMContentLoaded",function(){ if(window.SkinshipDialog) SkinshipDialog.load(); });</script>\n' + '</body>');

fs.writeFileSync(OUT, page, 'utf8');
const total = fs.statSync(OUT).size;
console.log('单文件已生成: ' + OUT);
console.log('  suit=' + SUIT + '  voices=' + picked.length + '/' + voiceIds.length +
  '  模型+数据=' + mb(rawBytes) + ' MB  语音=' + mb(voiceBytes) + ' MB  文件=' + mb(total) + ' MB');
console.log('  自包含检查: 外链 driver=' + (page.indexOf('src="driver/') < 0 ? '无' : '有') +
  '  外链 audio=' + (page.indexOf('src="audio/') < 0 ? '无' : '有') +
  '  qs补丁=' + (page.indexOf('window.__QS') >= 0 ? '有' : '缺'));
