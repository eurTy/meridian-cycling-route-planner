const fs = require('node:fs')
const path = require('node:path')
const zip = require('jszip')
const crypto = require('node:crypto')
const assert = require('node:assert/strict')

const read = (p) => fs.readFileSync(p)
const sha = (b) => crypto.createHash('sha256').update(b).digest('hex')

async function run() {
  const root = path.resolve(__dirname, '..')
  const apkArg = process.argv[2]
  const apkPath = apkArg
    ? path.resolve(apkArg)
    : path.join(root, 'app/build/outputs/apk/release/Meridian-Android-0.4.0-arm64-release.apk')

  const jar = read(path.join(root, 'brouter-core/libs/brouter-1.7.10-meridian.jar'))
  const meta = JSON.parse(read(path.join(root, 'brouter-core/upstream.json'), 'utf8'))
  assert.equal(sha(jar), meta.coreSha256)
  const j = await zip.loadAsync(jar)
  assert.equal(Object.keys(j.files).length, 119)
  for (const patch of meta.patches) {
    assert.equal(sha(await j.file(patch.name).async('nodebuffer')), patch.sha256)
  }

  const b = read(apkPath)
  const a = await zip.loadAsync(b, { checkCRC32: true })
  const d = Object.keys(a.files)
  const file = async (f) => a.file(f).async('nodebuffer')

  const libraries = d.filter((p) => p.endsWith('.so'))
  assert(libraries.some((f) => f.endsWith('libmaplibre.so')))
  assert(libraries.every((p) => p.startsWith('lib/arm64-v8a/')))

  const brf = d.filter((p) => p.endsWith('.brf'))
  const profiles = path.join(root, '../resources/profiles')
  const expected = ['cycling-distance.brf', 'cycling-frontage-first.brf', 'cycling-main-road.brf']
  assert.deepEqual(brf.sort(), expected.map((name) => 'assets/profiles2/' + name))
  const rows = []
  assert.equal(d.filter((p) => p.endsWith('.rd5')).length, 0)

  for (const name of [
    ...brf,
    'assets/profiles2/lookups.dat',
    'assets/nanchang.geojson',
    'assets/style.json',
    'assets/mainland.json',
    'assets/engine.txt',
    'assets/NOTICE.txt',
    'assets/BRouter-LICENSE.txt'
  ]) {
    const data = await file(name)
    if (name.endsWith('.brf') || name.endsWith('lookups.dat')) {
      rows.push(`${sha(data)} ${data.length} ${name.slice(7)}`)
    }
    if (name.endsWith('engine.txt')) {
      const normalized = (buf) => buf.toString().trim().split(/\r?\n/).filter(Boolean)
      assert.deepEqual(normalized(data).sort(), rows.sort(), 'Unexpected APK engine hashes or lengths')
    } else if (name.endsWith('.brf')) {
      assert(data.equals(read(path.join(profiles, path.basename(name)))), `Desktop mismatch: ${name}`)
    } else {
      assert(data.equals(read(path.join(root, 'app/src/main', name))), `Mismatch: ${name}`)
    }
    if (/\.(brf|rd5|dat)$/.test(name)) {
      const distPath = path.join(root, '../dist/brouter-core', name.slice(7))
      if (process.argv.includes('--strict-dist') && fs.existsSync(distPath)) {
        assert(data.equals(read(distPath)))
      }
    }
  }

  // Verify shared desktop styles bundled via runtimeAssets
  for (const styleName of ['liberty.json', 'bright.json', 'positron.json']) {
    const bundled = await file(`assets/styles/${styleName}`)
    const source = read(path.join(root, '../src/shared/styles', styleName))
    assert(bundled.equals(source), `Style mismatch: ${styleName}`)
  }

  const classes = d.filter((p) => /^classes\d*\.dex$/.test(p))
  const dex = Buffer.concat(await Promise.all(classes.map(file)))
  for (const cls of [
    'Lbtools/router/RoutingEngine;',
    'Lbtools/router/BRouterStructureGrades;',
    'Lcn/meridian/pocket/Engine;',
    'Lcn/meridian/pocket/RoutingCoordinator;',
    'Lcn/meridian/pocket/MeridianDb_Impl;',
    'Lcn/meridian/pocket/AmapGateway;',
    'Lcn/meridian/pocket/Portable;',
    'Lcn/meridian/pocket/SegmentStore;',
    'Lcn/meridian/pocket/DesktopPointerAdapter;',
    'Lorg/maplibre/android/maps/MapView;'
  ]) {
    assert(dex.includes(Buffer.from(cls)), `Missing class in DEX: ${cls}`)
  }
  assert(!dex.includes(Buffer.from('Lroadplan/routing/ParentBoundRouteServer;')))

  console.log(
    `OK: ${path.basename(apkPath)} (${b.length} bytes, sha256=${sha(b)}) | 119 core classes, ${meta.patches.length} patch hashes, 3 BRF + 3 shared styles, 0 bundled RD5`
  )
}

run().catch((e) => {
  console.error(e)
  process.exitCode = 1
})
