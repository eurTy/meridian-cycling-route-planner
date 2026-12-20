const fs = require('node:fs')
const path = require('node:path')
const { createHash } = require('node:crypto')
const assert = require('node:assert/strict')
const zip = require('jszip')
const dir = process.argv[2] || 'deliverables/v0.3.0/test'
const sha = b => createHash('sha256').update(b).digest('hex')

async function verify(name) {
  const archive = await zip.loadAsync(fs.readFileSync(path.join(dir, name)), {checkCRC32:true})
  const raw = await archive.file('manifest.json').async('nodebuffer')
  const m = JSON.parse(raw)
  assert.equal(m.format,'meridian')
  assert.equal(m.version,1)
  assert.equal(m.crs,'EPSG:4326')
  const files = new Map()
  for (const file of m.entries) {
    const b = await archive.file(file.path).async('nodebuffer')
    assert.equal(b.length,file.bytes)
    assert.equal(sha(b),file.sha256)
    assert(!files.has(file.path))
    files.set(file.path, JSON.parse(b))
  }
  assert.equal(files.size+1,Object.keys(archive.files).length)
  const r = files.get('route.json')
  const segments = r.legs.map(leg=>({
    mode:leg.mode, hidden:leg.via.length, lines:[leg.selected,...leg.alternatives].map(id=>{
      const t=files.get('tracks/'+id+'.json')
      assert.equal(t.id,id)
      return {points:t.positions.length,missingHeight:t.positions.filter(p=>p[2]==null).length,source:t.parts[0].source}
    })
  }))
  return {name,id:m.documentId,hash:sha(raw),parent:m.parentManifestSha256,version:m.revision,verifiedMembers:files.size,segments}
}
async function run(){
  const [original,edit,river]=await Promise.all(['xiamen.meridian','edited.meridian','river.meridian'].map(verify))
  assert.equal(original.id,edit.id)
  assert.equal(original.hash,edit.parent)
  assert.equal(original.version+1,edit.version)
  assert.equal(edit.segments[0].hidden,1)
  assert.equal(edit.segments[0].lines[0].points,133)
  assert.equal(edit.segments[0].lines[1].points,original.segments[0].lines[0].points)
  assert.equal(river.segments.length,2)
  console.log(JSON.stringify({crc:true,entryHashes:true,verifiedParent:true,books:[original,edit,river]},null,2))
}
run().catch(e=>{console.error(e); process.exitCode=1})
