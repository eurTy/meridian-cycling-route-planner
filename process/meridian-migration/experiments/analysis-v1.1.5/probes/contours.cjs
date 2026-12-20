const {shared,write,rn}=require('./util.cjs')
const {cq,tp}=shared()
const mc=require('maplibre-contour').default
const {PbfReader}=require('pbf'),{VectorTile}=require('@mapbox/vector-tile')
const W=256
function decode(arrayBuffer){
 if(!arrayBuffer.byteLength)return []
 const tile=new VectorTile(new PbfReader(new Uint8Array(arrayBuffer))),l=tile.layers.contours
 if(!l)return []
 return Array.from({length:l.length},(_,i)=>l.feature(i)).flatMap(f=>f.loadGeometry().map(g=>({
  ele:f.properties.ele,n:g.length,xy:g.map(p=>[rn(p.x/l.extent),rn(p.y/l.extent)])})))
}
function compress(path) {
 const x=path.xy
 return {level:path.ele,n:x.length,from:x[0],to:x.at(-1),sample:x.filter((p,i)=>i===0||i%Math.ceil(x.length/32)===0||i===x.length-1)}
}
async function simulate(elevation,dx=0,detail=false,z=15){
 const level=detail?cq.lowReliefIntervals[z]:cq.contourIntervalsFor('auto')[z]||[200,200]
 const manager=new mc.LocalDemManager({demUrlPattern:'unit/{z}/{x}/{y}',cacheSize:16,maxzoom:15,timeoutMs:5000,encoding:'terrarium'})
 const surface=new mc.HeightTile(W,W,(x,y)=>Math.round(256*elevation(x+W*dx+.5,y+.5))/256)
 manager.fetchAndParseTile=async(_,tx,ty)=>({width:W,height:W,data:Float32Array.from({length:W*W},(_,i)=>surface.get((tx-2-dx)*W+i%W,(ty-2)*W+Math.floor(i/W)))})
 const {arrayBuffer}=await manager.fetchContourTile(z,2+dx,2,{levels:level},new AbortController())
 const after=cq.filterContourTile(arrayBuffer,detail,surface,level[0])
 const fallback=!detail&&!!cq.lowReliefUrl('dem-contour://'+z+'/'+(2+dx)+'/2?surface=5',after,'dem-contour://{z}/{x}/{y}?surface=5&detail')
 return {spacing:level[0],raw:decode(arrayBuffer).length,visible:decode(after).map(compress),fallback}
}
async function run(){
 const d={normal:[],detail:[],render:[],spikes:[],ridge:[]}
 const slope=(x,y)=>390+.04*x+.14*y
 for(const x of [0,1]) {
   const norm=await simulate(slope,x)
   const detail=await simulate(slope,x,true)
   d.normal.push(norm);d.detail.push(detail)
   d.render.push(norm.fallback?detail.visible:norm.visible)
 }
 for(const base of [-200,0,400,3000,5000]){
   const noise=(x,y)=>base+4*Math.sin(x/4)*Math.cos(y/4)
   const out=await simulate(noise)
   d.spikes.push({base,before:out.raw,after:out.visible.length,afterDetail:(await simulate(noise,0,true)).visible.length})
   const ridge=(x,y)=>base+(x-129-20*Math.sin(y/41))*.25
   const r=await simulate(ridge)
   d.ridge.push({base,before:r.raw,after:r.visible.length})
 }
 console.log(d.normal.map(o=>[o.visible.map(l=>l.level),o.fallback]),d.detail.map(o=>o.visible.map(l=>l.level)),d.render.map(ls=>ls.map(l=>[l.level,...l.from,...l.to])))
 console.log(d.spikes,d.ridge)
 write('contours',d)
}
run().catch(e=>{console.error(e);process.exitCode=1})