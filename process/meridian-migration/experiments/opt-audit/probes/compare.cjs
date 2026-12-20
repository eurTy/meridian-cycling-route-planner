const fs=require('fs'),assert=require('assert/strict'),path=require('path'),zlib=require('zlib')
const dir=path.resolve(__dirname,'../results'),old=path.resolve(__dirname,'../../analysis-v1.1.5/results')
function get(name,root=dir){return JSON.parse(fs.readFileSync(path.join(root,name+'.json'),'utf-8'))}
const modes=['cycle-main','cycle-low-climb','cycle-shortest']
const details=[]
for(const [batch,type]of [['final18','单段'],['finalSplit','三段'],['toursBase','七段']]){
 const rows=get(batch+'/results').results
 for(let row of rows){
  let rerun=false
  if(row.error){
   const run=get('specific/results').results.find(x=>JSON.stringify(x.points)===JSON.stringify(row.points)&&JSON.stringify(x.order)===JSON.stringify(row.order))
   assert(run?.incomplete && !run.error)
   row=run
   rerun=true
  }
  assert(!row.error&&!row.ascentFail&&!row.distanceFail&&!row.lostFocus&&!row.changed&&!row.cacheMiss)
  const valid=!row.incomplete
  const count=Object.values(row.second).flatMap(x=>x.requests).length
  if(valid)assert.equal(count,0)
  const data=modes.map(mode=>{
   let x=row.readings[mode],y=row.second[mode]
   for(const t of [x,y]){
    assert(t.visible)
    if(valid)assert(t.segments.every(s=>s===mode))
    else assert.deepEqual(t.visibleState.status,['ready','no-route','no-route'])
   }
   assert(x.stops.join('|')===y.stops.join('|')&&x.stops.join('|')===row.readings[modes[0]].stops.join('|'))
   assert(x.km===y.km&&x.ascent===y.ascent)
   return {mode,km:x.km,ascentM:x.ascent,knownOnly:x.partial,secondRequests:y.requests.length,secondReadyMs:y.ready}
  })
  if(valid){
   assert(data[2].km<=Math.min(data[0].km,data[1].km))
   assert(data[1].ascentM<=Math.min(data[0].ascentM,data[2].ascentM))
  }
  details.push({title:row.place,number:row.index,type,valid,rerun,data})
 }
}
const clean=details.filter(x=>x.valid),all=clean.flatMap(x=>x.data)
const summary={total:details.length,valid:clean.length,partial:all.filter(x=>x.knownOnly).length,second:all.length,extra:all.reduce((n,x)=>x.secondRequests+n,0),incomplete:details.filter(x=>!x.valid).length}
assert.equal(summary.total,39)
assert.equal(summary.valid,38)
assert(get('specific/results').results.some(x=>x.acceptAndUndo))
const side=root=>({
  sevenLegs:get('toursBase',root).second,
  sevenLegsWithProbe:get('tours',root).second,
  gainNoise:get('algorithms',root).noise.map(x=>[x.noise,x.forward.up,x.reverse.down]),
  gaps:get('algorithms',root).stop.split,
  sampledTerrain:get('terrain',root).tile.map(x=>[x.tag+1,x.up,x.down]),
  projection:get('bench',root).runs.at(-1),
  timedPreview:get('drag',root).slow.map(x=>[x.delay,x.toFast]),
  contours:get('real-contours',root).info,
  syntheticRings:get('contours',root).spikes,
  save64MiB:get(root===dir?'gpkg-after':'gpkg-before')[3],
  minWindow:get('ui',root).layout.min200,
  archive:get('pack')[root===dir?'current':'previous']
})
const before=side(old), after=side(dir)
for(const [result,directory]of [[before,'dist/'],[after,'dist/opt-audit/pack/']]){
 const data=fs.readFileSync(directory+'win-unpacked/resources/app.asar')
 assert.equal(data.length,result.archive.bytes)
 result.archive.deflateBytes=zlib.deflateRawSync(data,{level:6}).length
}
const extra={cooperativePreview:get('drag-abort').slow.map(x=>[x.delay,x.toFast]),slopeScans:get('slope-lab').result,projectionChecks:get('index-lab').result.map(x=>[x.name,x.queries,x.different]), contrast:Object.entries(get('ui').colors).map(([k,q])=>[k,Math.min(...Object.values(q).map(o=>o.ratio).filter(Boolean))]), offline:get('offline').offlineCore.map(({startupMs,routeMs,distanceM})=>({startupMs,routeMs,distanceM})),package:get('pack')}
const report={summary,before,after,extra,details}
fs.writeFileSync(path.join(dir,'comparison.json'),JSON.stringify(report,null,2))
const header='样本,分段,地区,可对比,策略,公里,上升米,仅已知高程,二次切换算路请求,二次切换耗时毫秒'
const csv=details.flatMap(x=>x.data.map((t,i)=>[x.number,x.type,x.title,x.valid?'是':'否（两段未接通，仅余一段）',['大路优先','最小爬坡','最近距离'][i],t.km,t.ascentM,t.knownOnly?'是':'否',t.secondRequests,t.secondReadyMs].join(',')))
fs.writeFileSync(path.join(dir,'routes.csv'),'\uFEFF'+[header,...csv].join('\r\n')+'\r\n')
console.log(summary,before.archive.deflateBytes,after.archive.deflateBytes)
