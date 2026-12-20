const {compile,numbers,write,folder}=require('./util.cjs')
const fs=require('node:fs'),path=require('node:path')
const src=path.resolve('src/shared/geo.ts'),s=fs.readFileSync(src,'utf8')
const original=require('node:child_process').execFileSync('git',['show','HEAD:src/shared/geo.ts'],{encoding:'utf8'})
function build(name,contents){
 return compile(name,{}, {stdin:{contents:contents+'\nexport {steepIntervals, prepareTrack}',resolveDir:path.dirname(src),loader:'ts'}})
}
const org=build('slope-orig',original), alt=build('slope-alt',s)
const result=[],fail=[]
let sum=0
function test(z,ls){
 let ok=0,risks=0,pts=0
 for(const track of ls){
   const x=org.steepIntervals(track),y=alt.steepIntervals(track)
   if(JSON.stringify(x)!==JSON.stringify(y))fail.push([z,ok,x.length,y.length])
   else ok++
   risks+=x.length;pts+=track.line.length
 }
 result.push({name:z,n:ls.length,ok,risks,pts})
}
const real=[]
for(const n of ['traces18','split18','tours']){
 const dir=path.join(folder,'../analysis-v1.1.5/work',n),tracks=[]
 for(const file of fs.readdirSync(dir).filter(k=>/^\d+\.json$/.test(k))){
  const ts=JSON.parse(fs.readFileSync(path.join(dir,file)))
  for(const t of ts){
    if(!t.coordinates||t.coordinates.length<2)continue
    tracks.push(org.prepareTrack(t.coordinates,org.unknownGradeEdges(t.parts)))
  }
 }
 test(n,tracks)
 if(n==='tours')real.push(...tracks)
}
let seed=14570
const rnd=()=>((seed=(Math.imul(seed,1664525)+1013904223)>>>0)/2**32)
const fakes=Array.from({length:1000},(_,i)=>{
 let y=0,z=-180+8000*rnd(),g=.4*rnd()-.2
 const line=Array.from({length:10+Math.floor(rnd()*800)},(_,j)=>{
   if(j%25===0)g=.45*rnd()-.225
   const d=i%3===0?25:(rnd()<.005?0:55*rnd())
   y+=d/111195;z+=d*g
   return rnd()<.008?[90,y]:[90,y,z]
 })
 return org.prepareTrack(line)
})
test('random',fakes)
let sink=0
function speed(list){
 const res={n:list.length}
 for(const [name,func] of Object.entries({original:org.steepIntervals,cursor:alt.steepIntervals})){
   const samples=[]
   for(let k=-6;k<24;k++){
    const start=performance.now()
    for(const t of list)sink+=func(t).length
    if(k>=0)samples.push(performance.now()-start)
   }
   res[name]=numbers(samples)
 }
 return res
}
const long=org.prepareTrack(Array.from({length:100001},(_,i)=>[112+i*.000125,25+.0006*Math.sin(i/27),200+65*Math.sin(i/110)+4*Math.cos(i/16)+.35*Math.sin(i/1.47)]))
test('synthetic-large',[long])
const bench={tour: speed(real),large:speed([long])}
console.log(result,fail.slice(0,5),bench)
write('slope-lab',{result,errors:fail.length,bench,sink})
if(fail.length)process.exitCode=1
