const fs=require('node:fs'),path=require('node:path')
const main=fs.readFileSync('src/shared/contour-quality.ts','utf8')
const text=main.replaceAll('primary * .9','primary * '+process.argv[2]).replace('!detail && !secondary && edge','!detail && edge').replace('if (detail && span < 96 * unit)','if (detail && !a && !b && span < 96 * unit)').replace('if (a && b && !detail)','if (a && b && (!detail || extend))').replace('  supported?:','  extend: boolean, supported?:').replace('detail || secondary, paths, supported','detail || secondary, paths, secondary, supported')
const lib=require('./util.cjs')
const a={...lib.shared()}
a.cq=require('esbuild').buildSync({stdin:{contents:text,loader:'ts',resolveDir:path.resolve('src/shared')},bundle:true,format:'cjs',platform:'node',write:false}).outputFiles[0].text
const m={exports:{}}
new Function('module','exports','require',a.cq)(m,m.exports,require)
a.cq=m.exports
lib.shared=()=>a
lib.write=()=>{}
require('./real-contours.cjs')
require('./contours.cjs')