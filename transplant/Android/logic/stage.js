// Android/logic/stage.js —— 舞台状态层（移植自 GUI/剧本编辑器.html，无 DOM）
// 语义依据: docs/剧本命令与参数参考.md、docs/现状总览.md §四
"use strict";

const MS_TO_FRAME = 60 / 1000;   // 引擎动画 time 是毫秒，播放头是帧

/** 缓动曲线：accel 字符串 / 数字 / 负数（action.nut:1269-1311, 1358-1381） */
function accelK(ac, k) {
  if (typeof ac === "string") {
    const nm = ac.toLowerCase();
    if (nm === "accel") return k * k;
    if (nm === "decel") return k * (2 - k);
    if (nm === "acdec") return k * k * (3 - 2 * k);
    if (nm === "accos") return (1 - Math.cos(k * Math.PI)) / 2;
    if (nm === "const") return k;
  }
  const n = typeof ac === "number" ? Math.trunc(ac) : parseInt(ac, 10);
  if (!isFinite(n) || n === 0) return k;
  return n > 0 ? k * k : k * (2 - k);
}

/** 动画序列求值：list 为 [{handler,time,value,accel,...}]，t 为帧 */
function evalAnim(list, t, base) {
  if (!Array.isArray(list) || !list.length) return base;
  let acc = 0, cur = base == null ? 0 : base;
  for (const st of list) {
    if (!st || typeof st !== "object") continue;
    const dur = (Number(st.time) || 0) * MS_TO_FRAME;
    if (st.handler === "wait" || st.time == null) { acc += dur; continue; }
    // 振动类：围绕基准振荡/随机
    if (st.handler === "SinAction" || st.handler === "CosAction" || st.handler === "RandomAction") {
      if (t <= acc + dur) {
        let amp = Number(st.vibration != null ? st.vibration : st.value);
        if (!isFinite(amp)) amp = 0;
        amp = Math.abs(amp) * (Number(st.mag) || 1);
        const phMs = (t - acc) / MS_TO_FRAME;
        if (t <= 0 || amp === 0) return cur;
        if (st.handler === "RandomAction") {
          const wt = Number(st.waittime) || 0;
          const kk = wt > 0 ? Math.floor(phMs / wt) : 0;
          const hh = ((kk * 2654435761) % 100003) / 100003;
          return cur + (hh * 2 - 1) * amp;
        }
        const cyc = Number(st.cycle) || 1000;
        const ang = (2 * Math.PI * phMs) / cyc;
        return cur + amp * (st.handler === "CosAction" ? Math.cos(ang) : Math.sin(ang));
      }
      acc += dur; continue;
    }
    const tgt = st.value;
    const num = typeof tgt === "number" ? tgt
      : typeof tgt === "string"
        ? (tgt.charAt(0) === "@" ? cur + (parseFloat(tgt.slice(1)) || 0) : (parseFloat(tgt) || 0))
        : null;
    if (num == null) { acc += dur; continue; }
    if (t <= acc + dur) {
      let k = dur > 0 ? (t - acc) / dur : 1;
      k = Math.max(0, Math.min(1, k));
      k = accelK(st.accel, k);
      if (st.handler === "SinAction") return cur + (num - cur) * (0.5 - 0.5 * Math.cos(Math.PI * k));
      return cur + (num - cur) * k;
    }
    acc += dur; cur = num;
  }
  return cur;
}

/** 取属性在某帧的值；playAnim=false 时一律按 t=0（静态浏览口径） */
function propAt(o, name, base, t, playAnim) {
  const v = o.action ? o.action[name] : null;
  const b = typeof v === "number" ? v : base;
  const an = o.anims && o.anims[name];
  if (an) return evalAnim(an.list, playAnim ? t : 0, b);
  return b;
}

function newObj(name, cls) {
  return { name, cls: cls || "", showmode: 0, action: {}, anims: {}, redraw: null, trans: null };
}

/** 应用一个对象参数块（o = {name, class, showmode, redraw, action:[...]}） */
function applyParam(o, st) {
  if (!o || typeof o !== "object" || !o.name) return;
  const cur = st.objs[o.name] || (st.objs[o.name] = newObj(o.name, o.class));
  if (o.class) cur.cls = o.class;
  if (o.showmode !== undefined) cur.showmode = o.showmode;
  if (o.redraw) cur.redraw = o.redraw;
  if (o.trans) cur.trans = o.trans;
  if (Array.isArray(o.action)) {
    for (const a of o.action) {
            if (a == null) continue;   // 引擎 splitAction：null 不是 table/array/int ⇒ 直接忽略（不是清空）
      if (typeof a === "number") continue;                            // 整数 = 停动作
      if (Array.isArray(a)) {
        if (!a[0]) continue;
        const nm = a[0], val = a[1];
        if (Array.isArray(val)) {            // 动画序列
          cur.anims[nm] = { list: val };
          if (typeof cur.action[nm] !== "number") cur.action[nm] = 0;
        } else if (val != null) {
          cur.action[nm] = val; delete cur.anims[nm];
        } else {
          delete cur.anims[nm]; cur.action[nm] = 0;
        }
      } else if (typeof a === "object" && a.name) applyParam(a, st);
    }
  }
}

/** 快照 data：[[name,class,params], ...]
 *  ⚠ 2026-10-18（Android 移植时发现）：bgm / se 条目【也带 name 字段】
 *  （实测 `["bgm","bgm",{"name":"bgm","replay":{"filename":"PM_BGM001","loop":1,…}}]`），
 *  原来的写法先判 `p.name !== undefined` ⇒ 它们一律走进 applyParam，
 *  **下面两条 else-if 是死代码** —— 编辑器底部读数带里的 "BGM xxx" 从来没显示过。
 *  现改为【先按 c[0] 归音频】再走通用参数。 */
/**
 * EX458（P0-1）：音频条目统一入口。
 * 以前有两处会把音频丢掉：
 *  ① @@applyNodeData@@ 只认数组形式 @@["se","se",{replay}]@@，普通对象 @@{name:"se",replay}@@ 落到 applyParam；
 *  ② @@applyCmd@@ 的 update 数组里 @@{name:"lse",replay}@@ 同样落到 applyParam ⇒ **一次性 SE 324 条全丢**。
 * 另外 @@lse/lse2@@ 的 @@replay.state@@（0=停 / 1=播，见 world.nut:1849-1863）以前不看 ⇒ 7,169+414 条"停"
 * 被当成"再播一次"。现在：停事件写成 @@lse!:名字@@ / @@lse2!:名字@@，运行侧据此停轨。
 */
const AUDIO_STAT = { bgm: 0, se: 0, loop: 0, loopStop: 0, noReplay: 0 };

function pushAudio(k, rep, st, trans) {
  if (!rep || !rep.filename) { AUDIO_STAT.noReplay++; return false; }
  const nm = rep.filename;
  // EX582（R7）：PC world.nut:1662-1682 —— 每条音频有 volume（0–100，默认 100）与 trans.time（淡入/淡出毫秒）
  const vol = (rep.volume != null) ? (Number(rep.volume) || 0) : 100;
  const fade = (trans && Number(trans.time)) || 0;
  if (k === "bgm") {
    // 只在「播放→停止」或「换曲」这一拍记淡入/淡出时长：数据每行都会重述当前 BGM，
    // 后续重述的 trans.time=0 不能把第一次 stop 的 4000ms 覆盖掉。
    const prevName = st.bgm, prevState = st.bgmState;
    const state = (typeof rep.state === "number") ? rep.state : 1;
    st.bgm = nm;
    st.bgmState = state;
    st.bgmVol = vol;
    if (state === 0) {
      if (prevState !== 0) st.bgmStopFade = fade;
    } else if (prevName !== nm || prevState === 0) {
      st.bgmFade = fade;
    }
    // EX582：逐条记录 BGM 事件（数据一行里可能先 stop 再 play，需要各自 trans.time）
    (st.bgmLog || (st.bgmLog = [])).push({ state, file: nm, vol, fade });
    return true;
  }
  const stop = (typeof rep.state === "number" && rep.state === 0);
  if (k === "se") AUDIO_STAT.se++;
  else if (stop) AUDIO_STAT.loopStop++;
  else AUDIO_STAT.loop++;
  // 统一成 "类型:名字"（停事件在类型后面加一个 !）：@@lse:NAME@@ / @@lse!:NAME@@
  // 连续重复的同一条只留一份：原始数据每行都会把"当前正在播的循环 SE"重新描述一遍，
  // 不去重的话每行都会重启同一条轨（现场听就是每句一次爆音）。
  const entry = k + (stop ? "!" : "") + ":" + nm + (vol !== 100 ? ":" + vol : "");
  if (st.se.length === 0 || st.se[st.se.length - 1] !== entry) st.se.push(entry);
  return true;
}

const AUDIO_KEYS = { bgm: 1, se: 1, lse: 1, lse2: 1 };

function applyNodeData(d, st) {
  if (!Array.isArray(d)) return;
  for (const c of d) {
    // EX458（P0-1）：以前 @@if (!Array.isArray(c)) continue@@ 把**普通对象形式**的音频条目整条丢掉 ——
    // 原始数据里一次性 SE 与循环 SE 大量写成 @@{name:"se",replay:{...}}@@ / @@{name:"lse",replay:{...,state:0}}@@。
    if (!Array.isArray(c)) {
      if (c && typeof c === "object" && c.name) {
        if (AUDIO_KEYS[c.name] && pushAudio(c.name, c.replay, st, c.trans)) continue;
        applyParam(c, st);
      }
      continue;
    }
    const p = c[2];
    const k = c[0];
    if (AUDIO_KEYS[k] && pushAudio(k, p && p.replay, st, p && p.trans)) continue;  // 音频条目没有绘图语义，不建舞台对象
    if (p && typeof p === "object" && p.name !== undefined) applyParam(p, st);
  }
}

/** 一条指令（CMD）对状态的影响（rowIdx 用于记录「转场发生在哪一行之前」）
 *  delayThreshold：行下标 < 它的 delayrun 属于**更早的台词**，已经执行过 ⇒ 直接并入累积状态；
 *  行下标 >= 它的 delayrun 属于**即将播放的这一句** ⇒ 只记到 st.delayPending，烘焙侧做成行内时间轴。 */
function applyCmd(v, st, rowIdx, delayThreshold) {
  if (!Array.isArray(v) || typeof v[0] !== "string") return;
  if (v[0] === "delayrun") {
    const at = Number(v[1]) || 0;
    const tag = v.slice(2);          // 形如 ["envupdate","update",[...]]
    if (rowIdx != null && delayThreshold != null && rowIdx >= delayThreshold) {
      (st.delayPending || (st.delayPending = [])).push({ at, tag, rowIdx });
    } else {
      applyCmd(tag, st, null, null); // 已经执行的延迟事件（用于后续行的累积状态）
    }
    return;
  }
  if (v[0] === "sysmovie") { st.movie = v[2]; st.msgoff = true; return; }
  if (v[0] === "msgoff") { st.msgoff = true; return; }
  if (v[0] === "msgon") { st.msgoff = false; return; }
  if (v[0] === "stopaction") {
    // PC action.nut:552-566 Action.stopAction：startValue → doFirst → endValue → doComplete，
    // 即**跳到终点值再停**（settle），不是清掉动画后留在中途/回基准。审查项 3-F。
    for (const nm in st.objs) {
      const o = st.objs[nm];
      if (!o || !o.anims) continue;
      for (const pn in o.anims) {
        const an = o.anims[pn];
        if (!an || !Array.isArray(an.list)) continue;
        const base = typeof o.action[pn] === "number" ? o.action[pn] : 0;
        const fin = evalAnim(an.list, 1e9, base);
        if (isFinite(fin)) o.action[pn] = fin;
      }
      o.anims = {};
    }
    return;
  }
  if (v[0] !== "envupdate") return;
  let i = 1;
  while (i < v.length) {
    const op = v[i];
    if (typeof op !== "string") { i++; continue; }
    const arg = v[i + 1];
    if (op === "update" || op === "pretrans") {
      if (Array.isArray(arg)) {
        for (const x of arg) {
          if (Array.isArray(x)) {
            if (x[0] === "new" && x[1]) { if (!st.objs[x[1]]) st.objs[x[1]] = newObj(x[1], x[2]); }
            else if (x[0] === "del" && x[1]) { delete st.objs[x[1]]; }
          } else if (x && typeof x === "object" && x.name) {
            // EX458（P0-1）：对象形式的音频条目（一次性 SE 走这里，324 条以前全丢）
            if (AUDIO_KEYS[x.name] && pushAudio(x.name, x.replay, st, x.trans)) continue;
            applyParam(x, st);
          }
        }
      }
      i += 2; continue;
    }
    // EX576：记录转场发生在哪一行（烘焙侧要区分「这一句前面是否刚有命令行 @trans」）
    if (op === "trans") { st.trans = arg; st.transRow = rowIdx; i += 2; continue; }
    if (op === "wait") { i += 2; continue; }
    if (op === "msgoff") { st.msgoff = true; i += 1; continue; }
    if (op === "msgchange") { st.msgoff = false; i += 2; continue; }
    i += 1;
  }
}

/** lines 扁平元素流 → 行（TEXT/OBJ/CMD/STR） */
function parseStream(scene) {
  const L = scene.lines || [], out = [], byText = {};
  let i = 0;
  while (i < L.length) {
    const e = L[i];
    if (typeof e === "number" && Array.isArray(L[i + 1])) {
      out.push({ kind: "TEXT", outer: e, node: L[i + 1], li: i });
      byText[e] = out.length - 1; i += 2; continue;
    }
    if (typeof e === "string") { out.push({ kind: "STR", v: e, li: i }); i++; continue; }
    if (Array.isArray(e)) {
      if (typeof e[0] === "number" && e[1] && typeof e[1] === "object" && !Array.isArray(e[1]))
        out.push({ kind: "OBJ", node: e, li: i });
      else out.push({ kind: "CMD", v: e, li: i });
      i++; continue;
    }
    out.push({ kind: "?", v: e, li: i }); i++;
  }
  return { rows: out, byText };
}

/** 累积到第 rowIdx 行的舞台状态（delayThreshold 见 applyCmd） */
function buildStage(rows, scene, rowIdx, delayThreshold) {
  const st = { objs: {}, bgm: null, se: [], bgmLog: [], trans: null, movie: null, msgoff: false, delayPending: [] };
  for (let i = 0; i <= rowIdx && i < rows.length; i++) {
    const r = rows[i];
    if (r.kind === "OBJ") applyNodeData(r.node[1] && r.node[1].data, st);
    else if (r.kind === "CMD") applyCmd(r.v, st, i, delayThreshold);
    else if (r.kind === "TEXT") {
      const tr = scene.texts ? scene.texts[r.outer - 1] : null;
      if (tr && tr[5]) applyNodeData(tr[5].data, st);
    }
  }
  return st;
}

// 图片元数据取值 helper
function fileOf(red) {
  if (!red) return null;
  const f = red.imageFile;
  if (Array.isArray(f)) return f.length ? f[f.length - 1].file : null;
  return f ? f.file : null;
}
function optsOf(red) {
  if (!red) return null;
  let f = red.imageFile;
  if (Array.isArray(f)) f = f.length ? f[f.length - 1] : null;
  return (f && f.options) || null;
}
function afyOf(red) { const o = optsOf(red); return o && o.afy != null ? o.afy : null; }
function resOf(red) { const o = optsOf(red); return o && o.resolution != null ? o.resolution : null; }
function faceOf(red) { const o = optsOf(red); return (o && o.face) || ""; }
function resScaleOf(red) {
  const rv = resOf(red);
  if (rv == null) return 1;
  const n = Number(rv);
  return isFinite(n) && n > 0 ? 100 / n : 1;
}

/** 口型：按 vols[t] 换掉 face 的「口」那一半 */
function lipFaceOf(o, face, imgMeta, visNames, vols, who, t) {
  if (!face || !o || !vols || !vols.length) return face;
  const ok = (who != null && who !== "" && o.name === who) ||
    (visNames && visNames.length === 1 && visNames[0] === o.name && (who == null || visNames.indexOf(who) < 0));
  if (!ok) return face;
  const lv = vols[Math.min(t, vols.length - 1)];
  if (lv == null) return face;
  const parts = String(face).split(":");
  const mouth = parts[1] || "";
  if (!mouth) return face;
  const cand = mouth + (lv ? String(lv) : "");
  if (!(imgMeta && imgMeta.lipmap) || imgMeta.lipmap[cand] === undefined) return face;
  parts[1] = cand;
  return parts[0] + ":" + parts[1];
}

module.exports = {
  MS_TO_FRAME, accelK, evalAnim, propAt, newObj, applyParam, applyNodeData,
  applyCmd, parseStream, buildStage, fileOf, optsOf, afyOf, resOf, resScaleOf, faceOf, lipFaceOf,
  AUDIO_STAT,
};
