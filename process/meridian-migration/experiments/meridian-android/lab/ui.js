const $=s=>document.querySelector(s), $$=s=>Array.from(document.querySelectorAll(s))
const phone=$('#device'),scr=$('.screen'),sheet=$('#sheet'),panel=$('#panel'),canvas=$('#basemap'),ctx=canvas.getContext('2d'),markers=$('#markers')
const icon=n=>'<svg aria-hidden="true"><use href="#i-'+n+'"></use></svg>'
const key='meridian_android_concept'
const pref=()=>{try{return localStorage.getItem(key)}catch{return null}}
let theme=pref()||'system', online=true, saved=false, saveStep=0, netTimer, toastTimer, snap=null, sheetTimer, view='home', hovered=null, markFocus=null, query='', fmt='FIT', choices=true
let s={north:false,extra:false,mode:0},historyRoutes=[], candidate=null, edit=false, backView='home'
const options=['大路优先','最小爬坡','最近距离'],bridge=n=>n?'八一大桥':'南昌大桥', panels=['home','mini','edit']
const rt=(a=s)=>data.routes[(Number(a.north)+2*Number(a.extra))+'-'+a.mode]
const km=r=>(r.m/1000).toFixed(2),diff=(a,b)=>((a-b)>=0?'+':'−')+(Math.abs(a-b)/1000).toFixed(2)+' km'
const stops=()=>s.extra?[0,1,2,3]:[0,2,3],isNight=()=>theme==='dark'||(theme==='system'&&matchMedia('(prefers-color-scheme: dark)').matches)
const col=x=>getComputedStyle(phone).getPropertyValue('--'+x).trim()
function ditto(a,b){return a.north===b.north&&a.extra===b.extra&&a.mode===b.mode}
function resetViewport(){camera={z:1,panX:0,panY:0}}
let camera={z:1,panX:0,panY:0},mat,baseCache=null,frameID=0
const mapColors=[
{base:'#f6f5ed',park:'#cbe4cc',campus:'#efeadc',shop:'#f0e6e1',water:'#9cd4e7',stream:'#9cd4e7',rail:'#c6c6bd',road:'#ffffff',outline:'#d8d6cb',line:'#e7be78',primary:'#ffdf9f',second:'#fffdf8',label:'#586961',big:'#364d4f',river:'#267c98',halo:'#fffffc',sub:'#dfddd7'},
{base:'#1f2c30',park:'#23473c',campus:'#2f393b',shop:'#343d42',water:'#123d53',stream:'#16495e',rail:'#4b5b61',road:'#35464b',outline:'#223235',line:'#425656',primary:'#836942',second:'#526360',label:'#a1b2b5',big:'#e0e8e6',river:'#78bace',halo:'#182628',sub:'#304248'}]
const layers=data.tiles.map(([x,y,o])=>[x*4096,y*4096,Object.fromEntries(Object.entries(o).map(([k,v])=>[k,new Path2D(v)]))])
data.tiles=null
function mapBase(){
 const dark=isNight(),p=mapColors[Number(dark)]
 if(baseCache&&baseCache.dark===dark)return baseCache.image
 const a=document.createElement('canvas');a.width=2048;a.height=2560
 const b=a.getContext('2d');b.scale(.125,.125);b.lineJoin='round';b.lineCap='round';b.fillStyle=p.base;b.fillRect(0,0,16384,20480)
 for(let [x,y,o]of layers){
   b.save();b.translate(x,y);b.beginPath();b.rect(-.1,-.1,4096.2,4096.2);b.clip()
   for(let k of ['campus','shop','park','water'])if(o[k]){b.fillStyle=p[k];b.fill(o[k],'nonzero')}
   for(let [k,color,w] of [['stream','water',17],['rail','rail',17],['sub','sub',22],['road','outline',26],['road','road',15],['second','outline',49],['primary','line',59],['second','second',35],['primary','primary',44]]){
    if(!o[k])continue
    b.strokeStyle=p[color];b.lineWidth=w;b.stroke(o[k])
   }
   b.restore()
 }
 baseCache={dark,image:a}
 return a
}
function layout(){
 const w=canvas.clientWidth,h=canvas.clientHeight,sh=sheet.getBoundingClientRect().height
 scr.style.setProperty('--sh',sh+'px')
 const side=sheet.offsetWidth<w*.75, rw=side?sheet.offsetLeft:w
 const top=$('.top').offsetTop+62+((edit||!online)&&panels.includes(view)?44:0),bottom=side?h-28:h-Math.min(sh,h*.54)-27
 const rh=Math.max(100,bottom-top)
 const zoom=Math.min((rw-80)/7829,Math.max(rh-54,94)/5460)*camera.z
 const padX=(rw-20)/2,padY=top+rh*.515
 const x0=Math.max(rw-16384*zoom,Math.min(0,padX-8010*zoom+camera.panX))
 const y0=Math.min(0,Math.max((side?h:h-sh)-20480*zoom,padY-9390*zoom+camera.panY))
 scr.classList.toggle('tall',!side&&bottom<top+172)
 return {w,h,rw,top,bottom,z:zoom,x0,y0,side}
}
const at=([x,y])=>[x*mat.z+mat.x0,y*mat.z+mat.y0]
const world=(x,y)=>[(x-mat.x0)/mat.z,(y-mat.y0)/mat.z]
const dist=(x,y)=>Math.hypot(x[0]-y[0],x[1]-y[1])
function closest(x,y,route){
 let min=1e7,hit,no=0
 for(let i=1;i<route.road.length;i++){
  const a=at(route.road[i-1]),b=at(route.road[i]),dx=b[0]-a[0],dy=b[1]-a[1]
  const t=Math.max(0,Math.min(1,((x-a[0])*dx+(y-a[1])*dy)/(dx*dx+dy*dy||1)))
  const p=[a[0]+t*dx,a[1]+t*dy],d=Math.hypot(x-p[0],y-p[1])
  if(d<min){min=d;hit=p;no=i}
 }
 return {d:min,hit,no}
}
const routeAt=(r,frac)=>r.road.find(p=>p[3]>=frac*r.m)||r.road.at(-1)
function path(r,width,color,dash=[]){
 ctx.lineWidth=width;ctx.lineCap='round';ctx.lineJoin='round';ctx.strokeStyle=color;ctx.setLineDash(dash)
 ctx.beginPath()
 for(let [j,p]of r.road.entries()){let [x,y]=at(p);if(j)ctx.lineTo(x,y);else ctx.moveTo(x,y)}
 ctx.stroke();ctx.setLineDash([])
}
function paint(){
 mat=layout()
 const {w,h,rw,z,x0,y0,bottom,top}=mat,dpr=Math.min(3,window.devicePixelRatio||1)
 if(canvas.width!==Math.round(w*dpr)||canvas.height!==Math.round(h*dpr)){canvas.width=Math.round(w*dpr);canvas.height=Math.round(h*dpr)}
 ctx.setTransform(dpr,0,0,dpr,0,0)
 const p=mapColors[Number(isNight())],current=edit?candidate:s
 ctx.fillStyle=p.base;ctx.fillRect(0,0,w,h)
 const hasMap=online||saveStep>=1
 if(hasMap)ctx.drawImage(mapBase(),x0,y0,16384*z,20480*z)
 else{
  ctx.strokeStyle=col('divider');ctx.lineWidth=1;ctx.beginPath()
  for(let i=0;i<w;i+=32){ctx.moveTo(i,0);ctx.lineTo(i,h)}
  for(let j=0;j<h;j+=32){ctx.moveTo(0,j);ctx.lineTo(w,j)}
  ctx.stroke()
 }
 const primary=rt(current),alt=rt({...current,north:!current.north})
 const displayAlt=(online||saveStep===2)&&(choices||edit||view==='choices')
 const busy=[]
 const roadHalo=isNight()?'#101f22eb':'#ffffffec'
 const tags=[]
 for(let n of [false,true]){
  if(!displayAlt&&n!==current.north)continue
  const r=rt({...current,north:n}),pp=routeAt(r,n?.36:.196)
  const [x,y]=at(pp), diffM=diff(r.m,primary.m)
  const choose=n===current.north, label=bridge(n)
  const cx=Math.max(54,Math.min(x,rw-68)),cy=n?y-34:y+31
  if(x<8||x>rw-5||cy<top+11||cy>bottom-8||hovered!=null||rw<292)continue
  if((cy>bottom-112&&cx>rw-117)||(!n&&cy>bottom-10))continue
  if(stops().some(k=>Math.abs(at(data.stops[k].xy)[0]-cx)<53&&Math.abs(at(data.stops[k].xy)[1]-cy)<28))continue
  busy.push([cx-45,cy-22,cx+45,cy+22])
  tags.push('<button style="left:'+cx+'px;top:'+cy+'px" class="tag '+(choose?'primary ':'')+(n?'':'below')+'" data-do="route-'+Number(n)+'" aria-label="'+(choose?'当前路线':'切换到')+label+'"><b>'+label+(choose?'':'<span>'+diffM+'</span>')+'</b></button>')
 }
 const pins=[]
 for(let [idx,k]of stops().entries()){
   const {xy,name}=data.stops[k],[x,y]=at(xy)
   busy.push([x-16,y-19,x+16,y+19])
   pins.push('<button style="left:'+x+'px;top:'+y+'px" class="mark '+(k===0?'start':k===3?'end':'')+'" data-do="pin-'+k+'" aria-label="'+name+'"><i>'+(k===0?'起':k===3?'终':idx)+'</i></button>')
 }
 ctx.lineJoin='round'
 for(let [label,u,v,type,ang] of (hasMap?data.labels:[]).slice().sort((a,b)=>Number(b[3]==='city')-Number(a[3]==='city'))){
  const [x,y]=at([u,v])
  if(x<-5||x>w+5||y<-5||y>h)continue
  if(type==='name'&&label.endsWith('大桥')&&camera.z<1.9)continue
  const big=type==='city'||type==='capital'
  const sz=big?15:type==='river'?14:type==='name'?11.5:10.5
  const half=sz*label.length/2
  if(busy.some(([l,t,r,b])=>x+half+4>l&&x-half-4<r&&y+10>t&&y-10<b))continue
  if(closest(x,y,primary).d<11||(displayAlt&&closest(x,y,alt).d<10))continue
  busy.push([x-half,y-10,x+half,y+10])
  ctx.save();ctx.translate(x,y);ctx.rotate(ang*Math.PI/180)
  ctx.textAlign='center';ctx.textBaseline='middle';ctx.font=(big?'650 ':'500 ')+sz+'px "Microsoft YaHei UI",sans-serif'
  ctx.strokeStyle=type==='river'?p.water:p.halo;ctx.lineWidth=2.6;ctx.strokeText(label,0,0)
  ctx.fillStyle=big?p.big:type==='river'?p.river:p.label;ctx.fillText(label,0,0);ctx.restore()
 }
 if(displayAlt){
   path(alt,6.3,roadHalo);path(alt,3.6,col('other'),[6,5])
 }
 path(primary,9,isNight()?'#080c1080':'#243d3c20');path(primary,7.4,roadHalo);path(primary,4.8,col('route'))
 if(edit){
   const [ex,ey]=at(routeAt(primary,.34))
   ctx.beginPath();ctx.arc(ex,ey,10,0,7);ctx.fillStyle='#fff';ctx.fill();ctx.lineWidth=4;ctx.strokeStyle=col('route');ctx.stroke()
 }
 if(hovered!==null){
   const [x,y]=at(routeAt(primary,hovered))
   ctx.beginPath();ctx.arc(x,y,7.7,0,Math.PI*2);ctx.strokeStyle='#fff';ctx.lineWidth=3;ctx.fillStyle=col('accent');ctx.fill();ctx.stroke()
 }
 markers.innerHTML=tags.join('')+pins.join('')
 drawProfile()
}
function schedule(){
 if(frameID)return
 frameID=requestAnimationFrame(()=>{frameID=0;paint()})
}
function drawProfile(){
 const el=$('#elevation')
 if(!el)return
 const w=el.clientWidth,h=el.clientHeight,dpr=Math.min(3,devicePixelRatio)
 if(!w||!h)return
 const c=el.getContext('2d')
 el.width=w*dpr;el.height=h*dpr;c.scale(dpr,dpr)
 const r=rt(),z=r.road.map(p=>p[2]),lo=Math.min(...z)-2,hi=Math.max(...z)+2
 const x=p=>(w-2)*p[3]/r.m+1,y=p=>5+(hi-p[2])*(h-23)/(hi-lo)
 c.strokeStyle=col('divider');c.lineWidth=1;c.setLineDash([3,3]);c.beginPath()
 for(let j=1;j<4;j++){c.moveTo(j*w/4,2);c.lineTo(j*w/4,h-15)}
 for(let j=1;j<=3;j++){c.moveTo(0,(h-15)*j/3);c.lineTo(w,(h-15)*j/3)}
 c.stroke();c.setLineDash([])
 const area=new Path2D()
 r.road.forEach((pt,j)=>{if(j)area.lineTo(x(pt),y(pt));else area.moveTo(x(pt),y(pt))})
 c.lineWidth=2;c.lineJoin='round';c.strokeStyle=col('line');c.stroke(area)
 area.lineTo(w,h-15);area.lineTo(1,h-15);area.closePath()
 const gr=c.createLinearGradient(0,0,0,h-10);gr.addColorStop(0,col('line')+'64');gr.addColorStop(1,col('line')+'08');c.fillStyle=gr;c.fill(area)
 c.fillStyle=col('sub');c.font='11px "Segoe UI", sans-serif'
 c.fillText('0 km',0,h-2);c.textAlign='center';c.fillText((r.m/2000).toFixed(1),w/2,h-2);c.textAlign='right';c.fillText(km(r)+' km',w,h-2)
 if(hovered!==null){
   const pt=routeAt(r,hovered)
   c.beginPath();c.lineWidth=1;c.strokeStyle=col('fg');c.moveTo(x(pt),0);c.lineTo(x(pt),h-15);c.stroke()
   c.beginPath();c.arc(x(pt),y(pt),4,0,7);c.fillStyle=col('fg');c.fill()
 }
}
const btn=(doit,label,ic='',css='ghost',other='')=>'<button data-do="'+doit+'" class="'+css+'" '+other+'>'+(ic?icon(ic):'')+label+'</button>'
const arrow=()=>icon('ChevronRight')
const hd=(title,back='home')=>'<div class="heading"><h2>'+title+'</h2>'+btn(back,'','X','','aria-label="关闭"')+'</div>'
const row=(doit,ic,title,desc='',end=arrow(),sel=false,other='')=>'<button class="row'+(sel?' selected':'')+'" data-do="'+doit+'" '+other+'>'+(ic?'<i class="deco">'+(ic.length===1?ic:icon(ic))+'</i>':'')+'<span><strong>'+title+'</strong>'+(desc?'<small>'+desc+'</small>':'')+'</span>'+end+'</button>'
const info=(ic,title,desc,warn=false)=>'<div class="info'+(warn?' warn':'')+'">'+icon(ic)+'<span><b>'+title+'</b>'+desc+'</span></div>'
const sw=b=>'<i class="switch '+(b?'on':'')+'"><i></i></i>'
const duo=(l,r)=>'<div class="btns">'+l+r+'</div>'
const full=(doit,title,ic='',disabled=false)=>duo('',btn(doit,title,ic,'btn',disabled?'disabled':''))
const fact=(txt,value)=>'<div class="fact"><span>'+txt+'</span><b>'+value+'</b></div>'
const stat=(t,b)=>'<span class="stat"><strong>'+t+'</strong><small>'+b+'</small></span>'
const line=n=>{const r=rt({...s,north:n}),selected=n===s.north
 return row('choose-'+Number(n),'Route',bridge(n),selected?'当前主线':'比主线 '+diff(r.m,rt().m),stat(km(r)+' km','爬升 '+r.up+' m'),selected)}
const head=()=>'<div class="heading"><h2>赣江两岸</h2>'+btn('strategy','<span>'+options[s.mode]+icon('ChevronDown')+'</span>','','mode')+btn('more','','Ellipsis','','aria-label="更多路书操作"')+'</div>'
const metrics=()=>'<div class="metrics">'+[[km(rt()),'km','总里程'],[rt().up,'m','累计爬升'],[rt().down,'m','累计下降']].map(([num,unit,name])=>'<div><b>'+num+'<small>'+unit+'</small></b><span>'+name+'</span></div>').join('')+'</div>'
const action=()=>'<div class="action">'+btn('points','途经点','Waypoints','icon')+btn('edit','改道','Spline','icon')+btn('undo','撤销','Undo2','icon',historyRoutes.length?'':'disabled')+btn('share','导出','Share2','btn')+'</div>'
const profile=()=>'<canvas class="chart" id="elevation" tabindex="0" role="slider" aria-label="沿海拔图查看地图位置" aria-valuemin="0" aria-valuemax="100" aria-valuenow="0"></canvas>'
const describe=()=>'<p class="desc">演示使用预先计算的路线，不获取当前位置。</p>'
function stopRows(){
 const r=rt()
 return stops().map((id,i)=>{
  const p=data.stops[id],v=r.road.reduce((a,b)=>dist(a,p.xy)<dist(b,p.xy)?a:b)
  return row('pin-'+id,id===0?'起':id===3?'终':String(i),p.name,'南昌 · '+p.region,stat((v[3]/1000).toFixed(2)+' km',i?'距起点':'出发'))
 }).join('')
}
function searchList(q){
 const ks=[1,0,2,3].filter(k=>(data.stops[k].name+'赣江 南昌 '+data.stops[k].region).includes(q.trim()))
 return ks.map(k=>row('pin-'+k,'MapPin',data.stops[k].name,data.stops[k].region,k===1&&!s.extra?'<em>可加点</em>':arrow())).join('')||'<p class="desc">样机只包含四个示例地点，试试「胜利路」。</p>'
}
function content(){
 switch(view){
 case 'home':return head()+metrics()+profile()+action()
 case 'mini':return '<div class="heading"><h2 class="smalltitle">'+km(rt())+' km　↑ '+rt().up+' m</h2>'+btn('home','展开','ChevronUp','')+btn('share','','Share2','','aria-label="导出"')+'</div>'
 case 'points':return hd('途经点 · '+stops().length)+stopRows()+duo(btn('search','加点','MapPinPlus'),btn('choices','切换路线','Route','btn'))
 case 'more':return hd('路书操作')+row('choices','Shuffle','备选路线','两条跨江走向，点选即切换')+row('strategy','SlidersHorizontal','骑行策略',options[s.mode]+' · 全程')+row('ready','CloudDownload','出发前离线检查')+row('library','FolderOpen','路书与设置')+row('mini','ChevronDown','收起路线面板')
 case 'choices':return hd('选择跨江路线')+line(false)+line(true)+row('altToggle','Eye','地图显示备选线','',sw(choices))
 case 'strategy':return hd('全程骑行策略')+options.map((n,i)=>row('mode-'+i,['Route','Mountain','Target'][i],n,['优先连续干道','比较海拔与绕行距离','优先较短的可骑路线'][i],s.mode===i?icon('Check'):'',s.mode===i)).join('')+'<p class="desc">样机只切换对应脚本的候选，真实选线还会经过安全检查与策略评分。</p>'
 case 'edit':{
  const v=rt(candidate),changed=!ditto(candidate,s)
  return '<div class="heading"><h2>改道 · '+bridge(candidate.north)+'</h2>'+btn('flip','换一座桥','Shuffle','')+'</div>'+fact(km(v)+' km　↑ '+v.up+' m',changed?'比原线 '+diff(v.m,rt().m):'当前主线')+
  duo(btn('home','取消'),btn('apply','采用改道','Check','btn',changed?'':'disabled'))
 }
 case 'search':return hd('搜索地点')+'<input placeholder="试试搜索胜利路" aria-label="搜索示例地名" class="filter" type="search" id="q" autocomplete="off"><div id="matches">'+searchList('')+'</div><p class="minorline">可在八一大道前插入胜利路，体验增加途经点。</p>'
 case 'pin':{
   const v=data.stops[markFocus],newPin=markFocus===1&&!s.extra
   return hd(v.name)+fact('江西 · 南昌 '+v.region,newPin?'候选途经点':markFocus===0?'起点':markFocus===3?'终点':'途经点')+fact('纬度，经度',v.ll[1].toFixed(6)+', '+v.ll[0].toFixed(6))+(markFocus===1?newPin?full('insert','在八一大道前插入','Plus'):full('remove','移除胜利路','Trash2'):duo(btn('points','全部途经点'),btn('search','添加途经点','Plus','btn')))
 }
 case 'ready':{
  const done=saveStep===2
  return hd('出发前离线检查')+info(done?'CheckCircle2':'MapPinned',done?'示例路书已准备好':'断网后能做什么？',done?'可以查看全线、缩放沿途底图，并在覆盖区内改道。':'可沿已存路线查看。放大地图和临时改道需要各自的数据。')+
   row('home','Route','已选路线',km(rt())+' km · 含高程','<em>已保存</em>')+
   row('mapInfo','Map','沿途底图','道路、地名和水系',saveStep?'<em>已就绪</em>':'<em>待准备</em>')+
   row('graphInfo','Waypoints','改道路网','E115_N25 · 24.27 MiB',done?'<em>已就绪</em>':'<em>待准备</em>')+
   row('online',online?'Wifi':'WifiOff','模拟断网','仅影响演示',sw(!online))+
   (done?full('home','回到地图','Check'):full('saveArea',!online?'先恢复模拟网络':saveStep?'准备改道路网…':'模拟离线准备','CloudDownload',!online||saved))+
   '<p class="minorline">本页模拟下载进度，不会发起联网请求。</p>'
 }
 case 'graphInfo':return hd('改道路网','ready')+info('Waypoints','BRouter 道路数据','只负责找路、吸附、坡度和通行条件。')+fact('本路线所在分块','E115_N25.rd5')+fact('参考大小','24.27 MiB')+'<p class="desc">固定为离线使用后，自动清理会跳过此块。离开覆盖区前还需准备相邻路网。</p>'+full('ready','返回检查')
 case 'mapInfo':return hd('沿途底图','ready')+info('Map','地图和算路可以独立使用','下载可用于离线的显示图层、字体和图标。仅有底图时可以看路，不能离线重新算路。')+full('ready','返回检查')
 case 'layers':return hd('地图显示')+row('altToggle','Route','备选路线','虚线为另一条可选路径',sw(choices))+'<div class="kicker">主题</div>'+[['system','跟随系统','Smartphone'],['light','日间','Sun'],['dark','夜间','Moon']].map(([k,t,ic])=>row('theme-'+k,ic,t,'',theme===k?icon('Check'):'',theme===k)).join('')+row('about','Info','样例与数据来源')
 case 'library':return hd('Meridian · 子午线')+info('Bike','赣江两岸 · '+km(rt())+' km','演示草稿 · 南昌市')+row('points','Waypoints','途经点与路线')+row('edit','Spline','改道预览')+row('ready','CloudDownload','出发前离线检查')+row('share','Share2','导出与接续编辑')+row('about','Info','关于交互原型')+row('reset','RotateCcw','重置演示')
 case 'share':return hd('把路书带走')+fact('赣江两岸',km(rt())+' km　↑ '+rt().up+' m')+'<div class="kicker">给码表或朋友</div>'+row('send-FIT','Bike','FIT 路书','给支持课程文件的码表，保留路点提示')+row('send-GPX','Route','GPX 轨迹','分享这条走向，接收端按轨迹读取')+'<div class="kicker">在电脑上接着改</div>'+row('send-路书包','Laptop','可编辑路书包','含分段、策略和改道点 · 拟新增')+'<p class="desc">演示止于分享前预览，不写入文件。</p>'
 case 'preview':return hd(fmt+' · 分享预览','share')+info(fmt==='路书包'?'Laptop':'FileOutput',fmt==='路书包'?'电脑可继续编辑':'导出当前选线',fmt==='路书包'?'需新版桌面端支持。当前 Windows v1.1.0 尚不能打开该格式。':'Android 正式版将打开系统分享菜单。')+fact('当前走向',bridge(s.north))+fact('里程与爬升',km(rt())+' km · '+rt().up+' m')+fact('途经点（含起终点）',stops().length+' 个')+fact('保留分段和改道点',fmt==='路书包'?'是':'否')+'<p class="desc">位置会随路线分享。密钥、隐私区定义和日志不随文件发送。</p>'+full('home','结束预览','Check')
 case 'about':return hd('交互原型')+info('Info','样例路线不可用于导航','基于南昌真实路网提前计算，未执行完整通行审计。样机只演示有限走向，未调用手机定位、高德或分享接口。')+'<p class="desc">点虚线换桥。长按路线改道，或点下方改道。拖动海拔图查看路上位置。上滑展开路点，点标题右侧菜单查看更多操作。</p><div class="links"><a href="https://openfreemap.org/" target="_blank" rel="noopener">OpenFreeMap</a><a href="https://openmaptiles.org/" target="_blank" rel="noopener">© OpenMapTiles</a><a href="https://www.openstreetmap.org/copyright" target="_blank" rel="noopener">© OpenStreetMap 贡献者 · ODbL</a><a href="https://github.com/abrensch/brouter" target="_blank" rel="noopener">BRouter</a><a href="https://lucide.dev/license" target="_blank" rel="noopener">Lucide</a></div>'+full('home','回到地图')
 }
}
function announce(t){
 const box=$('#snack');clearTimeout(toastTimer);box.hidden=!t;box.textContent=t
 if(t)toastTimer=setTimeout(()=>{box.hidden=true},2400)
}
const guide=[['选一条跨江路线','点虚线或桥名，比较距离和爬升。','Route','home'],['改道与加点','切换桥梁，确认前可随时取消。','Spline','edit'],['准备离线骑行','先准备数据，再试试模拟断网。','CloudDownload','ready'],['导出与跨端接续','给码表发路线，给电脑保留编辑点。','Share2','share']]
function render(){
 let scene=['edit','points','pin','search'].includes(view)?1:['ready','graphInfo','mapInfo'].includes(view)?2:['preview','share'].includes(view)?3:0
 $('#guided').innerHTML=guide.map(([t,d,i,a],j)=>'<button data-do="demo-'+a+'" aria-pressed="'+(scene===j)+'"><i>'+icon(i)+'</i><span><strong>'+t+'</strong>'+(scene===j?'<small>'+d+'</small>':'')+'</span>'+arrow()+'</button>').join('')
 phone.classList.toggle('night',isNight())
 $('#deskTheme').innerHTML=$('#theme').innerHTML=icon(isNight()?'Sun':'Moon')
 $('#deskTheme').setAttribute('aria-label','切换预览主题')
 $('#net').innerHTML=icon(online?'Wifi':'WifiOff')
 $('#net').style.color=online?'var(--accent)':'var(--warn)'
 $('#veil').hidden=panels.includes(view)
 $('#hint').textContent=view==='edit'?'拖向另一条线，或点桥名':!online&&panels.includes(view)?(saveStep===2?'离线 · 可改道':'离线 · 仅看已存路线'):''
 panel.innerHTML=content();panel.scrollTop=0
 if(view==='search')$('#q').oninput=e=>{$('#matches').innerHTML=searchList(e.target.value)}
 if(view==='home')bindProfile()
 sheet.classList.remove('pop');void sheet.offsetWidth;sheet.classList.add('pop')
 paint()
}
function show(v){
 if(v==='edit'&&!online&&saveStep<2){show('ready');announce('改道需要本地路网，原线已保留');return}
 if(v==='edit'&&!edit)candidate={...s}
 edit=v==='edit';hovered=null;announce('');view=v
 if(['home','mini','edit'].includes(v))resetViewport()
 render()
}
function update(p,txt){
 const next={...s,...p}
 if(!ditto(s,next)){historyRoutes.push(s);s=next}
 show('home');if(txt)announce(txt)
}
function pick(n){
 if(edit){candidate.north=n;render();return}
 if(!online&&saveStep!==2){show('ready');announce('原线可用，改道前需准备本地路网');return}
 if(n===s.north){show('choices');return}
 update({north:n},'经'+bridge(n)+' · '+km(rt({...s,north:n}))+' km')
}
function go(a){
 const [event,val]=a.split('-')
 if(event==='demo'){
  if(a==='demo-home'){choices=true;camera.z=1}
  if(a==='demo-edit'&&!online&&saveStep<2)online=true
  show(val);return
 }
 if(event==='theme'){
  theme=val||(isNight()?'light':'dark');try{localStorage.setItem(key,theme)}catch{}
  if(view==='layers')show('home');else render()
  return
 }
 if(event==='route'||event==='choose'){pick(!!Number(val));return}
 if(event==='mode'){
  if(!online&&saveStep<2){show('ready');announce('离线重算需先准备路网');return}
  update({mode:+val},'全程 · '+options[+val]);return
 }
 if(event==='pin'){
  if(edit){announce('移到另一条路线预览改道');return}
  markFocus=+val;show('pin');return
 }
 if(event==='send'){fmt=val;show('preview');return}
 switch(a){
 case 'reset':clearTimeout(netTimer);online=choices=true;saveStep=0;saved=false;historyRoutes=[];s={north:false,extra:false,mode:0};show('home');break
 case 'undo':if(historyRoutes.length){s=historyRoutes.pop();show('home');announce('已撤销上一步')}break
 case 'insert':case 'remove':
  if(!online&&saveStep<2){show('ready');announce('先准备路网，原线已保留');return}
  update({extra:a==='insert'},a==='insert'?'已插入胜利路':'已移除胜利路');break
 case 'fit':resetViewport();paint();break
 case 'apply':update(candidate,'已采用改道');break
 case 'flip':candidate.north=!candidate.north;render();break
 case 'altToggle':choices=!choices;show('home');break
 case 'online':online=!online;if(!online){clearTimeout(netTimer);saved=false}render();break
 case 'saveArea':if(online&&!saved){
  saved=true;saveStep=1;render();netTimer=setTimeout(()=>{if(online)saveStep=2;saved=false;if(view==='ready')render()},1350)
 }break
 default:show(a)
 }
}

function bindProfile(){
 const el=$('#elevation')
 function change(frac){
  hovered=Math.min(1,Math.max(0,frac))
  const p=routeAt(rt(),hovered)
  const msg=(p[3]/1000).toFixed(2)+' km · 海拔 '+Math.round(p[2])+' m'
  $('#hint').textContent=msg
  el.setAttribute('aria-valuenow',Math.round(hovered*100));el.setAttribute('aria-valuetext',msg)
  schedule()
 }
 const slide=e=>{const rect=el.getBoundingClientRect();change((e.clientX-rect.left)/rect.width)}
 el.onpointerdown=e=>{el.setPointerCapture(e.pointerId);slide(e)}
 el.onpointermove=e=>{if(el.hasPointerCapture(e.pointerId))slide(e)}
 el.onpointerup=el.onpointercancel=el.onblur=()=>{hovered=null;$('#hint').textContent='';schedule()}
 el.onkeydown=e=>{if(e.key==='ArrowLeft'||e.key==='ArrowRight'){e.preventDefault();change((hovered||0)+(e.key==='ArrowLeft'?-.04:.04))}}
}
const mp=$('#map')
const loc=e=>{const box=mp.getBoundingClientRect();return [e.clientX-box.left,e.clientY-box.top]}
const pointer=new Map()
let dragging=null,suppress=0,press,touchZoom=null
function previewAt(x,y){
 const a=closest(x,y,rt({...s,north:false})),b=closest(x,y,rt({...s,north:true}))
 if(Math.abs(a.d-b.d)<7)return
 const n=b.d<a.d
 if(n!==candidate.north){candidate.north=n;render()}
}
function changeZoom(z){camera.z=Math.min(2.9,Math.max(1,z));if(camera.z===1)resetViewport();schedule()}
mp.onwheel=e=>{e.preventDefault();changeZoom(camera.z*(e.deltaY<0?1.18:.84))}
mp.onpointerdown=e=>{
 if(e.button!==0||!panels.includes(view))return
 const [x,y]=loc(e)
 const button=e.target.closest('button')
 pointer.set(e.pointerId,[x,y])
 if(pointer.size===2){
  clearTimeout(press);dragging=null
  touchZoom={d:dist(...pointer.values()),z:camera.z};mp.setPointerCapture(e.pointerId);return
 }
 if(button&&!edit)return
 mp.setPointerCapture(e.pointerId)
 const near=closest(x,y,rt()).d<20
 dragging={x,y,moved:false,editAtStart:edit,panX:camera.panX,panY:camera.panY}
 if(near&&!edit)press=setTimeout(()=>{
   if(!dragging||dragging.moved)return
   show('edit');if(edit)dragging.held=true
 },410)
}
mp.onpointermove=e=>{
 if(!pointer.has(e.pointerId))return
 const [x,y]=loc(e);pointer.set(e.pointerId,[x,y])
 if(touchZoom&&pointer.size===2){changeZoom(touchZoom.z*dist(...pointer.values())/Math.max(1,touchZoom.d));return}
 if(!dragging)return
 const dx=x-dragging.x,dy=y-dragging.y
 if(Math.hypot(dx,dy)<6&&!dragging.moved)return
 clearTimeout(press);dragging.moved=true
 if(edit)previewAt(x,y)
 else{
  camera.panX=dragging.panX+dx;camera.panY=dragging.panY+dy;schedule()
 }
}
mp.onpointerup=e=>{
 clearTimeout(press)
 pointer.delete(e.pointerId)
 if(touchZoom){touchZoom=null;dragging=null;return}
 if(!dragging)return
 const old=dragging;dragging=null
 if(old.moved||old.held)return
 const [x,y]=loc(e)
 const a=closest(x,y,rt()).d,b=closest(x,y,rt({...s,north:!s.north})).d
 if(edit){
   const hitTag=[...markers.querySelectorAll('.tag')].find(btn=>{const r=btn.getBoundingClientRect();return e.clientX>=r.left&&e.clientX<r.right&&e.clientY>=r.top&&e.clientY<r.bottom})
   if(hitTag)pick(hitTag.dataset.do.endsWith('1'));else previewAt(x,y)
   return
 }
 if(choices&&(online||saveStep===2)&&Math.max(a,b)<16)show('choices')
 else if(choices&&(online||saveStep===2)&&b<18)pick(!s.north)
 else if(a<18)show('choices')
 else if(view==='mini')show('home')
 else show('mini')
}
mp.onpointercancel=e=>{pointer.delete(e.pointerId);clearTimeout(press);dragging=null;touchZoom=null}
const grip=$('#grip')
let shift=0,from=0
grip.onpointerdown=e=>{grip.setPointerCapture(e.pointerId);shift=0;from=e.clientY;sheet.style.transition='none'}
grip.onpointermove=e=>{if(!grip.hasPointerCapture(e.pointerId))return;shift=e.clientY-from;sheet.style.transform='translateY('+Math.max(0,shift*.73)+'px)'}
grip.onpointerup=grip.onpointercancel=e=>{
 sheet.style.transition='';sheet.style.transform=''
 if(e.type==='pointercancel')return
 if(shift>42)show(view==='home'?'mini':'home')
 else if(shift<-30||Math.abs(shift)<6)show(view==='home'?'points':'home')
}
function back(){show(view==='preview'?'share':['graphInfo','mapInfo'].includes(view)?'ready':view==='home'?'mini':'home')}
$('#veil').onclick=back
document.addEventListener('click',e=>{
 const button=e.target.closest('[data-do]')
 if(button&&!button.disabled)go(button.dataset.do)
})
document.addEventListener('keydown',e=>{if(e.key==='Escape'){e.preventDefault();back()}})
new ResizeObserver(schedule).observe(scr)
new ResizeObserver(schedule).observe(sheet)
matchMedia('(prefers-color-scheme: dark)').addEventListener('change',()=>{if(theme==='system')render()})
window.addEventListener('resize',()=>{resetViewport();schedule()})
render()
