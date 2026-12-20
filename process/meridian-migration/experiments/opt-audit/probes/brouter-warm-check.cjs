const {app,net,session}=require('electron')
const {performance}=require('node:perf_hooks')
const fs=require('node:fs'),path=require('node:path'),crypto=require('node:crypto')
const base='https://brouter.de/brouter', fixed=base+'?lonlats=6.363631,43.734857|6.367347,43.735509&profile='
const now=()=>Math.round(performance.now())
const out=x=>fs.appendFileSync(path.resolve(__dirname,'net-timings.jsonl'),JSON.stringify({time:new Date().toISOString(),...x})+'\n')
const error=e=>(String(e).match(/net::ERR_\w+/)?.[0]||e.name)
app.commandLine.appendSwitch('disable-background-networking')
app.whenReady().then(async()=>{
 const ses=session.defaultSession
 const p=await ses.resolveProxy(base)
 out({electron:process.versions.electron,proxy:p.split(';').map(q=>q.trim().split(' ')[0]),online:net.isOnline()})
 let events={},start
 const wr=ses.webRequest
 wr.onBeforeRequest((d,cb)=>cb({cancel:!d.url.startsWith(base)}))
 wr.onBeforeSendHeaders((d,cb)=>{events.beforeSend=now()-start;cb({requestHeaders:d.requestHeaders})})
 wr.onHeadersReceived((d,cb)=>{events.gotHeaders=now()-start;cb({})})
 const ask=async(label,url,options={})=>{
  start=now();events={label}
  try{
   const res=await net.fetch(url,{signal:AbortSignal.timeout(22000),credentials:'omit',redirect:'error',...options})
   events.status=res.status
   const text=await res.text()
   events.bytes=Buffer.byteLength(text)
   if(!res.ok)return
   if(!text)return true
   const v=JSON.parse(text)
   if(v.profileid&&/^custom_[A-Za-z0-9_-]{1,128}$/.test(v.profileid)){events.validId=true;return v.profileid}
   events.vertices=v.features?.[0]?.geometry?.coordinates?.length
   return events.vertices>1
  }catch(e){events.error=error(e)}
  finally{events.total=now()-start;out(events)}
 }
 await ask('rd5-metadata-first',base+'/segments4/E120_N25.rd5',{method:'HEAD'})
 if([403,429].includes(events.status))return
 const name='cycling-distance.brf'
 const script=fs.readFileSync(path.join('resources','profiles',name),'utf8')
 if(/([0-9a-f]{32}|https?:|key=|secret)/i.test(script)||script.length>5000)throw new Error('unexpected profile')
 const hash=crypto.createHash('sha256').update(script).digest('hex')
 const id=await ask('BRF-warm',base+'/profile/custom_'+hash,{method:'POST',headers:{'Content-Type':'text/plain;charset=UTF-8'},body:script})
 if([403,429].includes(events.status))return
 if(typeof id==='string')await ask('test-route',fixed+id+'&profile:roadplan_strategy=0&alternativeidx=0&format=geojson')

}).catch(e=>out({failure:error(e)})).finally(()=>app.quit())
