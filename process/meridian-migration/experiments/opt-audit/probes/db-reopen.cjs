const {compile,numbers,write,folder}=require('./util.cjs'),fs=require('fs'),path=require('path'),crypto=require('crypto'),assert=require('node:assert/strict')
const {db}=compile('gpkg',{db:'src/main/db/geopackage.ts'},{define:{'import.meta.url':'__filename'}})
const list=[]
async function run(){
for(const size of [1,8,32,64]){
 const store=new db.GeoPackageStore()
 const file=path.join(folder,'work',crypto.randomUUID()+'.gpkg')
 try{
 await store.openOrCreate(file)
 store.db.run('CREATE TABLE synth (payload BLOB); INSERT INTO synth VALUES (zeroblob('+size*1024*1024+'));')
 let records=[], disk=[],exports=[],latency=[]
 const commit=store.db.export.bind(store.db)
 store.db.export=()=>{const t=performance.now();const result=commit();exports.push(performance.now()-t);return result}
 for(let i=0;i<3;i++){
 const t=performance.now(), turn=new Promise(resolve=>setTimeout(()=>resolve(performance.now()-t),0))
 const hash=await store.save();records.push(performance.now()-t);latency.push(await turn)
 const t2=performance.now();assert.equal(hash,db.sha256Buffer(fs.readFileSync(file)));disk.push(performance.now()-t2)
 }
 const reopened=new db.GeoPackageStore()
 try {
   await reopened.openOrCreate(file)
   assert.equal(reopened.db.exec('SELECT length(payload) FROM synth')[0].values[0][0],size*1024*1024)
   assert.equal(reopened.db.exec('PRAGMA integrity_check')[0].values[0][0],'ok')
 } finally {reopened.db?.close()}
 list.push({size,reopened:true,ms:numbers(records).p50,eventLoop:numbers(latency).p50,exportMs:numbers(exports).p50})
 }finally{store.db?.close();fs.rmSync(file,{force:true})}
}console.log(list);write('gpkg-'+process.argv[2],list)}
run().catch(err=>{console.error(err);process.exitCode=1})
