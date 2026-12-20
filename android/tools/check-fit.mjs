import { Stream,Decoder } from '@garmin/fitsdk'
import {readFileSync} from 'node:fs'
import {strict as assert} from 'node:assert'
const prefix=process.argv[2] ?? 'deliverables/v0.3.0/test/edited'
const fit=readFileSync(prefix+'.fit')
const decoder=new Decoder(Stream.fromByteArray(new Uint8Array(fit)))
assert(decoder.isFIT())
assert(decoder.checkIntegrity())
const {messages,errors}=decoder.read({convertDateTimesToDates:false})
assert.deepEqual(errors,[])
assert.equal(messages.fileIdMesgs[0].type,'course')
assert.equal(messages.courseMesgs[0].sport,'cycling')
const gpx=readFileSync(prefix+'.gpx','utf8')
const points=Array.from(gpx.matchAll(/<trkpt lat="([^"]+)" lon="([^"]+)">(?:<ele>([^<]+)<\/ele>)?<\/trkpt>/g))
const rec=messages.recordMesgs
assert.equal(rec.length,points.length)
assert(rec.length>1)
let maxOffset=0, time=0, dist=0
for (let i=0;i<points.length;i++){
 const [_,lat,lon,z]=points[i], p=rec[i]
 const off=Math.max(Math.abs(p.positionLat*180/2147483648-Number(lat)), Math.abs(p.positionLong*180/2147483648-Number(lon)))
 maxOffset=Math.max(off,maxOffset)
 assert(off<1e-6)
 if(z!=null)assert(Math.abs((p.altitude??p.enhancedAltitude)-Number(z))<.11)
 assert(p.timestamp>=time&&p.distance>=dist)
 time=p.timestamp;dist=p.distance
}
const laps=messages.lapMesgs[0]
assert(Math.abs(laps.totalDistance-dist)<0.1)
const cues=messages.coursePointMesgs??[]
assert(cues.length>=2)
assert.equal(cues[0].distance,0)
assert.equal(cues.at(-1).distance,dist)
let cursor=0
for (const [index, cue] of cues.entries()) {
 assert.equal(cue.messageIndex,index)
 assert(cue.name?.trim())
 while(cursor<rec.length && rec[cursor].distance<cue.distance) cursor++
 const anchor=rec[cursor]
 assert(anchor && ['timestamp','positionLat','positionLong','distance'].every(k=>anchor[k]===cue[k]))
}
console.log(JSON.stringify({prefix,fitHeaderCRC:true,fileCRC:true,decodeErrors:errors.length,
    coursePoints:cues.map(({name,type,distance})=>({name,type,distance})),
    sport:messages.courseMesgs[0].sport,records:rec.length,gpxPoints:points.length,maxDeltaDeg:maxOffset,
    meters:dist,ascent: laps.totalAscent,descent:laps.totalDescent,events:messages.eventMesgs.map(e=>e.eventType)},null,2))
