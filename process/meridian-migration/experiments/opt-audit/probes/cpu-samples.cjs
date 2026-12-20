const {write}=require('./util.cjs'),fs=require('node:fs'),path=require('node:path')
const dir=path.resolve(__dirname,'../work/cpu')
const a={},b={},byFile={},trace=[],tags={},paths={}
let total=0
for(const f of fs.readdirSync(dir).filter(x=>x.includes('CPU'))){
 let p=JSON.parse(fs.readFileSync(path.join(dir,f)))
 const nodes={},parent={}
 for(const n of p.nodes){
 nodes[n.id]=n
 for(const id of n.children||[])parent[id]=n.id
 }
 let count=0
 for(const n of p.nodes){
 const {functionName:k,url:u,lineNumber:l}=n.callFrame
 const key=[u,k,l+1].join(':')
 const hits=n.hitCount
 if(!hits)continue
 a[key]=(a[key]||0)+hits;b[u]=(b[u]||0)+hits
 const chain=[]
 let idx=n.id
 while(idx){chain.push(nodes[idx].callFrame.functionName||'λ');idx=parent[idx]}
 const tag=chain.includes('analyzeRoute')?'analyzeRoute':chain.includes('analyzeElevations')?'otherElevation':u.includes('maplibre')?'maplibre':u.includes('chartjs')?'chartjs':u===''?'misc':'other'
 if(tag==='analyzeRoute'){
 const up=chain.slice(chain.indexOf('analyzeRoute')+1,chain.indexOf('analyzeRoute')+6).join(' < ')
 paths[up]=(paths[up]||0)+hits
 }
 tags[tag]=(tags[tag]||0)+hits
 count+=hits
 }
 total+=count
 trace.push({file:f,ms:Math.round((p.endTime-p.startTime)/1e3),count})
}
const top=o=>Object.entries(o).sort((a,b)=>b[1]-a[1]).slice(0,24)
const out={total,trace,tags,stacks:top(paths),scripts:top(b),self:top(a)}
write('cpu-samples',out)
console.log(total,tags,top(paths).slice(0,12))