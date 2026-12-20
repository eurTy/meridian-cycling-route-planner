const {shared,write,rn,numbers}=require('./util.cjs'),fs=require('fs'),path=require('path'),crypto=require('crypto')
const {cq,tp}=require('../../analysis-v1.1.5/work/lib.cjs')
const mc=require('maplibre-contour').default
const {PbfReader}=require('pbf'),{VectorTile}=require('@mapbox/vector-tile'),{PNG}=require('playwright-core/lib/utilsBundle')
const base='dist/.terrain-real/'
const names=['global-test','hill-test','river-test']
function decode(buf) {
 if(!buf.byteLength)return []
 const layer=new VectorTile(new PbfReader(new Uint8Array(buf))).layers.contours
 if(!layer)return []
 return Array.from({length:layer.length},(_,i)=>layer.feature(i)).flatMap(f=>f.loadGeometry().map(r=>({ele:Number(f.properties.ele),xy:r.map(p=>[p.x/layer.extent,p.y/layer.extent])})))
}
const send=async dir=>{
 const directory=path.resolve(base+dir)
 const ids=new Set(fs.readdirSync(directory).filter(s=>/^[0-9]+-[0-9]+-[0-9]+\.png$/.test(s)).map(x=>x.slice(0,-4)))
 const storage=new Map(),tiles=new Map(),pairings=[],stats=[],manifest=[]
 const mgr=new mc.LocalDemManager({demUrlPattern:'dem-shared://{z}/{x}/{y}',encoding:'terrarium',maxzoom:15,cacheSize:100,timeoutMs:12000})
 const load=(z,x,y)=>{
   const id=[z,x,y].join('-')
   if(storage.has(id))return storage.get(id)
   const data=fs.readFileSync(path.join(directory,id+'.png')),png=PNG.sync.read(data)
   if(png.width!==256||png.height!==256)throw Error('size '+id)
   const tile=mc.decodeParsedImage(256,256,'terrarium',png.data)
   for(let i=0;i<65536;i++)if(png.data[4*i+3]!==255)tile.data[i]=NaN
   const corrected=tp.repairTerrain(tile.data,256,tp.terrainResolution(z,y))
   storage.set(id,tile)
   manifest.push({dir,id,bytes:data.length,sha:crypto.createHash('sha256').update(data).digest('hex'),corrected})
   return tile
 }
 mgr.fetchAndParseTile=async(z,x,y)=>load(z,x,y)
 for(const id of ids) {
   const [z,x,y]=id.split('-').map(Number)
   if(z<10)continue
   const sub=Array.from({length:9},(_,i)=>[z,x+i%3-1,y+Math.floor(i/3)-1])
   if(!sub.every(a=>ids.has(a.join('-'))))continue
   const s=mc.HeightTile.combineNeighbors(sub.map(c=>mc.HeightTile.fromRawDem(load(...c))))
   const normal=cq.contourIntervalsFor('auto')
   const get=async(detail)=>{
    const levels=detail?cq.lowReliefIntervals[z]:normal[z]||normal[10]
    const {arrayBuffer}=await mgr.fetchContourTile(z,x,y,{levels},new AbortController())
    const filtered=cq.filterContourTile(arrayBuffer,detail,s,levels[0])
    return {interval:levels[0],size:filtered.byteLength,raw:decode(arrayBuffer),paths:decode(filtered)}
   }
   const start=performance.now(),main=await get(false)
   const fallback=!!cq.lowReliefUrl('dem-contour://'+[z,x,y].join('/')+'?surface=5',new ArrayBuffer(main.size),'dem-contour://{z}/{x}/{y}?surface=5&detail')
   const result=fallback?await get(true):main
   const elapsed=performance.now()-start
   stats.push({dir,id,z,x,y,fallback,interval:result.interval,ms:rn(elapsed),paths:result.paths.length,main:main.paths.length,raw:main.raw.length,rawFinal:result.raw.length,bytes:result.size})
   tiles.set(id,{...result,...{normal:main},z,x,y,id,fallback})
 }
 function touches(paths,axis,border){
   const hits=[]
   for(const {ele,xy} of paths){
    for(let i=1;i<xy.length;i++){
      const a=xy[i-1],b=xy[i]
      const aa=a[axis],bb=b[axis]
      if(aa===bb||Math.min(aa,bb)>border||Math.max(aa,bb)<border)continue
      const pos=a[1-axis]+(border-aa)/(bb-aa)*(b[1-axis]-a[1-axis])
      if(pos<=.004||pos>=.996)continue
      if(!hits.some(q=>q.ele===ele&&Math.abs(pos-q.pos)<.0003))hits.push({ele,pos})
    }
   }
   return hits
 }
 for(const [id,a] of tiles)for(let axis=0;axis<2;axis++){
   const b=tiles.get([a.z,a.x+1-axis,a.y+axis].join('-'))
   if(!b)continue
   const border=(l,k)=>touches(l.paths,axis,k)
   const left=border(a,1),right=border(b,0)
   const has=(src,q)=>src.some(u=>u.ele===q.ele&&Math.abs(u.pos-q.pos)<.00195)
   const unpairedLeft=left.filter(q=>!has(right,q)),unpairedRight=right.filter(q=>!has(left,q))
   const lost=unpairedLeft.concat(unpairedRight)
   if(!lost.length&&!left.length&&!right.length){pairings.push({id,dir,b:b.id,axis,available:0});continue}
   let fallbackHits=0
   const rawA=touches(a.raw,axis,1),rawB=touches(b.raw,axis,0)
   const rawKeep=unpairedLeft.filter(p=>has(rawB,p)).length+unpairedRight.filter(p=>has(rawA,p)).length
   const same=a.interval===b.interval
   const wideMatch=(src,q)=>src.some(u=>u.ele===q.ele&&Math.abs(u.pos-q.pos)<=.01)
   const loose=left.filter(q=>!wideMatch(right,q)).length+right.filter(q=>!wideMatch(left,q)).length
   if(a.interval!==b.interval){
    const tile=a.interval>b.interval?a:b
    const small=Math.min(a.interval,b.interval)
    const levels=cq.lowReliefIntervals[tile.z]
    if(!levels||levels[0]!==small)throw Error('bad levels')
    const {z,x,y}=tile
    const s=mc.HeightTile.combineNeighbors(Array.from({length:9},(_,i)=>mc.HeightTile.fromRawDem(load(z,x+i%3-1,y+Math.floor(i/3)-1))))
    const {arrayBuffer}=await mgr.fetchContourTile(z,x,y,{levels},new AbortController())
    const dbl=touches(decode(cq.filterContourTile(arrayBuffer,true,s,small)),axis,tile===a?1:0)
    fallbackHits=(tile===a?unpairedRight:unpairedLeft).filter(t=>has(dbl,t)).length
   }
   pairings.push({id,dir,b:b.id,axis,available:left.length+unpairedRight.length,intervals:[a.interval,b.interval],unpaired:lost.length,lost:lost.slice(0,4),fallbackHits,rawKeep,same,loose})
 }
 return {stats,pairings,manifest}
}
;(async()=>{
const packs=[];for(const dir of names)packs.push(await send(dir))
const stats=packs.flatMap(b=>b.stats),pairs=packs.flatMap(b=>b.pairings),manifest=packs.flatMap(b=>b.manifest)
const sum=(list,k)=>list.reduce((s,e)=>s+(e[k]||0),0)
const info={tiles:stats.length,inputs:manifest.length,bytes:sum(manifest,'bytes'),raw:sum(stats,'raw'),main:sum(stats,'main'),detail:stats.filter(q=>q.fallback).length,final:sum(stats,'paths'),pairings:pairs.length,withLines:pairs.filter(r=>r.available>0).length,totalMatchedOrUnmatched:sum(pairs,'available'),unmatched:sum(pairs,'unpaired'),pairMismatch:pairs.filter(p=>p.unpaired>0).length,edgesDifferent:pairs.filter(p=>p.intervals&&p.intervals[0]!==p.intervals[1]).length,sameModeNoMatch:sum(pairs.filter(r=>r.same),'unpaired'),sameModeRawMatch:sum(pairs.filter(r=>r.same),'rawKeep'),looseNoMatch:sum(pairs,'loose'),detailRecover:sum(pairs,'fallbackHits'),solverMs:numbers(stats.map(r=>r.ms))}
write('paired-oldct',{info,stats,pairs,manifest})
console.log(JSON.stringify(info),JSON.stringify(pairs.find(p=>p.fallbackHits>0)))
})().catch(e=>{console.error(e);process.exitCode=1})