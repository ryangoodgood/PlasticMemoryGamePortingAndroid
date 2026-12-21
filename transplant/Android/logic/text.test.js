const fs = require("fs");
const path = require("path");
const T = require("./text");
const guiDir = process.env.PM_GUI_DIR || path.resolve(__dirname, "../../../../其他项目/GUI");
const j = JSON.parse(fs.readFileSync(path.join(guiDir, "资源", "motion", "pm_main.psb.m.json"), "utf8"));
const body = T.findTextLayer(j, "MSGWIN", "normal", "message");
const nm = T.findTextLayer(j, "MSGWIN", "normal", "name");
console.log("message:", JSON.stringify(body && { coord: body.coord, info: { name: body.info.name, fontSize: body.info.fontSize, lineHeight: body.info.lineHeight, shape: body.info.shape } }));
console.log("name   :", JSON.stringify(nm && { coord: nm.coord, info: { name: nm.info.name, fontSize: nm.info.fontSize, shape: nm.info.shape } }));
for (const n of [2,3,4,6,9,11,12]) { const r = T.namePlateRef(j, n); console.log("  名字" + n + "字 -> " + (r ? r.label : "null")); }