const {shared,leg,write,rn}=require('./util.cjs')
const {geo:g,eq,rm,str}=shared()
const at=(m,z)=> [0,m/g.fastHaversineMeters(0,0,0,1),z]
const gain=(c)=>{
 const h=g.computeElevationGain(c)
 return {n:c.length,d:rn(g.computeGeodesicLengthMeters(c)),net:rn(c.at(-1)[2]-c[0][2]),up:rn(h.ascentM),down:rn(h.descentM),steep:g.detectSteepGradeRisks(c).map(x=>x.label)}}
const slope=(dz,noise,count=100)=>Array.from({length:count*2+1},(_,i)=>at(i*10,100+i/2*dz+(i%2)*noise))
const all={}
all.noise=[0,.59,.61,.65,.8,.89,.91,1,1.49,1.51,2.11].map(noise=>{
 const c=slope(1.2,noise)
 return {noise,forward:gain(c),reverse:gain(c.slice().reverse())}
})
all.flatNoise=[1.4999,1.5001,2].map(noise=>({noise,...gain(slope(0,noise))}))
all.intervals=[7.99,8,8.01,12,15,21.6,25].map(grade=>({grade,tests:[199,200,201,320,568].map(d=>{
 const ref=Array.from({length:21},(_,i)=>at(d*i/20,100+grade*.01*d*i/20))
 return {d,risks:[ref,ref.filter((_,i)=>i%5===0),[ref[0],ref.at(-1)]].map(x=>g.detectSteepGradeRisks(x).map(r=>r.label))}
})}))
const measure=(legs)=>{
 const y=rm.measureCompletedRoutes(legs)
 return {gate:g.navigationExportIssue(legs)||"OK",distanceM:y.distanceM,ascentM:y.ascentM,partial:y.partialElevation,
 profiles:y.profiles.map(f=>f.length),risk:rm.normalizeRouteElevations(legs).flatMap(l=>l.risks.map(r=>r.label))}}
const ref=Array.from({length:17},(_,i)=>at(i*20,100+2.4*i))
const split=(dx,dz)=>{
 const next=ref.slice(8);next[0]=at(160+dx,ref[8][2]+dz)
 return {dx,dz,...measure([leg(ref.slice(0,9),160),leg(next,160-dx)])}
}
all.stop={full:measure([leg(ref,320)]),split:[split(0,0),split(0,.25),split(.1,0),split(1.95,0),split(2.1,0)]}
all.risingShort= [0,.01].map(dx=>({dx,...measure([leg([at(0,0),at(15,1.2)],15),leg([at(15+dx,1.2),at(30,2.4)],15)])}))
const m=(d,z)=>({distanceM:d,ascentM:z,classifiedM:d,mainRoadM:0,secondaryRoadM:0,continuityM:0,elevationSource:'test'})
const base=m(10000,200),opt=m(10400,100),gaps=m(10700,undefined)
all.main={base,opt,gaps,alone:str.mainRoadSelection(base,[opt]),extra:str.mainRoadSelection(base,[opt,gaps]),low:str.chooseCyclingStrategy('cycle-low-climb',base,[opt,gaps]),short:str.chooseCyclingStrategy('cycle-shortest',base,[opt,gaps])}
all.dateLine={a:[179.999,0],b:[-179.999,0]};const {a,b}=all.dateLine
all.dateLine.total=rn(g.computeGeodesicLengthMeters([a,b]))
all.dateLine.middle=g.interpolateRouteCoordinate(a,b,.5)
all.dateLine.firstHalf=rn(g.computeGeodesicLengthMeters([a,all.dateLine.middle]))
all.valid=[null,NaN,undefined,Infinity,-32768,-8192,-500,-450,-148,0,998,8849,9001].map(x=>[String(x),eq.isValidElevation(x)])
write('algorithms',all)
for(const test of all.noise) console.log(test.noise,test.forward)
console.log(JSON.stringify([all.flatNoise,all.stop,all.risingShort,all.main,all.dateLine]))
console.log(all.intervals.map(g=>g.grade+' '+g.tests.map(t=>t.risks.map(r=>r.length).join('')).join('/')))
