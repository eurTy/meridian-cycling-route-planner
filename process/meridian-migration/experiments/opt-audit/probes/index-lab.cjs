const {shared,leg,rn,numbers,write,folder}=require('./util.cjs'),fs=require('node:fs'),path=require('node:path')
const {geo,rm}=shared(),full=rm.projectOnCompletedRoute
const dist=(a,b)=>geo.fastHaversineMeters(a[0],a[1],b[0],b[1])
const block=64
const make=(legs)=>{
 let bytes=0
 const index=rm.measureCompletedRoutes(legs).ranges.map(r=>{
   const line=legs[r.legIndex].coordinates
   const n=Math.ceil((r.endIndex-r.startIndex)/block)
   const b=new Float64Array(n*5)
   bytes+=b.byteLength
   let acc=0
   for(let i=0;i<n;i++){
     const from=r.startIndex+i*block,to=Math.min(r.endIndex,from+block)
     let x0=Infinity,x1=-Infinity,y0=Infinity,y1=-Infinity
     b[i*5+4]=acc
     for(let k=from;k<=to;k++) {
       const p=line[k]
       x0=Math.min(x0,p[0]);x1=Math.max(x1,p[0]);y0=Math.min(y0,p[1]);y1=Math.max(y1,p[1])
       if(k>from)acc+=dist(line[k-1],p)
     }
     b[i*5]=x0;b[i*5+1]=y0;b[i*5+2]=x1;b[i*5+3]=y1
   }
   return {r,line,n,b}
 })
 return {bytes,index}
}
function best({index},lon,lat) {
 const c=Math.max(0.1,Math.cos(lat*Math.PI/180));let winner,nearest=Infinity
 for(const {r,line,n,b} of index){
   const gap=i=>{
     const x=Math.max(b[i*5]-lon,0,lon-b[i*5+2])*c,y=Math.max(b[i*5+1]-lat,0,lat-b[i*5+3])
     return x*x+y*y
   }
   let near=Infinity,at=0
   for(let i=0;i<n;i++){const d=gap(i);if(d<near){near=d;at=i}}
   let picked,bestSq=Infinity,bestBlock=n
   const project=i=>{
     const lo=r.startIndex+i*block
     const coordinates=line.slice(lo,1+Math.min(lo+block,r.endIndex))
     const p=geo.computeDistanceAlongRouteMeters([{coordinates}],lon,lat)
     p.actual=b[i*5+4]
     for(let k=1;k<p.segmentEndIndex;k++)p.actual+=dist(coordinates[k-1],coordinates[k])
     const end=p.segmentEndIndex
     if(end>0)p.actual+=dist(coordinates[end-1],coordinates[end])*p.fraction
     const q=((lon-p.snappedLon)*c)**2+(lat-p.snappedLat)**2
     if(q<bestSq||q===bestSq&&i<bestBlock){picked=p;bestSq=q;bestBlock=i}
   }
   project(at)
   for(let i=0;i<n;i++)if(i!==at&&gap(i)<=bestSq+1e-20)project(i)
   const offset=geo.fastHaversineMeters(lon,lat,picked.snappedLon,picked.snappedLat)
   if(offset<nearest){
     nearest=offset
     winner={legIndex:r.legIndex,distanceM:Math.round(r.startM+picked.actual),priorM:Math.round(r.startM+Math.round(picked.actual)),snappedLat:picked.snappedLat,snappedLon:picked.snappedLon}
   }
 }
 return winner
}
let seed=20261215
function rnd(){seed=(Math.imul(1664525,seed)+1013904223)>>>0;return seed/2**32}
let sink=0
function time(fn,n=12){
 const a=[]
 for(let i=0;i<n+3;i++){const t=performance.now();sink+=fn();if(i>=3)a.push(performance.now()-t)}
 return numbers(a)
}
function compare(name,legs,qs){
 const index=make(legs)
 const count=legs.reduce((n,l)=>n+l.coordinates.length-1,0)
 const da=qs.map(q=>full(legs,...q)),db=qs.map(q=>best(index,...q))
 const q0=qs.slice(0,30)
 const old=time(()=>q0.reduce((a,q)=>a+full(legs,...q).distanceM,0))
 const scratch=time(()=>q0.reduce((a,q)=>a+best(index,...q).distanceM,0))
 const build=time(()=>make(legs).bytes)
 const different=da.map((a,i)=>+(a.distanceM!==db[i].distanceM||a.legIndex!==db[i].legIndex||Math.abs(a.snappedLon-db[i].snappedLon)>1e-8||Math.abs(a.snappedLat-db[i].snappedLat)>1e-8)).reduce((a,b)=>a+b,0)
 return {name,count,queries:qs.length,different,oldDoubleRound:db.filter(v=>v.distanceM!==v.priorM).length,worstEarlierDeltaM:Math.max(...db.map(v=>Math.abs(v.distanceM-v.priorM))),bytes:index.bytes,old,scratch,build}
}
const point=i=>[112+i*.000125,25+.0006*Math.sin(i/27),200+65*Math.sin(i/110)+4*Math.cos(i/16)+.35*Math.sin(i/1.47)]
function sample(legs){return Array.from({length:100},()=>{
 const l=legs[Math.floor(rnd()*legs.length)],p=l.coordinates[Math.floor(rnd()*l.coordinates.length)]
 return [p[0]+(rnd()-.5)*.05,p[1]+(rnd()-.5)*.05]
})}
const result=[]
for(const n of [2000,10000,40000,100000]){
 const legs=[];for(let j=0;j<n;j+=1e4){
 const line=Array.from({length:Math.min(n-j,1e4)+1},(_,i)=>point(i+j))
 legs.push(leg(line,geo.computeGeodesicLengthMeters(line)))}
 result.push(compare('synthetic-'+n,legs,sample(legs)))
}
const load=s=>JSON.parse(fs.readFileSync(path.join(folder,s+'.json'),'utf8'))
const data=load('results/tours/results')
for(const t of data.results){
 const rows=load('work/tours/'+String(t.index).padStart(3,'0')).filter(l=>l.mode==='cycle-main')
 const legs=t.points.slice(0,-1).map(p=>rows.slice().sort((a,b)=>dist(a.coordinates[0],p)-dist(b.coordinates[0],p))[0])
 if(new Set(legs).size!==7)throw Error('input')
 result.push(compare('tour-'+t.index,legs,sample(legs)))
}
write('index-lab',{block,result,sink})
for(const a of result)console.log(a.name,a.count,a.different,a.bytes,a.old.p50,a.scratch.p50,a.build.p50)
