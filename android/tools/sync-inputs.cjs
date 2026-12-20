// One-way refresh from a pinned desktop build. Android builds use only the resulting files.
const fs = require('node:fs'), path = require('node:path'), hash = x => require('node:crypto').createHash('sha256').update(x).digest('hex')
const desktop = path.resolve(process.argv[2] || '..')
const dep = require('node:module').createRequire(path.join(desktop,'package.json'))
const Zip = dep('jszip')
const dir = path.join(desktop,'dist/brouter-core')
const out = 'app/src/main/assets/'
function write(file, b) {
  fs.mkdirSync(path.dirname(file),{recursive:true})
  fs.writeFileSync(file,b)
}
const read = f => fs.readFileSync(f)
async function run() {
 const jar = await Zip.loadAsync(read(path.join(dir, 'brouter.jar')))
 const core = new Zip()
 const accept = p => /^btools\/(router|codec|mapaccess|expressions|util)\/.+\.class$/.test(p)
 const put = (p,b) => core.file(p,b,{date:new Date('2020-01-01T00:00:00Z'),createFolders:false})
 for(const [p,e] of Object.entries(jar.files)) if(accept(p))put(p,await e.async('nodebuffer'))
 const base = path.join(dir,'launcher')
 const patches = []
 for(const f of fs.readdirSync(base,{recursive:true})){
   const p = f.split(path.sep).join('/')
   if(accept(p)){const b=read(path.join(base,f));put(p,b);patches.push({name:p,sha256:hash(b)})}
 }
 const count = Object.keys(core.files).length
 if(count!==119 || patches.length!==14) throw Error('Unexpected desktop core')
 const binary = await core.generateAsync({type:'nodebuffer',compression:'DEFLATE'})
 write('brouter-core/libs/brouter-1.7.10-meridian.jar',binary)
 write('brouter-core/upstream.json',JSON.stringify({tag:'v1.7.10',desktop:'8f681a19bcab8a6463f8aefb1e23c0469323e75b',count,coreSha256:hash(binary),patches},null,2))
 write(out+'BRouter-LICENSE.txt',read(path.join(dir,'licenses/BRouter-LICENSE.txt')))
 const manifest = []
 for(const file of ['segments4/E115_N25.rd5', ...['cycling-main-road.brf','cycling-distance.brf','cycling-frontage-first.brf','lookups.dat'].map(f=>'profiles2/'+f)]){
   const b = read(path.join(dir,file)); write(out+file,b)
   manifest.push(hash(b)+' '+b.length+' '+file)
 }
 write(out+'engine.txt',manifest.join('\n')+'\n')
 console.log(count,patches.length,manifest)
}
run().catch(e=>{console.error(e);process.exitCode=1})
