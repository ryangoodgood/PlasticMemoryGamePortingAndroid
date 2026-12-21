const path = require("path");
const { loadScenarios } = require("./flow");
const S = require("./stage");
const guiDir = process.env.PM_GUI_DIR || path.resolve(__dirname, "../../../../其他项目/GUI");
const dir = path.join(guiDir, "资源", "scenario");
const scen = loadScenarios(dir);
let rows = 0, ok = 0, err = 0, objMax = 0;
for (const [key, sc] of scen) {
  const { rows: R } = S.parseStream(sc);
  rows += R.length;
  try {
    for (let i = 0; i < R.length; i++) {
      const st = S.buildStage(R, sc, i);
      objMax = Math.max(objMax, Object.keys(st.objs).length);
      ok++;
    }
  } catch (e) { err++; if (err < 4) console.log("ERR", key, e.message); }
}
console.log("scenes:", scen.size, "| rows:", rows, "| buildStage 调用:", ok, "| 异常:", err, "| 单行最多对象:", objMax);
// 抽一个具体例子
const sc = scen.get("pm01_01.txt|*start");
const { rows: R } = S.parseStream(sc);
const st = S.buildStage(R, sc, 6);
console.log("pm01_01*start 第6行 objs:", Object.keys(st.objs).join(","), "| bgm:", st.bgm, "| msgoff:", st.msgoff);
