const {compile,leg,write,numbers,rn}=require('./util.cjs'),fs=require('node:fs'),path=require('node:path')
const src=path.resolve('src/renderer/src/store/useAppStore.ts')
const {createSnapshot,syncCueDistances,measureCompletedRoutes,projectOnCompletedRoute,normalizeRouteElevations,sampleRouteElevation,computeElevationStats,computeGeodesicLengthMeters,analyzeElevations}=compile('perf',{},{
 stdin:{contents:fs.readFileSync(src,'utf8')+'\nexport {createSnapshot,syncCueDistances,measureCompletedRoutes,projectOnCompletedRoute,normalizeRouteElevations,computeElevationStats,computeGeodesicLengthMeters,analyzeElevations}\nexport {sampleRouteElevation} from "../components/elevation-profile"',loader:'ts',resolveDir:path.dirname(src)}
})
let sink=0
function time(fn,repeat=20,per=1){
 for(let j=0;j<3;j++)sink+=fn()
 const a=[]
 for(let i=0;i<repeat;i++){
  const start=performance.now()
  for(let j=0;j<per;j++)sink+=fn()
  a.push((performance.now()-start)/per)
 }
 return numbers(a)
}
const point=i=>[112+i*.000125,25+.0006*Math.sin(i/27),200+65*Math.sin(i/110)+4*Math.cos(i/16)+.35*Math.sin(i/1.47)]
const runs=[]
for (const count of [2000,10000,40000,100000]) {
 const t=Array.from({length:count+1},(_,i)=>point(i))
 const legs=[]
 for(let j=0;j<count;j+=10000){
  const c=t.slice(j,j+10001)
  legs.push({...leg(c,computeGeodesicLengthMeters(c)),id:'leg'+j})
 }
 const cues=Array.from({length:30},(_,i)=>{const [lon,lat]=t[Math.floor((i+.5)*count/30)];return {id:'c'+i,type:'water',lon,lat,distanceM:1}})
 const s={waypoints:legs.map(m=>({lat:m.coordinates[0][1],lon:m.coordinates[0][0]})),legs,cuePoints:cues,routeName:'probe'}
 const v=measureCompletedRoutes(legs)
 const out={count,legs:legs.length,distanceM:rn(v.distanceM),cacheHit:time(()=>measureCompletedRoutes(legs).distanceM,20,100),
   rebuild:time(()=>measureCompletedRoutes(legs.slice()).distanceM),
   analysis:time(()=>analyzeElevations(t).ascentM),
   chart:time(()=>sampleRouteElevation(legs,610,v.distanceM,[]).length),
   oneProjection:time(()=>projectOnCompletedRoute(legs,cues[0].lon,cues[0].lat)?.distanceM||0),
   cues30:time(()=>syncCueDistances(cues,legs)[0].distanceM,15),
   snapshotMs:time(()=>createSnapshot(s).legs[0].coordinates.length),
   serialization:time(()=>JSON.stringify(legs).length,10)}
 global.gc();global.gc()
 const before=process.memoryUsage().heapUsed
 global.retained=Array.from({length:25},()=>createSnapshot(s))
 global.gc();global.gc()
 out.extraHeapMiB=rn((process.memoryUsage().heapUsed-before)/1048576)
 const a=global.retained
 if(a[0].legs[0].coordinates[0]===legs[0].coordinates[0]||a[0].legs[0].coordinates!==a[1].legs[0].coordinates)throw Error('unexpected checkpoint')
 global.retained=undefined
 runs.push(out)
 console.log(count,Math.round(v.distanceM/1000),out.rebuild.p50,out.oneProjection.p50,out.cues30.p50,out.snapshotMs.p50,out.extraHeapMiB)
}
const loop=[leg([[0,0,10],[.01,0,10],[.02,0,10],[.01,0,10],[0,0,10]],4448)]
const cp={lon:.01,lat:0,type:'water',name:'return',distanceM:3336}
const sync=syncCueDistances([cp],loop)[0]
const shifted=syncCueDistances([cp],[leg([[1,1,10],[1.02,1.01,10]],2500)])[0]
const flat=[leg([[0,0,0],[.01,0,0]],1112)]
const partial=syncCueDistances([cp],[{...flat[0],isPending:true}])[0]
const cueCase={cp,sync,shifted,partial,projected:projectOnCompletedRoute(loop,.01,0)}
console.log('cue',JSON.stringify(cueCase))
write('paired-bench',{platform:process.platform,node:process.version,runs,cueCase,sink})
