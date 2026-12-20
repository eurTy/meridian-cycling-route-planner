const {write,rn}=require('./util.cjs')
const fs=require('fs'),cp=require('child_process'),ts=require('typescript'),asar=require('@electron/asar')
const fileList=cp.execSync('git ls-files src',{encoding:'utf8'}).trim().split(/\r?\n/).filter(p=>!/^src\/tests\/|\/__tests__\/|\.test\.|\.d\.ts$/.test(p)&&/\.tsx?$/.test(p))
const mods=[],functions=[],features=[]
const clean=s=>s?String(s).slice(0,65):''
for(const src of fileList) {
 const t=fs.readFileSync(src,'utf8')
 const sf=ts.createSourceFile(src,t,ts.ScriptTarget.Latest,true)
 const line=n=>sf.getLineAndCharacterOfPosition(n).line+1
 const count=match=>(t.match(match)||[]).length
 const names=['selectMeasuredLegs','useAppStore','useEffect','useMemo','setData','computeElevationGain','measureCompletedRoutes','unknownGradeEdges','createSnapshot','cloneCoords','chooseCyclingStrategy']
 const calls=Object.fromEntries(names.map(k=>[k,0]))
 const item={src,loc:t.trimEnd().split('\n').length,bytes:Buffer.byteLength(t),imports:0,methods:0,branches:0}
 function walk(n){
  if(ts.isImportDeclaration(n)) item.imports++
  if(ts.isIfStatement(n)||ts.isConditionalExpression(n)||ts.isSwitchStatement(n)||ts.isCatchClause(n)) item.branches++
  if(ts.isCallExpression(n)){
   const k=n.expression.getText(sf).split('.').at(-1)
   if(names.includes(k))calls[k]++
  }
  if(ts.isFunctionLike(n)&&n.body){
    item.methods++
    const start=line(n.getStart(sf)),end=line(n.getEnd())
    const id=clean(n.name?.getText(sf)||n.parent.name?.getText(sf)||n.parent.expression?.kind===ts.SyntaxKind.Identifier&&n.parent.expression.getText(sf)||'<callback>')
    if(end-start>=80)functions.push({src,id,start,end,loc:end-start+1})
  }
  ts.forEachChild(n,walk)
 }
 walk(sf)
 mods.push({...item,calls:Object.fromEntries(Object.entries(calls).filter(([k,n])=>n>0))})
}
mods.sort((a,b)=>b.loc-a.loc); functions.sort((a,b)=>b.loc-a.loc)
const app='dist/opt-audit/pack/win-unpacked/resources/app.asar', stats={},big=[],pkg=JSON.parse(asar.extractFile(app,'package.json'))
const tree=asar.getRawHeader(app).header
function scan(tree,prefix=''){
 for(const [k,v] of Object.entries(tree.files||{})){
  const name=prefix+k
  if(v.files)scan(v,name+'/')
  else{
   const key=name.split('/'),group=(key[0]==='node_modules'?key.slice(1,key[1].startsWith('@')?3:2).join('/'):key[0]==='out'?key.slice(0,2).join('/'):key[0])
   const o=stats[group]??={group,bytes:0,files:0,maps:0,tests:0,typed:0}
   const n=v.size||0
   o.bytes+=n;o.files++
   if(name.endsWith('.map'))o.maps+=n
   if(name.match(/\/(tests?|examples?|__tests__|bench(mark)?s?|docs)\//i))o.tests+=n
   if(name.endsWith('.d.ts'))o.typed+=n
   if(n>420000)big.push({name,n})
  }
 }
}
scan(tree)
const totals=Object.values(stats).sort((a,b)=>b.bytes-a.bytes),top=big.sort((a,b)=>b.n-a.n)
const appSummary={version:pkg.version,bytes:fs.statSync(app).size,...Object.fromEntries(['bytes','maps','tests','typed','files'].map(k=>['all_'+k,totals.reduce((s,q)=>s+q[k],0)]))}
const overall={files:mods.length,loc:mods.reduce((s,f)=>s+f.loc,0),directories:Object.fromEntries(['main','renderer','shared','preload'].map(n=>[n,mods.filter(f=>f.src.startsWith('src/'+n+'/')).reduce((s,x)=>s+x.loc,0)]))}
write('structure',{overall,modules:mods,functions,appSummary,totals,top})
console.log(overall,mods.slice(0,7).map(m=>[m.src,m.loc,m.imports,m.branches,m.calls]),functions.slice(0,12).map(q=>[q.id,q.start,q.loc]))
console.log(appSummary,totals.slice(0,9).map(a=>[a.group,a.bytes,a.maps]),top.slice(0,10))
