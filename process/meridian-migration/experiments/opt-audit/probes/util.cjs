const path=require('node:path'),fs=require('node:fs'),build=require('esbuild').buildSync
const folder=path.resolve(__dirname,'..')
function write(base,results) {
 const file=path.join(folder,'results',base+'.json')
 fs.writeFileSync(file,JSON.stringify(results,null,2))
 return file
}
function compile(id,entries,opts={}) {
 const outfile=path.join(folder,'work',id+'.cjs')
 const content= Object.entries(entries).map(([name,p])=>'export * as '+name+' from "./'+p+'"').join('\n')
 build({stdin:{contents:content,resolveDir:process.cwd(),loader:'ts'},tsconfig:'tsconfig.web.json',
   bundle:true,platform:'node',format:'cjs',target:'node22',outfile,alias:{'@shared':path.resolve('src/shared'),'@renderer':path.resolve('src/renderer/src')},
   external:['electron','react','react-dom','zustand','better-sqlite3','chart.js','maplibre-gl'],...opts})
 delete require.cache[outfile]
 return require(outfile)
}
const shared=()=>compile('lib',{geo:'src/shared/geo.ts',rm:'src/shared/route-measurements.ts',eq:'src/shared/elevation-quality.ts',
     str:'src/main/routing/cycling-strategy.ts',rt:'src/renderer/src/components/route-terrain.ts',ep:'src/renderer/src/components/elevation-profile.ts',
     cq:'src/shared/contour-quality.ts',tp:'src/shared/terrain-quality.ts',tv:'src/renderer/src/components/terrain-view.ts'})
const rn=(n,k=3)=>Math.round(n*10**k)/10**k
const numbers=arr=>{if(!arr.length)return {n:0};const a=arr.slice().sort((a,b)=>a-b),pct=x=>rn(a[Math.max(0,Math.ceil(x*a.length)-1)])
return {n:a.length,min:pct(0),p50:pct(.5),p95:pct(.95),max:pct(1),mean:rn(a.reduce((a,b)=>a+b,0)/a.length)}}
const leg=(coordinates,dist,mode='cycle-main',source='local-brouter')=>({mode,coordinates,distanceM:dist,ascentM:0,descentM:0,risks:[],parts:[{startIndex:0,endIndex:coordinates.length-1,source}]})
module.exports={folder,write,compile,shared,rn,numbers,leg}