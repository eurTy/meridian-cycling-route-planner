const {withWindow,sleep}=require('./window.cjs'),{write}=require('./util.cjs')
withWindow(async({win,app,ready,place,frame,point})=>{
 const data={}
 const read=()=>win.evaluate(async()=>{
   const db=await new Promise((resolve,reject)=>{const r=indexedDB.open('meridian-planner',1);r.onsuccess=()=>resolve(r.result);r.onerror=reject})
   const req=db.transaction('drafts').objectStore('drafts').getAll()
   const values=await new Promise((resolve,reject)=>{req.onsuccess=()=>resolve(req.result);req.onerror=reject});db.close()
   return {stops:document.querySelectorAll('[data-stop-coordinates]').length,progress:document.querySelectorAll('[data-testid^="leg-progress-"]').length,
    saved:values.map(v=>({legs:v.legs.length,stops:v.waypoints.length,cues:v.cuePoints.length}))}
 })
 await place()
 data.original=await read()
 await app.evaluate(({ipcMain})=>{
   const h=ipcMain._invokeHandlers,f=h.get('route:compute')
   h.set('route:compute',async(e,...args)=>{
     if(!globalThis.delayed){globalThis.delayed=true;await new Promise(r=>setTimeout(r,4500))}
     if(e.sender.isDestroyed())return
     return f(e,...args)
   })
 })
 await point([115.97,28.75],false,3)
 await sleep(670)
 data.pending=await read()
 await frame('draft-pending')
 await win.reload()
 await ready()
 data.afterReload=await read()
 await sleep(2500)
 data.late=await read()
 await frame('draft-reopened')
 console.log(data);write('draft',data)
}).catch(e=>{console.error(e);process.exitCode=1})