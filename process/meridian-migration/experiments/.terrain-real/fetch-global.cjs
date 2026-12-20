const fs=require('fs'), path=require('path')
const targets=[["吐鲁番盆地",89.269,42.62],["约旦裂谷",35.402,31.493],["荷兰低地",5.456,52.483],["阿尔卑斯山",7.907,46.54],["长江三峡",109.574,31.035],["武汉长江岸",114.283,30.554],["珠江口",113.877,22.522],["旧金山湾",-122.477,37.826],["富士山",138.727,35.359],["南半球峡湾",167.914,-44.637],["杭州江岸",120.1126,30.185],["庐山",115.92,29.53],["鄱阳湖",115.87,29.283],["近海",122.838,24.39]]
const root=path.join(__dirname,'global-test');fs.mkdirSync(root,{recursive:true})
let n=0
const queue=[]
for(const [region,lon,lat] of targets)for(const z of [14,15]){
 const x=Math.floor((lon+180)/360*2**z),y=Math.floor((1-Math.asinh(Math.tan(lat*Math.PI/180))/Math.PI)/2*2**z)
 const key=[z,x,y].join('-')+'.png',src=path.join(root,key)
 queue.push({region,z,x,y,src,key})
}
async function take (){
 while(queue.length){
  const {region,z,x,y,src,key}=queue.shift()
  const old=['river-test','hill-test','global-test'].map(v=>path.join(__dirname,v,key)).find(file=>fs.existsSync(file))
  if(old){if(src!==old)fs.copyFileSync(old,src);n++;continue}
  try{
  const r=await fetch('https://s3.amazonaws.com/elevation-tiles-prod/terrarium/'+z+'/'+x+'/'+y+'.png',{signal:AbortSignal.timeout(18000)})
  if(!r.ok)throw Error('HTTP '+r.status)
  const b=Buffer.from(await r.arrayBuffer()); if(b.readUInt32BE(0)!==0x89504e47)throw Error('not png')
  fs.writeFileSync(src,b);n++
  }catch(e){console.log(region,z,e.message,e.cause?.code)}
 }
}
Promise.all([take(),take(),take(),take()]).then(()=>{console.log(n,'of',targets.length*2);if(n!==targets.length*2)process.exitCode=1})