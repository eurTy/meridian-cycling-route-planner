import assert from 'node:assert/strict'
import { createHash } from 'node:crypto'

// This public sample is pinned independently of the two updatable Windows tiles.
// A new Android snapshot requires review of both this pin and engine.txt.
const assets = 'android/app/src/main/assets/'
const sample = 'segments4/E115_N25.rd5'
const tilePath = assets + sample
const tileBytes = 25454122
const tileSha256 = '9d3a93d25cd90f0b24ffab24d5159637ac5a54ddf1482dafa1beab2673341929'

export function checkSourcePaths(files) {
  for (const file of files) {
    if (file === tilePath) continue
    assert(!/(^|\/)\.env($|[./])|\.(gpkg|rd5|lnk|key|pem)$/i.test(file),
      `Do not package private or local data: ${file}`)
  }
  assert(files.includes(tilePath), `Missing Android sample: ${tilePath}`)
}

export async function verifyAndroidSample(archive, prefix) {
  // Check the actual git archive, never a possibly different working copy.
  const manifest = archive.file(`${prefix}/${assets}engine.txt`)
  const tile = archive.file(`${prefix}/${tilePath}`)
  assert(manifest, 'Missing Android engine.txt in source archive')
  assert(tile, `Missing ${tilePath} in source archive`)

  const rows = (await manifest.async('string')).split(/\r?\n/)
    .map(line => line.trim().split(/\s+/))
    .filter(fields => fields.some(field => /\.rd5$/i.test(field)))
  assert.deepEqual(rows, [[tileSha256, String(tileBytes), sample]],
    'Android engine.txt must list exactly the approved RD5 sample')

  const data = await tile.async('nodebuffer')
  assert.equal(data.length, tileBytes, `Unexpected size for ${tilePath}`)
  const sha256 = createHash('sha256').update(data).digest('hex')
  assert.equal(sha256, tileSha256, `Unexpected SHA-256 for ${tilePath}`)
  return { path: tilePath, bytes: data.length, sha256 }
}
