const {withWindow,out,sleep}=require('./window.cjs'),{write}=require('./util.cjs'),fs=require('fs'),path=require('path')
withWindow(async({app,win,resize,frame,place})=>{
  const take=async key=>{
    const bytes=await app.evaluate(async({BrowserWindow})=>{const im=await BrowserWindow.getAllWindows()[0].webContents.capturePage();return im.toPNG().toString('base64')})
    fs.writeFileSync(path.join(out,key+'.png'),Buffer.from(bytes,'base64'))
  }
  const data={}
  await resize(1440,900)
  await place()
  const active=()=>win.evaluate(()=>{
    const e=document.activeElement
    const up=[]
    for(let a=e;a&&up.length<4;a=a.parentElement){
      const s=getComputedStyle(a)
      up.push([a.tagName,s.outlineStyle,s.outlineWidth,s.boxShadow,s.borderColor])
    }
    return [e.tagName,e.getAttribute('aria-label')||e.title?.slice(0,12),e.matches(':focus-visible'),up]
  })
  const entry=win.locator('button[title="算路与缓存"]')
  await entry.focus()
  await win.keyboard.press('Space')
  await sleep(300)
  data.arrive=await active()
  await win.keyboard.press('Escape');await sleep(300)
  data.returned=await active()
  await win.locator('[aria-label="搜索地址、地标或经纬度"]').focus()
  await win.keyboard.press('Tab')
  await win.keyboard.press('Shift+Tab')
  data.search=await active()
  await frame('focus-search')
  await win.keyboard.type('28.60, 115.83')
  await win.keyboard.press('Enter')
  await sleep(520)
  data.searchResult=await win.evaluate(()=>({buttons:[...document.querySelectorAll('.search-island button')].map(b=>b.textContent.slice(0,38)),active:document.activeElement?.tagName}))
  await frame('search-result')
  await win.keyboard.press('Escape');await sleep(280)
  await win.getByTestId('theme-toggle').click()
  await win.mouse.move(850,440)
  const before=()=>win.evaluate(()=>{const m=window.__roadplanMap,b=document.querySelector('[data-testid="elevation-chart-container"] canvas')?.getBoundingClientRect()
   return {w:innerWidth,h:innerHeight,chart:b?[b.width,b.height]:[],lat:m.getCenter().lat,lon:m.getCenter().lng,z:m.getZoom(),
    start:[...document.querySelectorAll('.maplibregl-marker')].map(m=>m.getBoundingClientRect()).map(b=>[b.x,b.y]).slice(0,5),
    input:document.querySelector('.search-bar input')?.getBoundingClientRect().width,tools:document.querySelector('.project-tools')?.getBoundingClientRect().right}})
  data.positions={}
  for(const [k,w,h,z] of [['normal',1440,900,1],['zoom150',1440,900,1.5],['zoom200',1440,900,2],['min200',1024,700,2]]){
    await resize(w,h,z)
    await sleep(240)
    data.positions[k]=await before()
    await take(k+'-native')
  }
  await resize(1440,900,1);await sleep(280)
  await win.locator('[aria-label="收起侧栏"]').click();await sleep(370)
  data.fold=await before()
  await win.locator('[aria-label="展开侧栏"]').click();await sleep(380)
  const c=win.locator('[data-testid="elevation-chart-container"] canvas'),b=await c.boundingBox()
  data.interaction=[await before()]
  await win.mouse.move(b.x+b.width*.7,b.y+45);await sleep(460);data.interaction.push(await before())
  await win.mouse.click(b.x+b.width*.7,b.y+45);await sleep(900);data.interaction.push(await before())
  await win.mouse.move(b.x+b.width*.4,b.y+45);await sleep(380);data.interaction.push(await before())
  await win.mouse.down();await win.mouse.move(b.x+b.width*.76,b.y+45,{steps:12});await sleep(150)
  await frame('chart-drag');await win.mouse.up()
  write('interactions',data)
  console.log(data.returned.slice(0,3),data.searchResult,data.positions.min200)
}).catch(e=>{console.error(e);process.exitCode=1})