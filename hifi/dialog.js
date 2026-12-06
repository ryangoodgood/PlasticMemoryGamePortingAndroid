// hifi/dialog.js —— 小屋网页版的「台词 + 语音」驱动（从 Android 端移植的简化版）
// 数据来源：
//   data/skinship_text.json  —— 各档位 × 部位 × 台词（text/tlen/vfrm/voice）
//   data/skinship_lot.json   —— PC lotReaction 的权重表（没有就均匀随机）
//   data/skinship_mouth.json —— 每条语音的逐帧口型
//   data/hit_zones.json      —— 8 个命中矩形（模型空间，[l,t,r,b]）
//   data/voice_map.json      —— voice id → audio/<id>.wav（PCM WAV，直接 <audio> 播）
// 页面接口（角色页自己暴露）：__dyn.fuki(text,ms,mouth,vfrm,charMs) / reactStart / reactEnd / __native.toModel(x,y)
(function () {
  var S = {
    ready: false, tier: 1, auto: true, timer: null,
    text: null, lot: null, mouth: null, zones: null, voiceMap: null,
    audio: null, last: null, frameWait: null
  };
  var TIERS = ['bad', 'normal', 'good'];
  var ZONE_KEY = { head: 'hit_head', arm_l: 'hit_arm_l', arm_r: 'hit_arm_r', legs: 'hit_legs', body: 'hit_body' };
  var LOG = [];

  function log(msg) {
    LOG.push(msg); if (LOG.length > 200) LOG.shift();
    var el = document.getElementById('dlglog');
    if (el) el.textContent = LOG.slice(-6).join('\n');
  }

  function frame() {
    var f = document.getElementById('frame');
    if (f && f.contentWindow) return f.contentWindow;
    return window;   // 单文件版：没有 iframe，脚本就跑在角色页自己里
  }

  function loadJson(url) {
    // 单文件版：数据/语音已内嵌（build_single.js 注入 window.__EMBED__）
    if (window.__EMBED__ && window.__EMBED__[url]) return Promise.resolve(window.__EMBED__[url]);
    return fetch(url).then(function (r) { return r.ok ? r.json() : null; }).catch(function () { return null; });
  }

  function load() {
    return Promise.all([
      loadJson('data/skinship_text.json'),
      loadJson('data/skinship_lot.json'),
      loadJson('data/skinship_mouth.json'),
      loadJson('data/hit_zones.json'),
      loadJson('data/voice_map.json')
    ]).then(function (res) {
      S.text = res[0]; S.lot = res[1]; S.mouth = res[2]; S.zones = res[3]; S.voiceMap = res[4];
      S.audio = new Audio();
      S.audio.preload = 'auto';
      S.ready = !!S.text;
      log('台词表: ' + (S.text ? Object.keys(S.text).join('/') : '缺失'));
      if (S.ready) startAuto();
      return S.ready;
    });
  }

  // PC lotExec：按权重抽一个下标
  function lotExec(w) {
    if (!w || !w.length) return -1;
    var total = 0, i;
    for (i = 0; i < w.length; i++) total += (+w[i] || 0);
    if (total <= 0) return -1;
    var r = Math.random() * total;
    for (i = 0; i < w.length; i++) { r -= (+w[i] || 0); if (r < 0) return i; }
    return w.length - 1;
  }

  function mouthCsv(voice) {
    if (!voice || !S.mouth || !S.mouth[voice]) return '[]';
    var a = S.mouth[voice], out = [];
    for (var i = 0; i < a.length; i++) out.push(a[i]);
    return '[' + out.join(',') + ']';
  }

  // @m1 @d14 @o19 @s.. @r.. 这些是表情/延时/动作标签，气泡里不显示
  function stripTags(s) { return (s || '').replace(/@[a-z]\d+/g, ''); }

  function pick(zone, act) {
    var group = TIERS[S.tier] || 'normal';
    var key = ZONE_KEY[zone] || 'hit_body';
    var arr = S.text[group] && S.text[group][key];
    // 档位里没有就退 common
    if (!arr || !arr.length) {
      var c = S.text.common || {};
      arr = zone.indexOf('arm') === 0 ? (c.arms || []) : (c.other || []);
    }
    if (!arr || !arr.length) return null;
    var idx = Math.floor(Math.random() * arr.length);
    return arr[idx];
  }

  function playVoice(voice) {
    if (!voice || !S.voiceMap || !S.voiceMap[voice]) { log('语音缺失: ' + voice); return 0; }
    try {
      S.audio.src = S.voiceMap[voice];
      S.audio.currentTime = 0;
      var p = S.audio.play();
      if (p && p.catch) p.catch(function () {});
      return S.audio.duration || 0;
    } catch (e) { log('播放失败: ' + e.message); return 0; }
  }

  function say(zone, act) {
    if (!S.ready) { log('台词表未就绪'); return null; }
    var line = pick(zone || 'body', act || 0);
    if (!line) { log('没有可用的台词（' + zone + '）'); return null; }
    var raw = line.text || '', tlen = line.tlen || 0, vfrm = line.vfrm || 0;
    // PC printText：每字 = 16.67*vfrm/(tlen+1) ms，整句与语音同长
    var charMs = (vfrm > 0 && tlen > 0) ? 16.67 * vfrm / (tlen + 1) : 120;
    var ms = Math.min(20000, Math.max(900, charMs * (tlen + 1)));
    var text = stripTags(raw);
    var w = frame();
    if (w && w.__dyn) {
      try {
        if (w.__dyn.reactStart) w.__dyn.reactStart();
        if (w.__dyn.fuki) w.__dyn.fuki(text, ms, mouthCsv(line.voice), vfrm, charMs);
      } catch (e) { log('页面调用失败: ' + e.message); }
    }
    playVoice(line.voice);
    S.last = line;
    log('[' + (TIERS[S.tier] || '?') + '/' + (ZONE_KEY[zone] || '?') + '] ' + text.slice(0, 28) + '  voice=' + line.voice);
    return line;
  }

  function startAuto() {
    if (S.timer) clearInterval(S.timer);
    function tick() {
      if (!S.auto) return;
      var zones = ['body', 'head', 'arm_l', 'arm_r', 'legs'];
      say(zones[Math.floor(Math.random() * zones.length)], 0);
    }
    S.timer = setInterval(tick, 7000 + Math.random() * 3000);
  }

  // 屏幕（CSS px，相对角色页）→ 模型坐标 → 命中矩形
  function zoneAt(cssX, cssY) {
    var w = frame();
    if (!w || !w.__native || !w.__native.toModel || !S.zones) return null;
    var m;
    try { m = w.__native.toModel(cssX, cssY); } catch (e) { return null; }
    if (!m) return null;
    var order = S.zones.order || [], z = S.zones.zones || {};
    for (var i = 0; i < order.length; i++) {
      var r = z[order[i]];
      if (!r) continue;
      if (m.x >= r[0] && m.x <= r[2] && m.y >= r[1] && m.y <= r[3]) {
        var n = order[i];
        if (n === 'head') return 'head';
        if (n === 'body') return 'body';
        if (n.indexOf('legs') === 0) return 'legs';
        if (n.indexOf('arm_l') === 0) return 'arm_l';
        if (n.indexOf('arm_r') === 0) return 'arm_r';
        return 'body';
      }
    }
    return null;
  }

  function bindClicks() {
    var f = document.getElementById('frame');
    if (!f) return;
    function attach() {
      var w = frame();
      if (!w || !w.document) { setTimeout(attach, 300); return; }
      w.document.addEventListener('pointerdown', function (e) {
        var z = zoneAt(e.clientX, e.clientY);
        if (z) { say(z, 0); } else { log('点在角色外（模型坐标无命中）'); }
      });
      log('已绑定角色页点击（头部/身体/手臂/腿 = 不同台词）');
    }
    attach();
  }

  window.SkinshipDialog = {
    load: load,
    say: say,
    startAuto: startAuto,
    ready: function () { return S.ready; },
    setAuto: function (on) { S.auto = !!on; log('自动说话: ' + (S.auto ? '开' : '关')); },
    setTier: function (n) { S.tier = Math.max(0, Math.min(2, n | 0)); log('好感度档位: ' + TIERS[S.tier]); },
    tier: function () { return S.tier; },
    state: function () { return { ready: S.ready, tier: TIERS[S.tier], last: S.last, logs: LOG.slice(-20) }; }
  };

  document.addEventListener('DOMContentLoaded', function () { load().then(bindClicks); });
})();
