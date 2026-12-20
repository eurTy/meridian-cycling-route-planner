const {shared,leg,rn,numbers,write,folder}=require('./util.cjs'),fs=require('fs'),path=require('path')
const {rm,geo:g,eq,str}=shared(),traces=[],snaps=[],joins=[],impacts=[]
const f=s=>JSON.parse(fs.readFileSync(path.join(folder,s+'.json'),'utf8'))
const meters=(a,b)=>g.fastHaversineMeters(a[0],a[1],b[0],b[1])
const key=(v)=>v.map(c=>c.slice(0,2).join(',')).join('|')
const unique=new Set()
const modes=['cycle-main','cycle-low-climb','cycle-shortest']
const size=(list)=>({n:list.length,gt50:list.filter(x=>x.d>=50).length,gt250:list.filter(x=>x.d>=250).length,stats:numbers(list.map(x=>x.d))})
for(const batch of ['traces18','split18']) {
 const seq=f('results/'+batch+'/results').results
 for(const test of seq){
  if(test.error)continue
  const req=f('work/'+batch+'/'+String(test.index).padStart(3,'0'))
  const qcoords=test.readings['cycle-main'].stops.map(x=>x.split(',').map(Number).reverse())
  const place=test.place
  for(const m of modes){
    const rows=req.filter(t=>t.mode===m)
    const legs=qcoords.slice(0,-1).map((p,i)=>rows.slice().sort((a,b)=>meters(a.coordinates[0],p)-meters(b.coordinates[0],p))[0])
    if(legs.length===0||legs.length!==rows.length||new Set(legs).size!==legs.length)throw Error(test.place+m)
    for(const [i,l] of legs.entries()){
      const v=l.coordinates
      const U=key(v)
      const d0=meters(qcoords[i],v[0]),d1=meters(qcoords[i+1],v.at(-1))
      if(m==='cycle-main'){
       if(!i)snaps.push({batch,place,stop:i,d:rn(d0)})
       snaps.push({batch,place,stop:i+1,d:rn(d1)})
      }
      if(unique.has(U))continue
      unique.add(U)
      const a=g.unknownGradeEdges(l.parts)
      const c=eq.assessElevations(v,a)
      const up=g.computeElevationGain(v,0,v.length-1,a)
      let net=0,length=0,cover=0,valid=0
      for(let j=1;j<v.length;j++){
       const dist=meters(v[j-1],v[j]);length+=dist
       if(!a?.has(j)&&c.line[j][2]!==undefined&&c.line[j-1][2]!==undefined) {
        cover+=dist;net+=c.line[j][2]-c.line[j-1][2];valid++
       }
      }
      const r=str.cyclingRouteMetrics(l)
      traces.push({batch,place,leg:i,mode:m,up:rn(up.ascentM),down:rn(up.descentM),net:rn(net),coverage:rn(cover/length,6),edges:v.length-1,valid,imbalance:rn(up.ascentM-up.descentM-net),water:!!l.parts.find(t=>t.ferry),strategyUp:r.ascentM})
    }
    if(legs.length<2)continue
    const probe=structuredClone(legs)
    for(let i=1;i<legs.length;i++){
     const a=legs[i-1].coordinates.at(-1),b=legs[i].coordinates[0],dz=Math.abs(a[2]-b[2]),dx=meters(a,b)
     const same=dx===0&&a[2]===b[2]
     const guarded=[legs[i-1].parts.at(-1),legs[i].parts[0]].some(p=>p.gradeUnknown||p.gradeCorrected||p.ferry)
     const eligible=!same&&!guarded&&dx<=2&&dz<=1
     joins.push({place,mode:m,slot:i,dx:rn(dx),dz:rn(dz),same,guarded,eligible})
     if(eligible){
      const p=[(a[0]+b[0])/2,(a[1]+b[1])/2,(a[2]+b[2])/2]
      probe[i-1].coordinates[probe[i-1].coordinates.length-1]=p
      probe[i].coordinates[0]=p
     }
    }
    const data=l=>[rm.measureCompletedRoutes(l).ascentM,rm.normalizeRouteElevations(l).flatMap(l=>l.risks.filter(r=>r.kind==='steep')).length]
    const current=data(legs),auditOnly=data(probe)
    impacts.push({place,m,current,auditOnly})
  }
 }
}
const bySlot=Object.values(Object.groupBy(joins,j=>j.place+'|'+j.slot))
const out={unique:traces.length,full:numbers(traces.filter(t=>t.edges===t.valid).map(t=>Math.abs(t.imbalance))),
 directFull:numbers(traces.filter(t=>t.batch==='traces18'&&t.edges===t.valid).map(t=>Math.abs(t.imbalance))),
 all:numbers(traces.map(t=>Math.abs(t.imbalance))),water:traces.filter(t=>t.water).length,waterDiff:traces.filter(t=>t.water&&t.strategyUp!==undefined&&t.strategyUp!==Math.round(t.up)),
 slots:{total:bySlot.length,anyMismatch:bySlot.filter(s=>s.some(j=>!j.same)).length,anyEligible:bySlot.filter(s=>s.some(j=>j.eligible)).length,eligible:joins.filter(s=>s.eligible).length,exact:joins.filter(s=>s.same).length},
 smallChange:{up:impacts.filter(p=>p.current[0]!==p.auditOnly[0]).length,risks:impacts.filter(p=>p.current[1]!==p.auditOnly[1]).length},
 snapStats:size(snaps),singleSnap:size(snaps.filter(s=>s.batch==='traces18'))}
console.log(JSON.stringify(out));console.log(snaps.sort((a,b)=>b.d-a.d).slice(0,4))
write('route-audit-extra',{...out,traces,joins,impacts,snaps})