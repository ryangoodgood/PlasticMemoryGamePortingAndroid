// Android/logic/text.js —— 文本/消息窗层（移植自 GUI/剧本编辑器.html，无 DOM）
"use strict";

/** 取 motion 条目：j.object[obj].motion[label] */
function motionLabel(j, objName, labelName) {
  const o = j && j.object && j.object[objName];
  return o && o.motion && o.motion[labelName] ? o.motion[labelName] : null;
}

/** 一层里最后一个 frame.content */
function lastContent(L) {
  const fl = L.frameList || [];
  let ct = null;
  for (const f of fl) if (f && f.content) ct = f.content;
  return ct;
}

/** 名字底板档位：3..11 直接对应字数，≤3 归 3，>11 归 11 */
function plateTierOf(n) {
  if (!(n > 0)) return null;
  return "normal" + Math.min(11, Math.max(3, n));
}

/** 位图字库网格：从图集里取第 idx 个字形矩形（hc = 每列行数） */
function cellRect(base, cellW, cellH, idx, imgH) {
  const dh = cellH + 2, dw = cellW + 2;
  const hc = Math.max(1, Math.floor(imgH / dh));
  const fx = Math.floor(idx / hc), fy = idx % hc;
  return { x: base + dw * fx + 1, y: dh * fy + 1, w: cellW, h: cellH, hc, fx, fy };
}

/** 名字底板引用：MSGWIN/normal -> show(nameon) -> NAME WIN(normal) -> normalN */
function namePlateRef(j, nameLen) {
  const mv = motionLabel(j, "MSGWIN", "normal");
  if (!mv) return null;
  for (const L of (mv.layer || [])) {
    if (L.type !== 3) continue;
    const ct = lastContent(L);
    if (!ct || ct.src !== "MSGWIN" || !ct.icon) continue;
    const co = ct.coord || [0, 0, 0];
    const mv2 = motionLabel(j, "MSGWIN", ct.icon);
    if (!mv2) continue;
    for (const L2 of (mv2.layer || [])) {
      if (L2.type !== 3) continue;
      const c2 = lastContent(L2);
      if (!c2 || c2.src !== "NAMEWIN" || !c2.icon) continue;
      const mv3 = motionLabel(j, "NAMEWIN", c2.icon);
      if (!mv3) continue;
      for (const L3 of (mv3.layer || [])) {
        if (L3.type !== 3) continue;
        const c3 = lastContent(L3);
        if (!c3 || c3.src !== "NAMEWIN" || !c3.icon) continue;
        let lb = c3.icon;
        if (/^normal\d+$/.test(lb)) {
          const want = plateTierOf(nameLen);
          if (want && motionLabel(j, "NAMEWIN", want)) lb = want;
        }
        return { label: lb, ox: co[0] || 0, oy: co[1] || 0 };
      }
    }
  }
  return null;
}

/** 消息窗里的文本图元层（type=1） */
function findTextLayer(j, objName, labelName, layerLabel) {
  const mv = motionLabel(j, objName, labelName);
  if (!mv) return null;
  const mi = j.motioninfo || [];
  for (const L of (mv.layer || [])) {
    if (L.type !== 1 || L.label !== layerLabel) continue;
    const ct = lastContent(L);
    if (!ct) continue;
    let info = null;
    for (const m of mi) if (m && m.type === "text" && m.name === layerLabel) info = m;
    return { coord: ct.coord || [0, 0, 0], zx: ct.zx || 0, zy: ct.zy || 0, info };
  }
  return null;
}

module.exports = { motionLabel, lastContent, plateTierOf, cellRect, namePlateRef, findTextLayer };
