const fs = require('node:fs')
const path = require('node:path')
const assert = require('node:assert/strict')

const logFile = process.argv[2] || 'deliverables/test/arm64-engine.log'
const root = path.dirname(logFile)
const raw = fs.readFileSync(logFile, 'utf8').split('lab begin').at(-1)
assert.ok(raw.includes('lab complete'), 'Wait for a complete lab run')
const lines = raw.split(/\r?\n/)
const mb = n => +(Number(n) / 1048576).toFixed(2)
const median = v => +((v[Math.floor((v.length - 1) / 2)] + v[Math.floor(v.length / 2)]) / 2).toFixed(2)
const r = {}
for (const [group,count] of [['short',3],['long',3],['edits',20]]) {
  const samples = lines.filter(s => s.includes('lab ' + group + ' #'))
  assert.equal(samples.length, count)
  const sorted = samples.map(s => Number(s.match(/ms=([\d.]+)/)[1])).sort((a,b) => a-b)
  const [,j,n] = lines.find(s => s.includes('lab ' + group + ' peak')).match(/peakJavaBytes=(\d+) peakNativeBytes=(\d+)/)
  r[group] = {
    runs: samples.length, medianMs: median(sorted), minMs: sorted[0], maxMs: sorted.at(-1),
    peakJavaMiB: mb(j), peakNativeMiB: mb(n),
    missingHeightPoints: samples.reduce((count,s) => count + Number(s.match(/missing=(\d+)/)[1]), 0)
  }
}
r.editsMem = Object.fromEntries(['baseline','end','settled'].map(k => {
  const [,j,n,p] = lines.find(s => s.includes('edits ' + k)).match(/javaBytes=(\d+) nativeBytes=(\d+) pssKiB=(\d+)/)
  return [k, {javaMiB:mb(j), nativeMiB:mb(n), pssMiB:mb(+p * 1024)}]
}))
const get = f => fs.readFileSync(path.join(root,f),'utf8')
if (fs.existsSync(path.join(root, 'ui-20.log'))) {
  const entries = get('ui-20.log').split(/\r?\n/)
  r.changes = entries.filter(s => s.includes('adopt mode=')).length
  const previews = entries.filter(s => /preview id=\d+ elapsedMs=/.test(s))
      .map(s => Number(s.match(/elapsedMs=(\d+)/)[1])).sort((a,b) => a-b)
  r.uiPreview = {count:previews.length, medianMs:median(previews), minMs:previews[0], maxMs:previews.at(-1)}
  r.uiPSSMiB = Object.fromEntries(['start','5','10','15','20','idle'].map(n =>
    [n,mb(Number(get('ui-' + n + '.txt').match(/TOTAL PSS:\s+(\d+)/)[1])*1024)]))
}
console.log(JSON.stringify(r,null,2))
