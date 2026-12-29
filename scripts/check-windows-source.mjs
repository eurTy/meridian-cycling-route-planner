// Check the actual revision under test without building or archiving a release.
import assert from 'node:assert/strict'
import { execFileSync } from 'node:child_process'
import { checkSourcePaths, publicEnvTemplate } from './windows-release-source.mjs'

const git = (...args) => execFileSync('git', args, {
  cwd: new URL('../', import.meta.url), encoding: 'utf8', maxBuffer: 64 * 1024 * 1024
})
const commit = git('rev-parse', '--verify', 'HEAD^{commit}').trim()
if (process.env.GITHUB_ACTIONS === 'true') {
  assert.equal(commit, process.env.GITHUB_SHA, 'Checkout must match the event commit')
}
const paths = git('ls-tree', '-r', '-z', '--name-only', commit).split('\0').filter(Boolean)
assert(paths.includes(publicEnvTemplate), 'The current source tree requires the public template')
const envTemplateText = git('cat-file', 'blob', `${commit}:${publicEnvTemplate}`)
checkSourcePaths(paths, { envTemplateText })
console.log(`Checked ${paths.length} paths and ${publicEnvTemplate} at ${commit}`)
