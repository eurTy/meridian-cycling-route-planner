const {write,leg,compile,rn}=require('./util.cjs'),path=require('path'),fs=require('fs')
const {Decoder,Stream}=require('@garmin/fitsdk')
const src=path.resolve('src/renderer/src/store/useAppStore.ts')
const x=compile('exporter',{ex:'src/main/io/route-exporter.ts',geo:'src/shared/geo.ts',rm:'src/shared/route-measurements.ts'})
const {syncCueDistances}=compile('cue',{},{
 stdin:{contents:fs.readFileSync(src,'utf8')+'\nexport {syncCueDistances}',loader:'ts',resolveDir:path.dirname(src)}
})
function build(lines,cues=[]) {
 const legs=lines.map((p,i)=>({...leg(p,Math.round(x.geo.computeGeodesicLengthMeters(p))),id:String(i),fromIndex:i,toIndex:i+1}))
 const waypoints=[lines[0][0],...lines.map(l=>l.at(-1))].map(([lon,lat],i)=>({id:'w'+i,lon,lat}))
 return {id:'test',name:'Audit',legs,cuePoints:cues,waypoints,totalDistanceM:legs.reduce((s,l)=>s+l.distanceM,0),totalAscentM:0,totalDescentM:0}
}
function files(plan){
 const m=x.rm.measureCompletedRoutes(plan.legs),z=x.ex.buildRouteFitBytes(plan,new Date('2026-10-01T00:00:00Z'))
 const {messages,errors}=new Decoder(Stream.fromByteArray(Array.from(z))).read()
 const out=x.ex.buildRouteGpxXml(plan)
 const gpx=[...out.matchAll(/<trkpt [^>]*>(?:<ele>([^<]*)<\/ele>)?<\/trkpt>/g)].map(([,a])=>a===undefined?null:+a)
 const gj=x.ex.buildRouteGeoJson(plan)
 return {kpi:{dist:rn(m.distanceM),up:m.ascentM,down:m.descentM},errors:errors.length,fitCues:messages.coursePointMesgs?.filter(c=>c.name==='Return').map(c=>({name:c.name,d:c.distance})),fitLast:messages.recordMesgs.at(-1).distance,fitAscent:messages.lapMesgs?.[0]?.totalAscent,gpxN:gpx.length,gpxAlt:gpx,geo:gj.features.slice(0,plan.legs.length).map(l=>({up:l.properties.ascentM,n:l.geometry.coordinates.length}))}
}
const loop=build([[[0,0,10],[.01,0,10],[.02,0,10],[.01,0,10],[0,0,10]]],[{lon:.01,lat:0,type:'water',id:'cue',name:'Return',distanceM:3336}])
const data={cue:{before:files(loop),after:files({...loop,cuePoints:syncCueDistances(loop.cuePoints,loop.legs)})}}
const lr=[[0,0,0],[.001,0,0],[.002,0,0]],rs=[[.002,0,3],[.003,0,3],[.004,0,3]]
data.seam=files(build([lr,rs]))
const line=Array.from({length:201},(_,i)=>[0,i*10/111195,100+i*.6+(i%2)*.65])
data.rise=files(build([line]));delete data.rise.gpxAlt
const gap=build([[[0,0],[.01,0],[.02,0]]]);gap.legs[0].parts[0].source='amap-cycling'
data.unknown=files(gap)
const test=[[[0,0,3],[.01,0,8]],[[.01,0,8],[.02,0,9]]]
data.gate=[0,1.99,2.01,3.1].map(dx=>{const plan=build(test);plan.legs[1].coordinates[0]=[.01+dx/111195,0,8];return [dx,x.geo.navigationExportIssue(plan.legs)||'OK']})
write('exports',data)
console.log(JSON.stringify(data))