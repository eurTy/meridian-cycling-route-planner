const fs=require('fs'), {createHash}=require('crypto'), Z=require('jszip'), geo=require('./geo.cjs'),path=require('path')
const read=f=>fs.readFileSync(f), txt=f=>fs.readFileSync(f,'utf8'), hash=f=>createHash('sha256').update(read(f)).digest('hex')
async function pack(){
const files=['Meridian-Android.html','Meridian-Android-Plan.html'],zip=new Z()
for (const f of files) {
 const raw=txt(f)
 if(/@@\w+@@|__(TOPO|ICONS|JS|DATA|CSS)__|C:\\Users|C:\/Work|localhost:|127\.0\.0\.1:|<script[^>]*\ssrc=|<img[^>]*\ssrc="https?:/i.test(raw))throw Error(f+' not self-contained')
 for (const m of raw.matchAll(/href="#([\w-]+)"/g))if(!raw.includes('id="'+m[1]+'"'))throw Error(m[1])
 zip.file(f,read(f))
}
fs.copyFileSync('output/playwright/main.png','Meridian-Android-Preview.png')
zip.file('Meridian-Android-Preview.png',read('Meridian-Android-Preview.png'))
zip.file('README.md',read('lab/README.md'))
const ev=zip.folder('evidence')
for(const f of ['PocketTest.java','points.txt','coreonly.log'])ev.file(f,read('lab/'+f))
const raw=txt('lab/coreonly.log').trim().split(/\r?\n/)
const csv=['route,profile,jvm_distance_m,vertices,single_solve_ms,missing_elevation,geometry_length_m,ascent_m,descent_m']
for(const line of raw){
 const [_,id,p,m,n,t,miss]=line.match(/^(\w+)-([a-z-]+) (\d+)m (\d+)pt (\d+)ms missing=(\d+)$/)
 const a=JSON.parse(txt('lab/'+id+'-'+p+'.json'))
 if(n!=a.length||miss!=a.filter(x=>x[2]==null).length)throw Error('sample '+line)
 const v=geo.computeElevationStats(a)
 csv.push([id,p,m,n,t,miss,geo.computeGeodesicLengthMeters(a).toFixed(3),v.ascentM,v.descentM].join(','))
}
if(csv.length!==13) throw Error('samples not complete')
ev.file('candidates.csv',csv.join('\r\n')+'\r\n')
const core=await Z.loadAsync(read('lab/engine-only.jar'))
const names=Object.keys(core.files).filter(n=>n.endsWith('.class'))
if(names.length!==119||names.some(n=>/server\//.test(n)))throw Error('class set')
const inputs=['../brouter-core/brouter.jar', ...['profiles2','segments4'].flatMap(x=>fs.readdirSync('../brouter-core/'+x).filter(f=>/\.(rd5|dat|brf)$/.test(f)).map(f=>'../brouter-core/'+x+'/'+f)), 'lab/dex/classes.dex']
const manifest=['Meridian desktop v1.1.0  8f681a19bcab8a6463f8aefb1e23c0469323e75b','Engine-only jar classes: '+names.length+'; jdeps: java.base','D8 / build-tools 36.1.0 / android-36 / --release --min-api 26','JVM -Xmx256m / Desktop Windows x64 / Java 17 / 3 groups x 4 candidates','', 'SHA-256 / bytes / source',...inputs.map(f=>[hash(f),fs.statSync(f).size,f.replace('../brouter-core/','')].join('  '))]
ev.file('provenance.txt',manifest.join('\r\n')+'\r\n')
const filename='Meridian-Android-Concept.zip',buf=await zip.generateAsync({type:'nodebuffer',compression:'DEFLATE',compressionOptions:{level:7}})
fs.writeFileSync(filename,buf)
const checks=await Z.loadAsync(read(filename),{checkCRC32:true})
for(const f of files)if(!(await checks.file(f).async('nodebuffer')).equals(read(f)))throw Error('bad output')
console.log('checks OK (crc & both offline pages) '+buf.length+' bytes',Object.keys(checks.files).join(', '),csv.length-1,'profiles tested')
console.log(csv.join('\n'))
}
pack().catch(e=>{console.error(e);process.exitCode=1})
