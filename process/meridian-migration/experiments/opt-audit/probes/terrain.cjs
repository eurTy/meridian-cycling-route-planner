const {shared,rn,write,leg,folder}=require('./util.cjs')
const {rt,rm,geo:g,tp,ep}=shared()
const p=require('node:path'),fs=require('node:fs')
const f=fs.existsSync(p.join(__dirname,'sample.png'))?p.join(__dirname,'sample.png'):'dist/.verify-1.1.5/sample.png'
const raw=fs.readFileSync(f),png=require('playwright-core/lib/utilsBundle').PNG.sync.read(raw)
const real=Float32Array.from({length:65536},(_,i)=>png.data[i*4]*256+png.data[i*4+1]+png.data[i*4+2]/256-32768)
const fixture={z:12,x:3366,y:1707,sha256:require('node:crypto').createHash('sha256').update(raw).digest('hex'),min:Math.min(...real),max:Math.max(...real),resolution:tp.terrainResolution(12,1707)}
fixture.repaired=tp.repairTerrain(real,256,fixture.resolution)
const ideal=Float32Array.from({length:65536},(_,i)=>100+120*Math.max(0,1-Math.abs(i%256-127.5)/64))
const xy=(x,y)=>[(3366+x/256)/4096*360-180,Math.atan(Math.sinh((1-2*(1707+y/256)/4096)*Math.PI))*180/Math.PI]
const row=(n,y=128.5)=>Array.from({length:n+1},(_,i)=>xy(16.5+223*i/n,y))
async function run(points,tag,get=()=>real,zones=[],part={}) {
 const d=g.computeGeodesicLengthMeters(points)
 const orig=[leg(points,d,'cycle-low-climb','amap-cycling')]
 Object.assign(orig[0].parts[0],part)
 const keys=[]
 const t=await rt.terrainProfile(orig,[],zones,async key=>{keys.push(key);return get(key)},new AbortController().signal)
 if(!t)return {keys,tag,none:true}
 const m=rm.measureCompletedRoutes(t),q=t[0].coordinates
 let valid=0,longest=0
 for(let i=1;i<q.length;i++){
   const step=g.computeGeodesicLengthMeters([q[i-1],q[i]]);longest=Math.max(longest,step)
   if(Number.isFinite(q[i-1][2])&&Number.isFinite(q[i][2])) valid+=step
 }
 const chart=ep.sampleRouteElevation(t,610,d,[],orig).filter(Boolean)
 return {tag,n:q.length,tiles:keys.length,d:rn(d),longest:rn(longest),validM:rn(valid),known:q.filter(h=>h.length===3).length,partial:m.partialElevation,
  up:m.ascentM,down:m.descentM,profiles:m.profiles.length,baseZ:orig[0].coordinates.filter(h=>h.length===3).length,
  points:chart.length,min:rn(Math.min(...chart.map(c=>c.ele))),max:rn(Math.max(...chart.map(c=>c.ele))),coloredGrades:chart.filter(p=>p.gradePct!=null).length}
}
;(async()=>{
 const out={fixture,ideal:[],tile:[],sparse:[]}
 for(const n of [1,2,4,8,16,32,64,112,223,446,892]) {
   out.ideal.push(await run(row(n),n,()=>ideal))
   out.tile.push(await run(row(n),n))
 }
 for(const y of [20.5,75.5,110.5,168.5,210.5])out.sparse.push([await run(row(2,y),y),await run(row(223,y),y)])
 out.partial=await run([xy(248,128),xy(280,128),xy(330,128)],'second-tile-failed',k=>{if(k.includes('/3366/'))return real;throw Error('simulated')})
 out.unknown=await run(row(10),'unknown',()=>real,[],{gradeUnknown:true})
 out.ferry=await run(row(10),'ferry',()=>real,[],{ferry:{bicycle:'yes'}})
 out.privacy=await run(row(10),'privacy',()=>real,[{shapeType:'circle',coordinates:[xy(100,100)],radiusM:300,enabled:true}])
 const before=performance.now()
 const delayed=rt.terrainProfile([leg([xy(20,100),xy(100,100),xy(340,100)],12000,'cycle-main','amap-cycling')],[],[],async k=>{if(k.includes('/3367/')){await new Promise(r=>setTimeout(r,400));throw Error('simulated')}return real},new AbortController().signal)
 await delayed;out.batchLatencyMs=rn(performance.now()-before)
 console.log(fixture,out.tile.map((a,i)=>[a.n,a.up,a.down,a.max,out.ideal[i].up]),out.partial,out.unknown,out.privacy,out.batchLatencyMs)
 write('terrain',out)
})().catch(e=>{console.error(e);process.exitCode=1})