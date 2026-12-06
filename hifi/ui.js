// hifi/ui.js —— 网页版悬浮 UI：换装（15 套选择器）+ 台词/档位
// 既用于 serve 版（外壳 index.html，操作 iframe），也用于单文件版（脚本跑在角色页里，getFrame 直接返回 window）。
(function () {
  var SUITS = (window.__SUITS_AVAILABLE && window.__SUITS_AVAILABLE.length) ? window.__SUITS_AVAILABLE
    : ['aa','ab','ac','ad','ae','af','ag','ah','ai','aj','ak','al','am','ao','an'];
  var ALL15 = ['aa','ab','ac','ad','ae','af','ag','ah','ai','aj','ak','al','am','ao','an'];
  var SUIT_NAMES = ['私服','水色ワンピ','白ワンピ','黒ワンピ','赤ワンピ','黄色ワンピ','ピンク','緑','青','紫','オレンジ','グレー','セーラー','巫女','ドレス'];
  var cur = null;

  function frameWin() {
    var f = document.getElementById('frame');
    if (f && f.contentWindow) return f.contentWindow;
    return window;
  }
  function log(msg) {
    var el = document.getElementById('dlglog');
    if (el) el.textContent = msg;
  }
  // 页面自己的 touchstart 处理里会 preventDefault()，这会让浏览器不再合成 click 事件 ⇒
  // 我们的按钮必须用 pointerdown/touchstart 响应，不能用 onclick。
  function onTap(el, fn) {
    var fired = false;
    function h(e) {
      if (fired) return;
      fired = true; setTimeout(function () { fired = false; }, 250);
      try { e.preventDefault(); e.stopPropagation(); } catch (x) {}
      fn(e);
    }
    el.addEventListener('pointerdown', h, { passive: false });
    el.addEventListener('touchstart', h, { passive: false });
  }

  function injectCss() {
    var css = '' +
      '#ssui-fab{position:fixed;left:14px;top:70px;z-index:9999;display:flex;gap:8px;flex-direction:column;align-items:flex-start;}' +
      '#ssui-fab button{padding:9px 14px;border-radius:10px;border:1px solid #3a546e;background:#16222ef2;color:#d8e6f6;' +
      'font:600 14px/1 system-ui,"Microsoft YaHei",sans-serif;cursor:pointer;box-shadow:0 2px 10px #0006;}' +
      '#ssui-fab button:hover{background:#1e2f3f}' +
      '#ssui-mask{position:fixed;inset:0;background:#000a;z-index:10000;display:none;align-items:center;justify-content:center;}' +
      '#ssui-mask.on{display:flex}' +
      '#ssui-box{width:min(860px,92vw);max-height:86vh;overflow:auto;background:#0f1720ee;border:1px solid #2b3f55;border-radius:14px;padding:16px;color:#cfe0f5;' +
      'font:14px/1.5 system-ui,"Microsoft YaHei",sans-serif;box-shadow:0 8px 40px #000a;}' +
      '#ssui-box h3{margin:4px 0 12px;font-size:16px;color:#9ecbff;letter-spacing:.05em}' +
      '#ssui-grid{display:grid;grid-template-columns:repeat(5,1fr);gap:10px}' +
      '#ssui-grid button{padding:14px 6px;border-radius:10px;border:1px solid #2b3f55;background:#1a2634;color:#cfe0f5;cursor:pointer;' +
      'font:600 13px/1.35 system-ui,"Microsoft YaHei",sans-serif;}' +
      '#ssui-grid button:hover{background:#24374a}' +
      '#ssui-grid button.on{outline:2px solid #6fb3ff;background:#1e3350}' +
      '#ssui-grid small{display:block;color:#7f93a8;font-weight:400;margin-top:4px}' +
      '#ssui-close{float:right;padding:4px 10px;border-radius:8px;border:1px solid #2b3f55;background:#1a2634;color:#9fb6cd;cursor:pointer}' +
      '#ssui-tiers{margin-top:14px;display:flex;gap:8px;flex-wrap:wrap;align-items:center;color:#8fa4bb}' +
      '#ssui-tiers button{padding:7px 12px;border-radius:8px;border:1px solid #2b3f55;background:#1a2634;color:#cfe0f5;cursor:pointer}' +
      '#fuki{font-size:clamp(15px, 4.0vmin, 24px) !important;max-width:min(320px, 78vw) !important;padding:10px 14px !important;line-height:1.4 !important;border-radius:16px !important}';
    var s = document.createElement('style');
    s.id = 'ssui-style';
    s.textContent = css;
    document.head.appendChild(s);
  }

  function build() {
    injectCss();
    var fab = document.createElement('div');
    fab.id = 'ssui-fab';
    fab.innerHTML =
      '<button id="ssui-suit">换装（' + SUITS.length + ' 套）</button>' +
      '<button id="ssui-say">说一句</button>' +
      '<button id="ssui-auto">自动：开</button>';
    document.body.appendChild(fab);

    var mask = document.createElement('div');
    mask.id = 'ssui-mask';
    var grid = '<div id="ssui-box"><button id="ssui-close">关闭</button><h3>换装 · 15 套</h3><div id="ssui-grid">';
    ALL15.forEach(function (c) {
      var avail = SUITS.indexOf(c) >= 0;
      var i = ALL15.indexOf(c);
      grid += '<button data-suit="' + c + '"' + (avail ? '' : ' disabled style="opacity:.35"') + '>' +
        (i + 1) + '. ' + (SUIT_NAMES[i] || '') + '<small>' + c + (avail ? '' : ' · 未内嵌') + '</small></button>';
    });
    grid += '</div><div id="ssui-tiers">好感度档位：' +
      '<button data-tier="0">bad</button><button data-tier="1">normal</button><button data-tier="2">good</button></div></div>';
    mask.innerHTML = grid;
    document.body.appendChild(mask);

    var maskOpenedAt = 0;
    onTap(document.getElementById('ssui-suit'), function () { maskOpenedAt = Date.now(); mask.classList.add('on'); });
    onTap(document.getElementById('ssui-close'), function () { mask.classList.remove('on'); });
    mask.addEventListener('click', function (e) {
      // pointerdown 打开浮层后，同一次手势的 click 会落在刚出现的 mask 上 ⇒ 别立刻关掉
      if (Date.now() - maskOpenedAt < 500) return;
      if (e.target === mask) mask.classList.remove('on');
    });

    function gridTap(e) {
      var b = e.target.closest ? e.target.closest('button[data-suit]') : null;
      if (!b) return;
      try { e.preventDefault(); e.stopPropagation(); } catch (x) {}
      var code = b.getAttribute('data-suit');
      var w = frameWin();
      try {
        if (w.__dyn && w.__dyn.changeSuit) { w.__dyn.changeSuit(code); cur = code; log('换装: ' + code); }
        else log('角色还没就绪');
      } catch (err) { log('换装失败: ' + err.message); }
      Array.prototype.forEach.call(document.querySelectorAll('#ssui-grid button'), function (x) {
        x.classList.toggle('on', x.getAttribute('data-suit') === cur);
      });
      mask.classList.remove('on');
    }
    var gridEl = document.getElementById('ssui-grid');
    gridEl.addEventListener('pointerdown', gridTap, { passive: false });
    gridEl.addEventListener('touchstart', gridTap, { passive: false });

    document.querySelectorAll('#ssui-tiers button').forEach(function (b) {
      onTap(b, function () {
        var t = parseInt(b.getAttribute('data-tier'), 10) || 0;
        var w = frameWin();
        try { if (w.__dyn && w.__dyn.setTier) w.__dyn.setTier(t); } catch (e) {}
        if (window.SkinshipDialog) SkinshipDialog.setTier(t);
        log('好感度档位: ' + ['bad', 'normal', 'good'][t]);
      });
    });

    onTap(document.getElementById('ssui-say'), function () {
      if (window.SkinshipDialog) SkinshipDialog.say('body', 0);
    });
    var autoOn = true;
    onTap(document.getElementById('ssui-auto'), function () {
      autoOn = !autoOn;
      if (window.SkinshipDialog) SkinshipDialog.setAuto(autoOn);
      document.getElementById('ssui-auto').textContent = '自动：' + (autoOn ? '开' : '关');
    });
  }

  window.SkinshipUI = { init: build, currentSuit: function () { return cur; } };
  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', build);
  else build();
})();
