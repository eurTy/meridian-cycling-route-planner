'use strict'
const $=s=>document.querySelector(s)
const data=window.LUSHAN
const errors=[]
const b64=s=>Uint8Array.fromBase64?Uint8Array.fromBase64(s):Uint8Array.from(atob(s),c=>c.charCodeAt(0))
const lat=y=>Math.atan(Math.sinh(Math.PI*(1-y/4096)))*180/Math.PI, lon=x=>360*x/8192-180
const bounds=(x,y,X,Y)=>[lon(x),lat(Y),lon(X),lat(y)]
const northWest=bounds(6733,3388,6738,3393)
GL.addProtocol('lushan',async req=>{
  let [group,z,x,y]=req.url.slice('lushan://'.length).split('/')
  let key=group==='glyphs'?'latin.pbf':[z,x,y].join('-')+(group==='dem'?'.png':group==='shadow'?'.shadow':'.pbf')
  const contents=data.tiles[key]
  if(!contents){errors.push(key);throw Error('超出离线样区 '+key)}
  return {data:b64(contents).buffer}
})
function contourGeo(){
  const vec=new Uint16Array(b64(data.lines).buffer)
  const collection={type:'FeatureCollection',features:[]}
  for(let i=0;i<vec.length;){
    const ele=vec[i++],num=vec[i++],coordinates=new Array(num)
    for(let j=0;j<num;j++){
      coordinates[j]=[lon(data.x0+(vec[i++]/data.unit+.5)/256),lat(data.y0+(vec[i++]/data.unit+.5)/256)]
    }
    collection.features.push({type:'Feature',properties:{ele,step:ele%200===0?200:ele%100===0?100:50},geometry:{type:'LineString',coordinates}})
  }
  return collection
}
const dem=()=>({type:'raster-dem',tiles:['lushan://dem/{z}/{x}/{y}'],tileSize:256,bounds:northWest,minzoom:12,maxzoom:13,encoding:'terrarium',volatile:false})
const roadClass=['get','class']
const line={ 'line-cap':'round','line-join':'round'}
const style={
 version:8,
 glyphs:'lushan://glyphs/{fontstack}/{range}.pbf',
 sources:{
   mountain:dem(), shade:dem(),
   light:{type:'raster',tiles:['lushan://shadow/{z}/{x}/{y}'],tileSize:256,bounds:northWest,minzoom:13,maxzoom:13},
   base:{type:'vector',tiles:['lushan://vector/{z}/{x}/{y}'],bounds:northWest,minzoom:12,maxzoom:13},
   contours:{type:'geojson',data:contourGeo(),tolerance:.22,maxzoom:15,buffer:100},
   trip:{type:'geojson',data:{...data.route,geometry:{type:'LineString',coordinates:data.route.geometry.coordinates.map(([x,y])=>[x,y])}},tolerance:0,maxzoom:16}
 },
 layers:[
   {id:'bg',type:'background',paint:{'background-color':'#e4e3ce'}},
   {id:'cover',type:'fill',source:'base','source-layer':'landcover',paint:{'fill-color':['match',roadClass,'wood','#bdceb2','grass','#d8deba','scrub','#c9d4b3','#dedec9'],'fill-antialias':false}},
   {id:'use',type:'fill',source:'base','source-layer':'landuse',filter:['in',roadClass,['literal',['residential','commercial','industrial','retail']]],paint:{'fill-color':'#e9e2d4'}},
   {id:'altitude',type:'color-relief',source:'shade',paint:{'color-relief-opacity':.64,'color-relief-color':['interpolate',['linear'],['elevation'],0,'#b7c797',310,'#a3bf8e',620,'#8aaa8b',870,'#a6b592',1080,'#c4bc98',1250,'#c7b28b',1500,'#ded9c6']}},
   {id:'relief',type:'hillshade',source:'shade',paint:{'hillshade-method':'standard','hillshade-exaggeration':.62,'hillshade-illumination-anchor':'map','hillshade-illumination-direction':45,'hillshade-illumination-altitude':35,'hillshade-highlight-color':'#fffae6','hillshade-shadow-color':'#425558','hillshade-accent-color':'#75816d'}},
   {id:'sun',type:'raster',source:'light',paint:{'raster-fade-duration':0,'raster-opacity':.72}},
   ...[
     [50,15,.8,'#705839',.53],
     [100,14,1.04,'#755731',.67],
     [200,0,1.48,'#5d4024',.82]
   ].map(([step,minzoom,width,color,opacity])=>({
     id:'h'+step,type:'line',source:'contours',minzoom,filter:['==',['get','step'],step],layout:line,
     paint:{'line-width':width,'line-color':color,'line-opacity':opacity}
   })),
   {id:'water',type:'fill',source:'base','source-layer':'water',paint:{'fill-color':'#83bed2'}},
   {id:'stream',type:'line',source:'base','source-layer':'waterway',paint:{'line-color':'#6caec5','line-opacity':.91,'line-width':['interpolate',['linear'],['zoom'],12,.8,15,2.3]},layout:line},
   ...[false,true].map(c=>({id:c?'road':'roadcase',type:'line',source:'base','source-layer':'transportation',filter:['in',roadClass,['literal',['motorway','trunk','primary','secondary','tertiary','minor','service']]],layout:line,paint:{
     'line-width':['interpolate',['linear'],['zoom'],12,c?1:1.9,14,c?2.3:3.7,16,c?5.5:7.1],'line-color':c?'#fffcf3':'#858273','line-opacity':c?.95:.84}})),
   {id:'height',type:'symbol',source:'contours',filter:['==',['get','step'],200],layout:{
     'symbol-placement':'line','symbol-spacing':340,'text-rotation-alignment':'map','text-pitch-alignment':'viewport','text-field':['concat',['to-string',['get','ele']],' m'],'text-font':['Noto Sans Regular'],'text-size':13,'text-max-angle':32,'text-padding':24,
   },paint:{'text-color':'#573916','text-halo-color':'#fff9ea','text-halo-width':1.65}},
   {id:'ride-casing',type:'line',source:'trip',layout:line,paint:{'line-width':['interpolate',['linear'],['zoom'],12,6,14,9,16,12],'line-color':'#fffcf2'}},
   {id:'ride',type:'line',source:'trip',layout:line,paint:{'line-width':['interpolate',['linear'],['zoom'],12,3.3,14,5.4,16,8],'line-color':'#ed591c'}}
 ]
}
const terrain={source:'mountain',exaggeration:1}
const near={center:[116.0154,29.604],zoom:14.29,bearing:296,pitch:41}
const limits={minZoom:12.65,maxZoom:15.8,maxBounds:[[115.915,29.531],[116.079,29.668]]}
const viewKey='meridian.lushan.view.v1'
function validView(view){
  if(!view||typeof view.in3D!=='boolean'||!Array.isArray(view.center)||view.center.length!==2)return false
  const {center:[x,y],zoom,bearing,pitch,in3D}=view
  const [[west,south],[east,north]]=limits.maxBounds
  return [x,y,zoom,bearing,pitch].every(Number.isFinite)&&x>=west&&x<=east&&y>=south&&y<=north&&
    zoom>=limits.minZoom&&zoom<=limits.maxZoom&&Math.abs(bearing)<=360&&pitch>=0&&pitch<=(in3D?62:0)
}
function readView(){
  try{
    const saved=JSON.parse(localStorage.getItem(viewKey))
    if(validView(saved))return saved
  }catch{} // Embedded or private contexts may deny storage.
  return {...near,in3D:true}
}
function remember(map){
  if(!window.ready||map.isMoving())return
  const view={center:map.getCenter().toArray(),zoom:map.getZoom(),bearing:map.getBearing(),
    pitch:map.getPitch(),in3D:!!map.getTerrain()}
  if(validView(view))try{localStorage.setItem(viewKey,JSON.stringify(view))}catch{}
}
function controls(map){
  for(const [n,word,color,desc] of [[0,'起','#116c54','起点'],[-1,'终','#aa4935','终点']]){
    const element=document.createElement('span')
    element.className='end-cap'
    element.style.background=color
    element.textContent=word
    element.setAttribute('aria-label',desc)
    new GL.Marker({element}).setLngLat(data.route.geometry.coordinates.at(n).slice(0,2)).addTo(map)
  }
  const compass=()=>$('#needle').style.transform='rotate('+(-map.getBearing())+'deg)'
  compass()
  map.on('rotate',compass)
  $('#home').onclick=()=>map.easeTo({...near,pitch:map.getTerrain()?near.pitch:0,duration:550})
  $('#plus').onclick=()=>map.zoomIn()
  $('#minus').onclick=()=>map.zoomOut()
  $('#north').onclick=()=>map.resetNorth()
  const mode=$('#mode')
  const label=()=>{
    mode.textContent=map.getTerrain()?'2D':'3D'
    mode.title=map.getTerrain()?'切换到 2D 俯视':'开启 3D 地形'
  }
  label()
  mode.onclick=()=>{
    const in3D=!map.getTerrain()
    map.setTerrain(in3D?terrain:null)
    map.setMaxPitch(in3D?62:0)
    map.easeTo({pitch:in3D?near.pitch:0,duration:320})
    label()
  }
}
const {center,zoom,bearing,pitch,in3D}=readView()
const sources=Object.keys(style.sources).filter(id=>in3D||id!=='mountain')
const loading=window.terrainStatus
loading.progress(1,'正在准备本地地图',sources.length+3)
// Give the embedded preview and progress bar a frame before starting WebGL.
requestAnimationFrame(()=>setTimeout(openMap,0))
function openMap(){
  window.problems=errors
  const map=window.sceneMap=new GL.Map({
    container:'map',style:in3D?{...style,terrain}:style,center,zoom,bearing,pitch,maxPitch:in3D?62:0,
    ...limits,attributionControl:false,renderWorldCopies:false,canvasContextAttributes:{antialias:true}
  })
  map.on('error',e=>{
    const message=String(e.error).slice(0,150)
    errors.push(message)
    console.warn(message)
    if(/worker failed|worker script|webgl/i.test(message))loading.unavailable()
  })
  map.on('webglcontextlost',loading.unavailable)
  function progress(){
    const count=sources.filter(id=>map.isSourceLoaded(id)).length
    loading.progress(2+count,count===sources.length?'正在绘制地图':'载入地图数据 '+count+' / '+sources.length)
  }
  map.once('style.load',()=>{
    loading.progress(2,'正在载入离线数据')
    map.on('render',progress)
    controls(map)
  })
  // A restored view can legitimately be away from the ride or any contour.
  map.once('load',()=>{
    map.off('render',progress)
    if(errors.length)return loading.unavailable()
    loading.live()
    map.on('moveend',()=>remember(map))
    addEventListener('pagehide',()=>remember(map))
  })
}
