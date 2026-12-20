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
function trend(sub,threshold=1.5) {
 let total=0,fall=0,start=sub[0][2],dir=0,extreme=start
 for(const p of sub){
 const z=p[2]
 if(!dir && Math.abs(z-start)>threshold){dir=Math.sign(z-start);extreme=z}
 if(!dir)continue
 if((z-extreme)*dir>0)extreme=z
 else if((extreme-z)*dir>threshold) {
  dir===1 ? total+=extreme-start : fall+=start-extreme
  start=extreme;extreme=z;dir=-dir
 }
 }
 const last=sub.at(-1)[2]
 if (last>start)total+=last-start;else fall+=start-last
 return {total,fall}
}
function compare(t){
 let total=0,fall=0,net=0,runs=0
 const edges=g.unknownGradeEdges(t.parts)
 const {line}=eq.assessElevations(t.coordinates,edges)
 for(const {start,end} of eq.elevationRuns(line,edges)){
 const v=trend(line.slice(start,end+1))
 total+=v.total;fall+=v.fall;net+=line[end][2]-line[start][2];runs++
 }
 const {ascentM:up,descentM:down}=g.computeElevationGain(t.coordinates,0,t.coordinates.length-1,edges)
 return {km:rn(t.distanceM/1000,2),vertices:t.coordinates.length,up,down,net,runs,imbalance:rn(up-down-net),alt:rn(total),altDown:rn(fall),altImbalance:rn(total-fall-net),delta:rn(total-up)}
}
function collect(name,split=false) {
 const r=read('results/'+name+'/results.json').results,studies=[],joins=[]
 let match=0,nonmatch=0
 for(const o of r){
 if(o.error)continue
 const tracks=read('work/'+name+'/'+String(o.index).padStart(3,'0')+'.json')
 for(const m of modes){
  const group=tracks.filter(t=>t.mode===m)
  if(group.length!==(split?3:1)) continue
  const near=(t,stop)=>{const [y,x]=stop.split(',').map(Number);return g.fastHaversineMeters(x,y,...t.coordinates[0].slice(0,2))}
  const legs=o.readings[m].stops.slice(0,-1).map(stop=>group.slice().sort((a,b)=>near(a,stop)-near(b,stop))[0])
  if(new Set(legs).size!==legs.length) continue
  for(const t of legs)studies.push({place:o.place,mode:m,...compare(t)})
  const k=rm.measureCompletedRoutes(legs)
  if (k.ascentM!==o.readings[m].ascent || Math.abs(k.distanceM/1e3-o.readings[m].km)>.03) {nonmatch++;continue}
  match++
  for(let i=1;i<legs.length;i++) {
   const l=legs[i-1],r=legs[i],a=l.coordinates.at(-1),b=r.coordinates[0]
   const dx=g.fastHaversineMeters(a[0],a[1],b[0],b[1]),dz=Math.abs(a[2]-b[2])
   joins.push({place:o.place,mode:m,i,dx:rn(dx),dz:rn(dz),bothZ:Number.isFinite(dz),exact:dx===0&&a[2]===b[2],open:g.navigationExportIssue(legs)===undefined})
  }
 }
 }
 return {match,nonmatch,studies,joins,imbalance:numbers(studies.map(s=>Math.abs(s.imbalance))),completeImbalance:numbers(studies.filter(s=>s.runs===1).map(s=>Math.abs(s.imbalance))),
  alt:numbers(studies.map(s=>s.delta)),xySame:joins.filter(j=>!j.dx).length,exact:joins.filter(j=>j.exact).length,small:joins.filter(j=>j.bothZ&&!j.exact&&j.dz<=1&&j.dx<=2).length,
  xy:numbers(joins.map(j=>j.dx)),z:numbers(joins.filter(j=>j.bothZ).map(j=>j.dz))}
}
for(const k of ['local18','traces18','split18'])all[k]=summarize(k)
all.segments=collect('traces18')
all.joins=collect('split18',true)
for(const [k,{rows,studies,joins,...m}] of Object.entries(all))console.log(k,JSON.stringify(m))
console.log('largest deviations',all.segments.studies.sort((a,b)=>Math.abs(b.imbalance)-Math.abs(a.imbalance)).slice(0,3))
write('desktop-review',all)