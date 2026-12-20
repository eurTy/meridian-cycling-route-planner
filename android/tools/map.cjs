// Convert 20 public OpenFreeMap z13 tiles to a strictly local MapLibre source.
const fs=require('node:fs'), path=require('node:path'),zlib=require('node:zlib')
const desktop=path.resolve(process.argv[2] || '..')
const dep=require('node:module').createRequire(path.join(desktop,'package.json'))
const {VectorTile}=dep('@mapbox/vector-tile'),{PbfReader}=dep('pbf')
const base=path.resolve(process.argv[3]||path.join(desktop,'dist/meridian-android/lab'))
const features=[]
for(let x=6731;x<=6734;x++)for(let y=3412;y<=3416;y++){
 let data=fs.readFileSync(path.join(base,x+'-'+y+'.pbf'))
 if(data[0]===31)data=zlib.gunzipSync(data)
 const layers=new VectorTile(new PbfReader(data)).layers
 for (const key of ['landuse','park','landcover','water','waterway','transportation']){
   const layer=layers[key]
   if(!layer)continue
   const groups=new Map()
   for(let i=0;i<layer.length;i++){
     const f=layer.feature(i),v=f.properties,c=v.class
     let k
     if(key==='park'||key==='landcover')k='park'
     if(key==='landuse')k=['park','pitch','cemetery','stadium','garden','track','recreation_ground','grass'].includes(c)?'park':['school','university','hospital','kindergarten'].includes(c)?'campus':['industrial','commercial','retail'].includes(c)?'shops':null
     if(key==='water')k='water'
     if(key==='waterway'&&f.type===2)k='river'
     if(key==='transportation'&&f.type===2){
       k=['motorway','trunk','primary'].includes(c)?'primary':['secondary','tertiary'].includes(c)?'secondary':['minor','service','path','track'].includes(c)?'road':c==='rail'?'rail':null
       if(k&&v.brunnel==='tunnel')k='under'
     }
     if(!k||f.type===1)continue
     const {type,coordinates}=f.toGeoJSON(x,y,13).geometry
     const name=k+'/'+type.replace('Multi','')
     if(!groups.has(name))groups.set(name,[])
     groups.get(name).push(...(type.startsWith('Multi')?coordinates:[coordinates]))
   }
   for(const [key,coordinates] of groups.entries()){
     const [kind,shape]=key.split('/')
     features.push({type:'Feature',properties:{kind},geometry:{type:'Multi'+shape,coordinates}})
   }
 }
}
const json=JSON.stringify({type:'FeatureCollection',features},(_,v)=>typeof v==='number'?Number(v.toFixed(6)):v)
fs.writeFileSync('app/src/main/assets/nanchang.geojson',json)
console.log('Offline basemap',features.length,json.length)
