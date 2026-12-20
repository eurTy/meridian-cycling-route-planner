const {shared,rn,numbers,write,folder}=require('./util.cjs'),fs=require('fs'),path=require('path')
const {geo:g,eq}=shared()
const read=n=>JSON.parse(fs.readFileSync(path.join(folder,n+'.json')))
const unique=new Set(),rows=[]
function pivot(line,deadband=1.5,symmetric=true){
 let lo=line[0][2],hi=lo,direction=0,up=0,down=0
 let x0=lo,x1=lo
 const commit=x=>{
   if(x>=lo)up+=x-lo;else down+=lo-x
   lo=x
 }
 for(let i=1;i<line.length;i++){
   const z=line[i][2]
   if(!direction){
    if(symmetric){
      x0=Math.min(x0,z);x1=Math.max(x1,z)
      if(x1-x0>deadband){hi=z;direction=z===x1?1:-1}
    }else if(Math.abs(z-lo)>deadband){hi=z;direction=Math.sign(z-lo)}
   }else if(direction*(z-hi)>0)hi=z
   else if(direction*(hi-z)>deadband){commit(hi);hi=z;direction=-direction}
 }
 commit(line.at(-1)[2])
 return{up,down}
}
for(const batch of ['traces18','split18']){
 for(const t of read('results/'+batch+'/results').results){
   if(t.error)continue
   for(const l of read('work/'+batch+'/'+String(t.index).padStart(3,'0'))){
    const key=l.coordinates.map(p=>p[0]+','+p[1]).join('|')
    if(unique.has(key))continue
    unique.add(key)
    const gaps=g.unknownGradeEdges(l.parts)
    const {line}=eq.assessElevations(l.coordinates,gaps)
    if(line.some(p=>p[2]===undefined)||gaps?.size)continue
    const old=g.computeElevationGain(l.coordinates,0,l.coordinates.length-1,gaps),net=line.at(-1)[2]-line[0][2]
    const now=pivot(line),reverse=pivot(line.slice().reverse())
    const oldV=pivot(line,1.5,false),oldRv=pivot(line.slice().reverse(),1.5,false)
    rows.push({oneWayDiff:rn(Math.abs(oldV.up-oldRv.down)),batch,place:t.place,mode:l.mode,water:l.parts.some(p=>p.ferry),net:rn(net),oldUp:rn(old.ascentM),newUp:rn(now.up),delta:rn(now.up-old.ascentM),oldResidual:rn(Math.abs(old.ascentM-old.descentM-net)),newResidual:rn(Math.abs(now.up-now.down-net)),reverseDiff:rn(Math.abs(now.up-reverse.down))})
   }
 }
}
const summarize=rows=>({count:rows.length,delta:numbers(rows.map(r=>r.delta)),oneWay:numbers(rows.map(r=>r.oneWayDiff)),old:numbers(rows.map(r=>r.oldResidual)),proposed:numbers(rows.map(r=>r.newResidual)),reverseCheck:numbers(rows.map(r=>r.reverseDiff)),changedOverTen:rows.filter(r=>Math.abs(r.delta)>10).length})
const counts=summarize(rows),withoutWater=summarize(rows.filter(r=>!r.water))
console.log(counts,withoutWater,rows.sort((a,b)=>Math.abs(b.delta)-Math.abs(a.delta)).slice(0,2))
let seed=20261215
function rnd(){seed=(Math.imul(seed,1664525)+1013904223)>>>0;return seed/2**32}
let bad=0
for(let k=0;k<10000;k++){
 let z=50
 const line=Array.from({length:Math.floor(rnd()*160)+1},()=>[0,0,z+=Math.round((rnd()-.5)*20)*.25])
 const f=pivot(line),back=pivot(line.slice().reverse())
 if(f.up!==back.down||f.down!==back.up||f.up-f.down!==line.at(-1)[2]-line[0][2])bad++
}
const synthetic=[.59,.61,.65,.91].map(e=>({odd:e,...pivot(Array.from({length:201},(_,i)=>[0,0,100+.6*i+(i%2)*e]))}))
console.log(bad,synthetic)
write('gain-lab',{counts,withoutWater,random:{tested:10000,bad},synthetic,rows})