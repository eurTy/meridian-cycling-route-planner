const fs=require('node:fs'), {VectorTile}=require('@mapbox/vector-tile'),{PbfReader}=require('pbf')
function tile(x,y){let data=fs.readFileSync('lab/'+x+'-'+y+'.pbf');if(data[0]==31)data=require('node:zlib').gunzipSync(data);return new VectorTile(new PbfReader(data)).layers}
const geo=require('./geo.cjs')
const project=(lon,lat,z=13)=>[2**z*(lon+180)/360,2**z*(1-Math.asinh(Math.tan(lat*Math.PI/180))/Math.PI)/2]
const xy=(lon,lat)=>{const [x,y]=project(lon,lat);return [Math.round((x-6731)*4096), Math.round((y-3412)*4096)]}
const tiles=[]
function emit(l){
 const layers={}
 for(const name of ['landuse','park','landcover','water','waterway','transportation']){
  const layer=l[name]
  if(!layer)continue
  for(let i=0;i<layer.length;i++){
   const f=layer.feature(i),v=f.properties,c=v.class
   let style=''
   if(name==='park'||name==='landcover') style='park'
   if(name==='landuse') style=['park','pitch','cemetery','stadium','garden','track','recreation_ground','grass','theme_park'].includes(c)?'park':['school','university','hospital','kindergarten'].includes(c)?'campus':['industrial','commercial','retail'].includes(c)?'shop':''
   if(name==='water')style='water'
   if(name==='waterway'&&f.type===2)style='stream'
   if(name==='transportation'&&f.type===2){
    style=['motorway','trunk','primary'].includes(c)?'primary':c==='secondary'||c==='tertiary'?'second':c==='minor'||c==='service'?'road':c==='rail'?'rail':''
    if(style&&v.brunnel==='tunnel')style='sub'
   }
   if(!style)continue
   for(const line of f.loadGeometry()){
    if(line.length<2)continue
    let d='',px=-1e4,py=0
    for(let j=0;j<line.length;j++){
     const {x,y}=line[j]
     if(j&&j<line.length-1&&Math.abs(x-px)+Math.abs(y-py)<10)continue
     d+=(d?'L':'M')+x+' '+y
     px=x;py=y
    }
    if(f.type===3)d+='Z'
    layers[style]=(layers[style]||'')+d
   }
  }
 }
 return layers
}
for(let x=6731;x<=6734;x++)for(let y=3412;y<=3416;y++)tiles.push([x-6731,y-3412,emit(tile(x,y))])
const routes={},spans=[['赣江南大道','红谷滩区',115.84,28.654],['胜利路','东湖区',115.883,28.68],['八一大道','东湖区',115.8983,28.685],['湖滨西路','东湖区',115.924,28.704]]
const stops=spans.map(([n,d,x,y])=>({name:n,region:d,xy:xy(x,y),ll:[x,y]}))
for (const [q,id] of ['orig','north','walk','bend'].entries())for(const [i,mode] of ['main-road','climb','distance'].entries()){
 const raw=JSON.parse(fs.readFileSync('lab/'+id+'-'+mode+'.json','utf8')),ele=geo.computeElevationStats(raw), road=raw.map(([x,y,z])=>[...xy(x,y),z])
 let m=0
 for(let t=0;t<road.length;t++){
   if(t)m+=geo.computeGeodesicLengthMeters([raw[t-1],raw[t]])
   road[t].push(Math.round(m))
 }
 routes[q+'-'+i]={road,m:Math.round(m),up:ele.ascentM,down:ele.descentM}
}
const text=[['赣  江',115.8641,28.674,'river',-44],['红谷滩区',115.8495,28.6955,'city'],['东湖区',115.8967,28.6996,'city'],['西湖区',115.8757,28.6514,'city'],['青山湖',115.932,28.692,'river',-65],['南 昌',115.8977,28.671,'capital'],['青山湖区',115.94,28.679,'city'],['象  湖',115.885,28.626,'river',-47],['新建区',115.808,28.7,'city'],['八一大桥',115.874,28.697,'name'],['沿江中大道',115.873,28.670,'minor',-42],['南昌大桥',115.854,28.663,'name',8],['朝阳大桥',115.846,28.649,'minor',17],['红谷中大道',115.849,28.681,'minor',-45],['青山南路',115.9074,28.6976,'minor',-40],['南京西路',115.9134,28.6839,'minor',-7],['洪城路',115.8776,28.6586,'minor',8],['八一广场',115.897,28.675,'name'],['南昌站',115.909,28.663,'name'],['滕王阁',115.8761,28.685,'name'],['秋水广场',115.8585,28.683,'name'],['扬子洲镇',115.9107,28.7288,'city'],['青云谱区',115.9187,28.629,'city'],['瑶湖',115.975,28.687,'river'],['艾溪湖',115.963,28.687,'river'],['梅岭大道',115.8135,28.719,'minor',-60],['象山北路',115.889,28.685,'minor',-84],['凤凰中大道',115.833,28.681,'minor',-54],['赣江南大道',115.829,28.642,'minor',-56],['枫林西大街',115.84,28.73,'minor',-10],['庐山南大道',115.852,28.72,'minor',-51],['福州路',115.9057,28.686,'minor',-1],['北京东路',115.939,28.672,'minor',4],['赣  江',115.88,28.712,'river',-61],['抚  河',115.8721,28.64,'river',-58],['阳明路',115.889,28.691,'minor'],['英雄大桥',115.895,28.726,'minor',13]].map(([s,x,y,k,angle])=>[s,...xy(x,y),k,angle||0])
const object={tiles,routes,labels:text,stops}
fs.writeFileSync('lab/data.json',JSON.stringify(object))
console.log('Size',fs.statSync('lab/data.json').size)
console.log(stops.map(i=>i.xy))
for (let [k,r] of Object.entries(routes))console.log(k,r.m,r.up,r.down,r.road[Math.floor(r.road.length*.28)].slice(0,2))
