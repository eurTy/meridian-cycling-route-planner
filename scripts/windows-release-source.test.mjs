import assert from 'node:assert/strict'
import { createHash } from 'node:crypto'
import { readFileSync } from 'node:fs'
import { test } from 'node:test'
import JSZip from 'jszip'
import { assertPublicEnvTemplate, checkSourcePaths, verifyAndroidSample } from './windows-release-source.mjs'

const assets = 'android/app/src/main/assets/'
const tile = assets + 'segments4/E115_N25.rd5'
const manifest = assets + 'engine.txt'
const read = path => readFileSync(new URL('../' + path, import.meta.url))
const sample = read(tile)
const engine = read(manifest).toString('utf8')
const hash = data => createHash('sha256').update(data).digest('hex')
const prefix = 'Meridian-test'

function source(data = sample, text = engine) {
  return new JSZip().file(prefix + '/' + tile, data).file(prefix + '/' + manifest, text)
}

test('the committed Android sample and engine manifest pass together', async () => {
  checkSourcePaths([tile, manifest, 'README.md'])
  const archive = await JSZip.loadAsync(await source().generateAsync({ type: 'nodebuffer' }), { checkCRC32: true })
  assert.deepEqual(await verifyAndroidSample(archive, prefix), {
    path: tile, bytes: sample.length, sha256: hash(sample)
  })
})

test('reject all other tiles, including path and case variants', () => {
  for (const path of [tile.replace('N25', 'N20'), tile.toUpperCase(), 'E115_N25.rd5',
    'dist/brouter-core/segments4/E115_N25.rd5', assets + 'backup/E115_N25.rd5', 'misc.Rd5']) {
    assert.throws(() => checkSourcePaths([tile, manifest, path]), /Do not package/, path)
  }
})

test('private and local inputs remain forbidden', () => {
  for (const path of ['.env', 'test/.env.meridian.local', 'data.gpkg', 'link.LNK', 'id.key', 'cert.PEM']) {
    assert.throws(() => checkSourcePaths([tile, manifest, path]), /Do not package/, path)
  }
})

test('the formal check accepts an old tree without the template', () => {
  checkSourcePaths([tile, manifest, 'README.md'])
})

test('the formal check accepts the committed placeholder-only template', () => {
  const text = read('.env.example').toString('utf8')
  assertPublicEnvTemplate(text)
  checkSourcePaths([tile, manifest, '.env.example'], { envTemplateText: text })
})

test('a listed template without usable text fails', () => {
  for (const options of [{}, { envTemplateText: undefined }, { envTemplateText: null }, { envTemplateText: 42 }]) {
    assert.throws(() => checkSourcePaths([tile, manifest, '.env.example'], options),
      /Public env template text is required/, JSON.stringify(options))
  }
})

test('a non-empty assignment fails without echoing its content', () => {
  const simulated = 'MERIDIAN_DEFAULT_AMAP_KEY=simulated-value-must-not-appear'
  try {
    checkSourcePaths([tile, manifest, '.env.example'], { envTemplateText: simulated })
    assert.fail('expected a rejection')
  } catch (err) {
    assert.match(err.message, /must only declare empty values \(line 1\)/)
    assert(!err.message.includes('simulated-value-must-not-appear'))
    assert(!err.message.includes('MERIDIAN_DEFAULT_AMAP_KEY'))
  }
})

test('only the canonical root .env.example path is allowed', () => {
  for (const path of ['.env', '.env.local', '.env.meridian.local', '.env.example.bak', '.env.example.local',
    'android/.env.example', 'android\\.env.example', 'scripts/.env.example', 'scripts\\.env.example']) {
    assert.throws(() => checkSourcePaths([tile, manifest, path]), /Do not package/, path)
  }
})

test('missing tracked sample, archived tile or manifest fails closed', async () => {
  assert.throws(() => checkSourcePaths([manifest]), /Missing Android sample/)
  for (const path of [tile, manifest]) {
    await assert.rejects(verifyAndroidSample(source().remove(prefix + '/' + path), prefix), /Missing/)
  }
})

test('reject truncation even when the working copy is intact', async () => {
  await assert.rejects(verifyAndroidSample(source(sample.subarray(1)), prefix), /Unexpected size/)
})

test('reject same-size substitution even with an edited manifest', async () => {
  const changed = Buffer.from(sample)
  changed[0] ^= 1
  await assert.rejects(verifyAndroidSample(source(changed), prefix), /Unexpected SHA-256/)
  const edited = engine.replace(hash(sample), hash(changed))
  await assert.rejects(verifyAndroidSample(source(changed, edited), prefix), /engine\.txt/)
})

test('engine.txt must contain exactly one matching tile record', async () => {
  const row = engine.split(/\r?\n/).find(line => line.endsWith('.rd5'))
  for (const text of [engine.replace(row, ''), engine + '\n' + row, engine.replace('N25', 'N20'),
    engine.replace(String(sample.length), '1'), engine.replace(hash(sample), '0'.repeat(64))]) {
    await assert.rejects(verifyAndroidSample(source(sample, text), prefix), /engine\.txt/)
  }
})
