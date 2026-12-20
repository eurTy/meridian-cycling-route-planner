const fs=require('node:fs'),path=require('node:path'),os=require('node:os'),assert=require('node:assert/strict')
const {folder}=require('./util.cjs')
const { _electron }=require('playwright-core')
const out=path.join(folder,'results','ui')
fs.mkdirSync(out,{recursive:true})
const sleep=t=>new Promise(done=>setTimeout(done,t))
const profileForTest=()=>fs.mkdtempSync(path.join(os.tmpdir(),'meridian-audit-'))
function clean(profile) {
 assert.equal(path.dirname(path.resolve(profile)),path.resolve(os.tmpdir()))
 assert.match(path.basename(profile),/^meridian-audit-[A-Za-z0-9]+$/)
 fs.rmSync(profile,{force:true,recursive:true,maxRetries:4})
}
async function withWindow(task){
 const profile=profileForTest()
 let app,win
 try{
   const env={...process.env,ROADPLAN_ALLOW_MULTI_INSTANCE:'1',AMAP_WEB_SERVICE_KEY:''}
   for(const k of ['ROADPLAN_HIDDEN_FIXTURE','ROADPLAN_BROUTER_URL','ELECTRON_RENDERER_URL']) delete env[k]
   app=await _electron.launch({executablePath:path.resolve('dist/opt-audit/pack/win-unpacked/RoadPlan Studio.exe'),
     args:['--proxy-server=http://127.0.0.1:1','--disable-background-networking','--user-data-dir='+profile,'--offline-routing'],env})
   assert.equal(path.resolve(await app.evaluate(({app})=>app.getPath('userData'))),profile)
   win=await app.firstWindow()
   await win.bringToFront()
   win.setDefaultTimeout(8000)
   const ready=async()=>{await win.waitForFunction(()=>window.__roadplanMap?.getSource('planner-route')&&document.visibilityState==='visible',null,{timeout:20000});await sleep(2350)}
   await ready()
   const resize=async(w,h,z=1)=>{await app.evaluate(({BrowserWindow},[w,h,z])=>{const a=BrowserWindow.getAllWindows()[0];a.setContentSize(w,h);a.webContents.setZoomFactor(z)},[w,h,z]);await sleep(360)}
   const frame=async name=> win.screenshot({path:path.join(out,name+'.png'),scale:'css'})
   const point=async(pos,first=false,expected=first?1:2)=>{
     await win.evaluate(pos=>{const m=window.__roadplanMap;m.jumpTo({center:pos,zoom:12})},pos)
     await sleep(290)
     const p=await win.evaluate(pos=>{const m=window.__roadplanMap,q=m.project(pos),r=m.getCanvas().getBoundingClientRect();return [q.x+r.x,q.y+r.y]},pos)
     if(first)await win.mouse.dblclick(...p,{delay:45})
     else await win.mouse.click(...p)
     await win.waitForFunction(n=>document.querySelectorAll('[data-stop-coordinates]').length===n,expected)
     await sleep(330)
   }
   const place=async()=>{ await point([115.849,28.677],true);await point([115.93,28.679])
     await win.waitForFunction(()=>!document.querySelector('[data-testid^="leg-progress-"]')&&document.querySelector('[data-testid="elevation-chart-container"] canvas'),null,{timeout:20000})
     await win.evaluate(()=>window.__roadplanMap.fitBounds([[115.845,28.65],[115.94,28.699]],{padding:{left:385,top:110,bottom:214,right:100},duration:0}))
     await win.mouse.move(830,490)
     await sleep(550)
   }
   await task({app,win,ready,resize,frame,place,point,profile})
 }finally{if(app) await app.close();clean(profile)}
}
module.exports={sleep,withWindow,out}