const {compile,write,leg,numbers,rn}=require('./util.cjs')
const {p,rm,g}=compile('drag',{p:'src/shared/route-preview.ts',rm:'src/shared/route-measurements.ts',g:'src/shared/geo.ts'})
function prepare(n){
 const c=Array.from({length:n+1},(_,i)=>[10+i/n*1.6,.002*Math.sin(i*.002),15])
 const l={...leg(c,g.computeGeodesicLengthMeters(c)),fromIndex:0,toIndex:1}
 const b=rm.prepareLegBend(l,c[Math.floor(n/2)].slice(0,2))
 const context={endpoints:[c[0].slice(0,2),c.at(-1).slice(0,2)],mergedStops:[],radiusM:5}
 return t=>p.prepareBendPreview(l,b,rm.planLegBend(l,b,t,context),t)
}
const sleep=ms=>new Promise(r=>setTimeout(r,ms))
async function trial(delay){
 const start=performance.now(),times=[],ms=()=>Math.round(performance.now()-start)
 let launch,first=new Promise(r=>launch=r),resolve,finished=new Promise(r=>resolve=r),serial=0
 const fast=prepare(800),targets=[[10.802,.015],[10.81,.04]]
 let stop=()=>{}
 const queue=new p.PreviewQueue(async legs=>{
 const slot=++serial
 times.push({at:ms(),event:'request',slot,precise:!!legs[0].precise})
 if(slot===1)launch()
 const cancelled=await new Promise(resolve=>{
 const timer=setTimeout(()=>resolve(false),slot===1?delay:25)
 stop=()=>{clearTimeout(timer);resolve(true)}
 })
 if(cancelled)return {aborted:true,segments:[]}
 return {segments:legs.map(l=>({status:'ready',coordinates:l.waypoints}))}
 },(frame,segments)=>{times.push({at:ms(),event:segments?'draw':'hint',precise:!!frame.legs[0].precise});if(segments&&frame.legs[0].precise)resolve()},()=>{times.push({at:ms(),event:'cancel'});stop()},()=>false)
 queue.move(fast(targets[0]),targets[0])
 await first;await sleep(35)
 const moved=ms()
 queue.move(fast(targets[1]),targets[1])
 await finished;queue.stop()
 return {delay,moved,toFast:times.find(t=>t.event==='draw').at-moved,toFine:times.find(t=>t.event==='draw'&&t.precise).at-moved,times}
}
;(async()=>{
 const timings=[]
 for(const n of [2000,10000,40000,100000]){
   const f=prepare(n)
   const t=[]
   for(let i=0;i<110;i++){
    const start=performance.now(),d=f([10.8+.001*i,.023])
    if(!d.precise)throw Error('no refine')
    if(i>=10)t.push(performance.now()-start)
   }
   timings.push({n,ms:numbers(t)})
 }
 const q={timings,slow:[await trial(90),await trial(650),await trial(1400)]}
 write('drag-abort',q)
 console.log(JSON.stringify(q))
})().catch(e=>{console.error(e);process.exitCode=1})
