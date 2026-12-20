const esbuild = require("esbuild"), file = "src/main/io/route-exporter.ts"
const path = require('node:path'), fs=require('node:fs'), cp=require("node:child_process")
const root = path.resolve('dist/.opt-1216')
function prep(id, contents) {
 const outfile=path.join(root,id+'.cjs')
 esbuild.buildSync({stdin:{contents,resolveDir:path.dirname(path.resolve(file)),loader:'ts'},bundle:true,outfile,platform:'node',format:'cjs',packages:'external',logLevel:'silent'})
 return require(outfile).generateAutoNavigationCuePoints
}
let tests=[prep('base',cp.execFileSync('git',['show','HEAD:'+file],{encoding:'utf8'})),prep('opt',fs.readFileSync(file,'utf8'))]
let times = {}
for(let size of [1000,10000,30000]){
 const coordinates=Array.from({length:size},(_,i)=>[100+i*.000045, 30, 100])
 const leg={id:'leg', fromIndex:0,toIndex:1,mode:'cycle-main',coordinates,distanceM:size*4.34,ascentM:0,descentM:0}
 const plan={id:'bench',legs:[leg],waypoints:[{id:'s',lon:100,lat:30},{id:'e',lon:coordinates.at(-1)[0],lat:30}],totalDistanceM:leg.distanceM,cuePoints:[]}
 const sample=fn=>{let t=performance.now();const cues=fn(plan); if(cues.length!==0)throw Error('unexpected');return Math.round((performance.now()-t)*100)/100}
 const timing=[[],[]]
 for(let i=0;i<5;i++) for(let j=0;j<2;j++){const index=(i+j)%2;timing[index].push(sample(tests[index]))}
 let medians=timing.map(x=>x.slice().sort((a,b)=>a-b)[2]);times[size]={timing,medians};console.log(size,medians)
}
fs.writeFileSync(path.join(root,'bench.json'), JSON.stringify(times,null,2))
