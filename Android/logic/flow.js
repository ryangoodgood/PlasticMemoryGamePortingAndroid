// Android/logic/flow.js —— 剧本流程引擎（无 DOM、无 Squirrel VM）
// 依据: docs/Android流程清单.md
"use strict";
const fs = require("fs");
const path = require("path");

/** 加载全部剧本 { "file|label": scene } */
function loadScenarios(dir) {
  const scen = new Map();
  for (const f of fs.readdirSync(dir)) {
    if (!f.endsWith(".scn.m.json")) continue;
    const j = JSON.parse(fs.readFileSync(path.join(dir, f), "utf8"));
    if (!Array.isArray(j.scenes)) continue;
    for (const s of j.scenes) scen.set(j.name + "|" + s.label, s);
  }
  return scen;
}

/** 两种标志空间 + 已读/勋章/服装 */
function createState() {
  return { game: {}, sys: { scn_end: {}, costume: [] }, readed: new Set(), medals: new Set(), routeEnd: null };
}

const NUM = (st, n) => Number(st.game[n] ?? 0);

/** 条件：f.X >= f.Y / f.X >= N / f.X == N ... 用 && 连接 */
function evalCond(expr, st) {
  return String(expr).split("&&").every((a) => {
    const m = a.trim().match(/^f\.(\w+)\s*(>=|<=|==|!=|>|<)\s*(?:f\.(\w+)|(-?\d+(?:\.\d+)?))$/);
    if (!m) throw new Error("未识别条件: " + a.trim());
    const L = NUM(st, m[1]), R = m[3] ? NUM(st, m[3]) : Number(m[4]);
    switch (m[2]) { case ">=": return L >= R; case "<=": return L <= R; case "==": return L === R;
      case "!=": return L !== R; case ">": return L > R; default: return L < R; }
  });
}

/** 语句：8 个函数 + 3 种赋值。未识别一律抛错（绝不静默） */
function runStmt(s, st) {
  s = String(s).trim();
  let m;
  if (/^initFlag0\s*\(\s*\)$/.test(s)) { for (const k of Object.keys(st.game)) delete st.game[k]; return; }
  if (/^mergeSysFlag\s*\(\s*\)$/.test(s)) return;                       // 服装系统标志合并（移植时补）
  if ((m = s.match(/^addIsla\s*\(\s*(-?\d+)\s*\)$/))) { st.game.isla = NUM(st, "isla") + +m[1]; return; }
  if ((m = s.match(/^setScnEnd\s*\(\s*(\d+)\s*\)$/))) { st.sys.scn_end[m[1]] = 1; return; }
  if ((m = s.match(/^setRouteEnd\s*\(\s*(\d+)\s*\)$/))) { st.routeEnd = +m[1]; return; }
  if ((m = s.match(/^setFileReaded\s*\(\s*"([^"]*)"\s*\)$/))) { st.readed.add(m[1]); return; }
  if ((m = s.match(/^giveMedal\s*\(\s*"([^"]*)"\s*\)$/))) { st.medals.add(m[1]); return; }
  if ((m = s.match(/^unlockCostume\s*\(\s*(\d+)\s*\)$/))) { st.sys.costume[+m[1]] = 1; return; }
  if ((m = s.match(/^f\.(\w+)\s*=\s*f\.(\w+)\s*\+\s*(-?\d+)$/))) { st.game[m[1]] = NUM(st, m[2]) + +m[3]; return; }
  if ((m = s.match(/^f\.(\w+)\s*=\s*"([^"]*)"$/))) { st.game[m[1]] = m[2]; return; }
  if ((m = s.match(/^f\.(\w+)\s*=\s*(-?\d+(?:\.\d+)?)$/))) { st.game[m[1]] = +m[2]; return; }
  throw new Error("未识别语句: " + s);
}

const keyOf = (n) => String(n.storage || "") + "|" + String(n.target || "*start");

/** 走一条路径。pick：选项下标（默认 0） */
function walk(scen, start, st, pick = 0, limit = 5000) {
  let cur = start; const seen = new Set(); const path = []; const log = [];
  while (path.length < limit) {
    const sc = scen.get(cur);
    if (!sc) return { path, log, end: "missing" };
    if (seen.has(cur)) return { path, log, end: "loop" };
    seen.add(cur); path.push(cur);
    for (const e of sc.preevals || []) runStmt(e, st);
    let next = null;
    if (sc.selects && sc.selects.length) {
      const c = sc.selects[Math.min(pick, sc.selects.length - 1)];
      log.push({ type: "choice", at: cur, text: c.text });
      next = keyOf(c);
    } else {
      for (const n of sc.nexts || []) {
        if (!n.eval) { next = keyOf(n); break; }
        if (evalCond(n.eval, st)) { next = keyOf(n); break; }
      }
    }
    for (const e of sc.postevals || []) runStmt(e, st);
    if (!next) return { path, log, end: "ending" };
    if (next.startsWith("|")) return { path, log, end: "return" };
    cur = next;
  }
  return { path, log, end: "limit" };
}

/** 全量校验：所有 evals 都能解析 */
function validateAll(scen) {
  const errs = []; let stmts = 0, conds = 0;
  for (const [, sc] of scen) {
    for (const e of [...(sc.preevals || []), ...(sc.postevals || [])]) { stmts++; try { runStmt(e, createState()); } catch (x) { errs.push(String(x.message)); } }
    for (const n of sc.nexts || []) if (n.eval) { conds++; try { evalCond(n.eval, createState()); } catch (x) { errs.push(String(x.message)); } }
  }
  return { scenes: scen.size, stmts, conds, errors: [...new Set(errs)] };
}

module.exports = { loadScenarios, createState, evalCond, runStmt, walk, validateAll, keyOf };
