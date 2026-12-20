const {withWindow,out,sleep}=require('./window.cjs')
const {write,rn}=require('./util.cjs'),{PNG}=require('playwright-core/lib/utilsBundle')
const selectors={
 sidebar:'#workbench',search:'.search-island',tools:'.project-tools',layers:'.layer-tools',mode:'.mode-switch',
 title:'.brand-lockup',elevation:'.elevation-island',axis:'[data-testid="elevation-chart-container"] canvas',
 fit:'.export-fit',route:'[title="算路与缓存"]',theme:'.theme-toggle',active:'[data-cycling-strategy][aria-pressed=true]',
 inactive:'[data-cycling-strategy][aria-pressed=false]',legend:'[data-testid="plan-ascent"]',sub:'.brand-lockup>span'
}
async function observe(win){
 return win.evaluate(s=>{
 const visible=e=>e.offsetWidth&&e.offsetHeight&&!e.closest('[inert]')&&getComputedStyle(e).visibility!=='hidden'
 const rect=(e)=>{const a=e.getBoundingClientRect();return [a.x,a.y,a.width,a.height].map(Math.round)}
 const stats={w:innerWidth,h:innerHeight,dpr:devicePixelRatio,theme:document.documentElement.dataset.theme,frames:{},inactive:[],occluded:[],noNames:[],overflow:[],tiny:[]}
 for(const [k,selector]of Object.entries(s)){
 const el=document.querySelector(selector)
 if(el&&visible(el))stats.frames[k]=rect(el)
 }
 const filter=e=>(e.matches('button,select,input,summary')&&visible(e)&&!e.matches(':disabled'))
 const label=e=>(e.getAttribute('aria-label')||e.innerText||e.getAttribute('data-testid')||e.getAttribute('placeholder')||e.title||e.tagName).trim().split('\n')[0].slice(0,22)
 for(const el of document.querySelectorAll('button,select,summary,input')){
  if(!filter(el))continue
  const [x,y,w,h]=rect(el),desc=label(el)
  if(el.closest('dialog')||el.closest('details:not([open])')&&el.tagName!=='SUMMARY') continue
  if(x+w<0||y+h<0||x>innerWidth||y>innerHeight)stats.inactive.push(desc)
  else {
   const top=document.elementFromPoint(x+w/2,y+h/2)
   if(!top||(!el.contains(top)&&!top.contains(el)&&!el.closest('.maplibregl-marker')))stats.occluded.push([desc,top&&label(top)])
  }
  if(w<24||h<24)stats.tiny.push([desc,w,h])
  if(el.scrollWidth>el.clientWidth+2 && el.clientWidth>0)stats.overflow.push([desc,el.clientWidth,el.scrollWidth])
 }
 return stats
 },selectors)
}
function luminance(bytes){
 return bytes.slice(0,3).reduce((z,c,i)=>{const x=c/255;return z+[.2126,.7152,.0722][i]*(x<=.04045?x/12.92:Math.pow((x+.055)/1.055,2.4))},0)
}
async function contrast(win) {
 const boxes=await win.evaluate(s=>{
 const target=['active','inactive','fit','sub','route','legend','mode']
 const canvas=document.createElement('canvas'),ctx=canvas.getContext('2d')
 return target.flatMap(k=>{
 const el=document.querySelector(k==='mode'?s[k]+' > button[aria-pressed=false]':s[k])
 if(!el||!el.offsetWidth)return []
 const b=el.getBoundingClientRect(),style=getComputedStyle(el)
 ctx.clearRect(0,0,1,1);ctx.fillStyle=style.color;ctx.fillRect(0,0,1,1)
 let opacity=1;for(let p=el;p;p=p.parentElement)opacity*=Number(getComputedStyle(p).opacity)
 return [{k,x:Math.round(b.x+b.width/2),y:Math.round(b.y+b.height/2),opacity,
   fg:[...ctx.getImageData(0,0,1,1).data],size:style.fontSize,weight:style.fontWeight,shadow:style.textShadow}]
 })
 },selectors)
 const style=await win.addStyleTag({content:'body *{-webkit-text-fill-color:transparent !important;text-shadow:none!important}svg{visibility:hidden!important}'})
 await sleep(75)
 const img=PNG.sync.read(await win.screenshot({scale:'css'}))
 await style.evaluate(e=>e.remove())
 const ratios={}
 for(const {k,x,y,opacity,fg,size,weight,shadow} of boxes){
   const colors=[-2,0,2].flatMap(a=>[-2,0,2].map(b=>{
   const at=4*((y+a)*img.width+x+b)
   return Array.from(img.data.subarray(at,at+3))
   }))
   const bg=[0,1,2].map(i=>colors.map(c=>c[i]).sort((a,b)=>a-b)[4])
   const alpha=opacity*fg[3]/255,front=fg.slice(0,3).map((x,i)=>Math.round(alpha*x+(1-alpha)*bg[i]))
   const x1=luminance(bg),y1=luminance(front)
   ratios[k]={bg,front,ratio:rn((Math.max(x1,y1)+.05)/(Math.min(x1,y1)+.05),2),size,weight,shadow:shadow!=='none'}
 }
 return ratios
}
withWindow(async({app,win,resize,frame,place})=>{
 const cdp=await win.context().newCDPSession(win)
 const data={layout:{},colors:{},motion:{},focus:{},ax:{},cams:{}}
 const save=()=>write('ui',data)
 await resize(1440,900)
 data.version=await app.evaluate(({app})=>[app.getVersion(),process.versions.electron])
 data.layout.empty=await observe(win)
 const active=()=>win.evaluate(()=>{
   const a=document.activeElement,s=getComputedStyle(a)
   return {target:a.getAttribute('aria-label')||a.getAttribute('data-testid')||(a.innerText||'').slice(0,16)||a.tagName,inside:!!a.closest('dialog'),outline:[s.outlineStyle,s.outlineWidth,s.outlineColor],shadow:s.boxShadow}
 })
 const ax=async name=>{
   const {nodes}=await cdp.send('Accessibility.getFullAXTree')
   const a=nodes.filter(n=>!n.ignored && ['button','link','checkbox','textbox','combobox','searchbox','slider','switch','Canvas'].includes(n.role?.value))
   data.ax[name]={count:a.length,noName:a.filter(n=>!n.name?.value).map(n=>n.role.value),names:a.map(n=>n.name?.value||'-').filter(v=>v.length<30)}
 }
 const act=win.locator('[title="算路与缓存"]')
 await frame('empty')
 await place()
 const targets=()=>win.evaluate(()=>{const a=document.querySelector('[data-testid="elevation-chart-container"] canvas');return {tag:a.tagName,tabIndex:a.tabIndex,ariaLabel:a.getAttribute('aria-label'),role:a.getAttribute('role'),name:a.getAttribute('title'),slider:document.querySelectorAll('[role=slider],input[type=range]').length,tabbables:a.parentElement.querySelectorAll('button,a,input,[tabindex]').length}})
 data.chart=await targets()
 await ax('planner')
 await win.locator('.brand').focus()
 data.focus.planner=[]
 for(let i=0;i<42;i++){
   await win.keyboard.press('Tab')
   const s=await active()
   data.focus.planner.push(s)
   if(s.target==='收起侧栏')break
 }
 await act.click()
 await win.locator('dialog[open]').waitFor()
 await sleep(320)
 data.focus.dialogInitial=await active()
 data.focus.tabs=[]
 for(let i=0;i<18;i++){
   await win.keyboard.press('Tab')
   const s=await active();data.focus.tabs.push(s)
 }
 await ax('settings')
 await win.locator('dialog[open]').evaluate(e=>{for(const n of e.querySelectorAll('div'))n.scrollTop=0})
 await sleep(130)
 await frame('settings-light')
 await win.keyboard.press('Escape')
 await sleep(202)
 data.focus.escape=await active()
 await win.mouse.move(740,430)
 const background=async color=>{
  await win.evaluate(color=>{const m=window.__roadplanMap,l=m.getStyle().layers.find(l=>l.type==='background')
   if(!l){m.addLayer({id:'probe-only',type:'background',paint:{'background-color':color}},m.getStyle().layers[0].id)}
   else m.setPaintProperty(l.id,'background-color',color)
  },color);await sleep(320)
 }
 for(const t of ['light','dark']) {
   if(await win.evaluate(()=>document.documentElement.dataset.theme)!==t)await win.getByTestId('theme-toggle').click()
   await win.mouse.move(730,440)
   await sleep(310)
   data.layout[t]=await observe(win)
   for(const [k,color] of [['paper','#f8f5ef'],['forest','#17382a'],['water','#98d8ec']]){
    await background(color)
    data.colors[t+'-'+k]=await contrast(win)
    if((t==='dark'&&k==='paper')||(t==='light'&&k==='forest'))await frame(t+'-'+k)
   }
   save()
 }
 await win.emulateMedia({reducedMotion:'reduce'})
 await act.click()
 await sleep(260)
 data.motion=await win.evaluate(()=>({reduce:matchMedia('(prefers-reduced-motion:reduce)').matches,animation:getComputedStyle(document.querySelector('dialog[open]>div')).animationDuration,transition:getComputedStyle(document.querySelector('[title="算路与缓存"]')).transitionDuration,activeAnimations:document.getAnimations().length}))
 await frame('settings-dark')
 await win.keyboard.press('Escape')
 await win.mouse.move(825,420)
 await background('#f8f5ef')
 await win.emulateMedia({forcedColors:'active'})
 await sleep(220)
 data.layout.forced=await observe(win)
 await frame('forced')
 await win.emulateMedia({forcedColors:'none',reducedMotion:'no-preference'})
 for(const [k,w,h,z] of [['min',1024,700,1],['zoom125',1440,900,1.25],['zoom150',1440,900,1.5],['zoom200',1440,900,2],['min200',1024,700,2]]) {
    await resize(w,h,z);await sleep(280)
    data.layout[k]=await observe(win)
    await frame(k)
    save()
 }
 await resize(1440,900,1)
 await cdp.send('Emulation.setDeviceMetricsOverride',{width:320,height:700,deviceScaleFactor:1,mobile:false})
 await sleep(460)
 data.layout.extreme=await observe(win)
 await frame('extreme')
 await cdp.send('Emulation.clearDeviceMetricsOverride')
 save()
 console.log(JSON.stringify([data.version,data.chart,data.focus.dialogInitial,data.focus.escape,data.motion]))
}).catch(e=>{console.error(e);process.exitCode=1})