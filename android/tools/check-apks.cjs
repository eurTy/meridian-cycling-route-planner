const fs=require('node:fs'),zip=require('jszip'),crypto=require('node:crypto'),assert=require('node:assert/strict')
const read=p=>fs.readFileSync(p)
const sha=b=>crypto.createHash('sha256').update(b).digest('hex')
async function run(){
 const summary={}
 const jar=read('brouter-core/libs/brouter-1.7.10-meridian.jar')
 const meta=JSON.parse(read('brouter-core/upstream.json'))
 assert.equal(sha(jar),meta.coreSha256)
 const j=await zip.loadAsync(jar)
 assert.equal(Object.keys(j.files).length,119)
 for(const patch of meta.patches)assert.equal(sha(await j.file(patch.name).async('nodebuffer')),patch.sha256)
 for(const variant of ['release']){
   const filename='Meridian-Android-0.3.0-arm64-'+variant+'.apk'
   const b=read('deliverables/v0.3.0/'+filename)
   const a=await zip.loadAsync(b,{checkCRC32:true})
   const assets={},d=Object.keys(a.files)
   const file=async f=>a.file(f).async('nodebuffer')
   const libraries=d.filter(p=>p.endsWith('.so'))
   assert(libraries.some(f=>f.endsWith('libmaplibre.so')))
   assert(libraries.every(p=>p.startsWith('lib/arm64-v8a/')))
   const brf=d.filter(p=>p.endsWith('.brf'))
   assert.equal(brf.length,3)
   assert.equal(d.filter(p=>p.endsWith('.rd5')).length,0)
   for(const name of [...brf,'assets/profiles2/lookups.dat','assets/nanchang.geojson','assets/style.json','assets/mainland.json','assets/engine.txt','assets/NOTICE.txt','assets/BRouter-LICENSE.txt']) {
     const data=await file(name)
     if(name.endsWith('engine.txt')) {
       const normalized=b=>b.toString().trim().split(/\r?\n/).filter(Boolean)
       assert.deepEqual(normalized(data),normalized(read('app/src/main/'+name)).filter(s=>!s.endsWith('.rd5')))
     } else assert(data.equals(read('app/src/main/'+name)))
     if(/\.(brf|rd5|dat)$/.test(name))assert(data.equals(read('../dist/brouter-core/'+name.slice(7))))
     assets[name]={bytes:data.length,sha256:sha(data)}
   }
   const classes=d.filter(p=>p.match(/^classes\d*\.dex$/))
   const dex=Buffer.concat(await Promise.all(classes.map(file)))
   for (const name of ['Lbtools/router/RoutingEngine;','Lbtools/router/BRouterStructureGrades;','Lcn/meridian/pocket/Engine;','Lcn/meridian/pocket/RoutingCoordinator;','Lcn/meridian/pocket/MeridianDb_Impl;','Lcn/meridian/pocket/AmapGateway;','Lcn/meridian/pocket/Portable;','Lcn/meridian/pocket/SegmentStore;','Lorg/maplibre/android/maps/MapView;'])assert(dex.includes(Buffer.from(name)))
   assert(!dex.includes(Buffer.from('Lroadplan/routing/ParentBoundRouteServer;')))
   summary[variant]={filename,bytes:b.length,sha256:sha(b),libraries,classes,assets}
 }
 fs.writeFileSync('deliverables/v0.3.0/test/packages.json',JSON.stringify(summary,null,2))
 fs.writeFileSync('deliverables/v0.3.0/SHA256SUMS.txt',Object.values(summary).map(o=>o.sha256+'  '+o.filename+'\n').join(''))
 console.log('Core 119 classes, '+meta.patches.length+' patch hashes, arm64 APK, assets + desktop profiles OK, no bundled RD5')
}
run().catch(e=>{console.error(e);process.exitCode=1})
