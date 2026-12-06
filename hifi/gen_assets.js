
const fs=require('fs'), path=require('path');
const W='<工作区>';
const cfg=JSON.parse(fs.readFileSync(W+'/transplant/Android/assets/config/skinship_text.psb.m.json','utf8'));
const ids=new Set();
for(const tier of Object.keys(cfg)) for(const zone of Object.keys(cfg[tier])) for(const line of cfg[tier][zone]) if(line.voice) ids.add(line.voice);
// index wav files
const voiceRoot=W+'/voice';
const index=new Map();
function walk(d){ for(const e of fs.readdirSync(d,{withFileTypes:true})){ const p=path.join(d,e.name); if(e.isDirectory()) walk(p); else if(/\.at9\.wav$/i.test(e.name)){ index.set(e.name.replace(/\.at9\.wav$/i,''),p); } } }
walk(voiceRoot);
const outDir=W+'/hifi/audio';
fs.mkdirSync(outDir,{recursive:true});
const map={}; let copied=0, bytes=0;
for(const id of ids){ const src=index.get(id); if(!src) continue; const dst=path.join(outDir,id+'.wav'); if(!fs.existsSync(dst)){ fs.copyFileSync(src,dst); copied++; } bytes+=fs.statSync(dst).size; map[id]='audio/'+id+'.wav'; }
fs.mkdirSync(W+'/hifi/data',{recursive:true});
fs.writeFileSync(W+'/hifi/data/voice_map.json', JSON.stringify(map,null,1),'utf8');
// copy configs needed by dialog
for(const [src,dst] of [
  ['/transplant/Android/assets/config/skinship_text.psb.m.json','/hifi/data/skinship_text.json'],
  ['/transplant/Android/assets/config/skinship_lot.psb.m.json','/hifi/data/skinship_lot.json'],
  ['/transplant/Android/assets/config/skinship_mouth.psb.m.json','/hifi/data/skinship_mouth.json'],
  ['/transplant/Android/assets_eluna/webgl/data/hit_zones.json','/hifi/data/hit_zones.json']
]) fs.copyFileSync(W+src, W+dst);
console.log('voices='+ids.size+' copiedFiles='+copied+' totalMB='+(bytes/1048576).toFixed(1));
console.log('data files: '+fs.readdirSync(W+'/hifi/data').join(', '));
