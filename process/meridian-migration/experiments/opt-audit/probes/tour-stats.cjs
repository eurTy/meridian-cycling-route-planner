const {shared,leg,rn,numbers,write,folder}=require('./util.cjs'),fs=require('node:fs'),path=require('node:path')
const {geo:g,eq,rm}=shared()
const read=s=>JSON.parse(fs.readFileSync(path.join(folder,s),'utf8')),modes=['cycle-main','cycle-low-climb','cycle-shortest']
const all={}
function summarize(name){
 const r=read('results/'+name+'/results.json').results
 const s={name,groups:r.length,errors:r.filter(o=>o.error).map(o=>[o.place,o.error]),lossFocus:r.filter(o=>o.lostFocus).length,ascentFail:r.filter(o=>o.ascentFail).length,distanceFail:r.filter(o=>o.distanceFail).length,changed:r.filter(o=>o.changed).length}
 for (const t of ['readings','second']){
 const A=r.filter(o=>!o.error).flatMap(q=>Object.values(q[t]))
 const sw=r.filter(o=>!o.error).flatMap(q=>q.order.slice(t==='second'?0:1).map(m=>q[t][m]))
 const E=sw.flatMap(q=>q.events)
 s[t]={all:A.length,partial:A.filter(q=>q.partial).length,calls:A.reduce((n,v)=>n+v.requests.length,0),ipc:numbers(A.flatMap(q=>q.requests.map(r=>r.elapsed))),
  switchTime:numbers(sw.map(v=>v.ready)),updates:numbers(sw.map(q=>q.events.filter(e=>e[0].startsWith('planner-')).length)),
  longTasks:numbers(E.filter(e=>e[0]=='long').map(e=>e[2])),
  setData:Object.fromEntries(['planner-route','planner-risks','planner-route-review'].map(k=>{
  const e=E.filter(f=>f[0]===k);return [k,{total:e.length,identical:e.filter(p=>p[3]).length,totalChars:e.reduce((n,p)=>n+(p[4]||0),0)}]}))}
 }
 s.rows=r.map(o=>({place:o.place,kmClimb:modes.map(m=>[o.readings[m]?.km,o.readings[m]?.ascent]),order:o.order,err:o.error}))
 return s
}
const tb=summarize('toursBase');for(const key of ['readings','second']) for(const src of Object.values(tb[key].setData)){delete src.identical;delete src.totalChars} write('toursBase',tb);write('tours',summarize('tours'))