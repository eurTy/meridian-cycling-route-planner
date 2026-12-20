// Execute read-only slices of the pinned Windows implementation against its regression fixtures.
const path=require('path'),fs=require('fs')
const root=path.resolve(process.argv[2]||'..')
const dep=require('node:module').createRequire(path.join(root,'package.json'))
const git=require('child_process').execFileSync('git',['rev-parse','HEAD'],{cwd:root}).toString().trim()
if(git!=='8f681a19bcab8a6463f8aefb1e23c0469323e75b')throw Error('Run against desktop v1.1.0 at 8f681a1')
const source=fs.readFileSync(path.join(root,'src/main/routing/brouter-service.ts'),'utf8')
const fn=source.slice(source.indexOf('function applyStructureElevations('),source.indexOf('function hasRouteElevationGaps('))
const text=[
 "import {parseTags,structureKind} from './src/main/routing/structure-access'",
 "import {computeGeodesicLengthMeters,fastHaversineMeters} from './src/shared/geo'",
 "export {computeElevationStats} from './src/shared/geo'",
 "export {retracedBends} from './src/shared/route-bends'",
 "export {chooseCyclingStrategy} from './src/main/routing/cycling-strategy'",
 source.match(/const ROUTE_CHUNK_JOIN_M = [0-9.]+/)[0],
 'export '+fn
].join('\n')
const js=dep('esbuild').buildSync({stdin:{contents:text,resolveDir:root,loader:'ts'},bundle:true,platform:'node',format:'cjs',write:false,logLevel:'silent'})
const desktop={exports:{}}
new Function('module','exports','require',js.outputFiles[0].text)(desktop,desktop.exports,dep)
const {applyStructureElevations,computeElevationStats,retracedBends,chooseCyclingStrategy}=desktop.exports
const structures=[],strategies=[],bends=[]
function structure(id,points,tags){
 const line=structuredClone(points)
 const rows=tags.map((name,i)=>({slice:line.slice(i,i+2),tags:'highway=cycleway '+(name?name+'=yes':'' )}))
 applyStructureElevations(rows,line)
 const {ascentM,descentM}=computeElevationStats(line)
 structures.push({id,points,edgeTags:rows.map(r=>r.tags.trim()),expected:{z:line.map(p=>p[2]??null),ascentM,descentM}})
}
const t=Array.from({length:13},(_,i)=>[20+i/1000,i===3?40.0005:40,i<=1?10:i>=11?15:i%2?220:-30])
const tunnel=['',...Array(10).fill('tunnel'),'']
structure('tunnel-both-portals',t,tunnel)
structure('tunnel-reverse',[...t].reverse(),tunnel)
structure('tunnel-clipped',t.slice(4),tunnel.slice(4))
structure('canyon-bridge-to-tunnel',[[20,45,120],[20.001,45,120],[20.006,45,20],[20.011,45,132],[20.013,45,200],[20.021,45,108],[20.022,45,108]],['','bridge','bridge','tunnel','tunnel',''])
const road=(distanceM,ascentM,mainRoadM)=>({distanceM,ascentM,mainRoadM,elevationSource:'local-brouter',secondaryRoadM:0,classifiedM:distanceM,continuityM:0})
for(const [id,base,alts] of [
 ['long',road(240000,2450,145000),[road(246500,1870,188000),road(250001,1200,220000)]],
 ['short',road(18000,700,5000),[road(18800,390,5100),road(19000,200,5400)]],
 ['long-climb',road(131849.732,1183,91000),[road(132526.280,950,87000)]],
 ['missing-grade',road(32000,140,23000),[road(32700,undefined,15000)]]]){
 for(const mode of ['cycle-main','cycle-low-climb','cycle-shortest']){
  strategies.push({id:id+'-'+mode,mode,base,candidates:alts,expectedIndex:chooseCyclingStrategy(mode,base,alts)})
 }
}
const p=(x,y=0,z)=>[x/111320,y/111320,...(z==null?[]:[z])]
for(const [id,line,via] of [
 ['spur',[p(0),p(100),p(100,30),p(100,70),p(100.2,51),p(100),p(180)],[p(50),p(100,30),p(100,70),p(140)]],
 ['hairpin',[p(0),p(90),p(91,2),p(90,4),p(0,4)],[p(91,2)]],
 ['climbing',[p(0,0,5),p(90,0,11),p(0,0,17)],[p(90)]],
 ['short-snap',[p(0),p(100),p(100,10),p(100),p(150)],[p(100,10)]]]){
 bends.push({id,line,via,expectedRemoved:retracedBends(line,via)})
}
const result={version:1,desktop:git,crs:'WGS84 lon,lat[,heightM]',source:['src/tests/brouter-profile.test.ts','src/tests/cycling-strategy.test.ts','src/tests/route-bends.test.ts'],structures,strategies,bends}
fs.mkdirSync('golden',{recursive:true})
fs.writeFileSync('golden/windows-v1.1.0.json',JSON.stringify(result,null,2)+'\n')
console.log(structures.map(v=>[v.id,v.expected.ascentM,v.expected.descentM]),strategies.map(v=>[v.id,v.expectedIndex]),bends.map(v=>[v.id,v.expectedRemoved]))
