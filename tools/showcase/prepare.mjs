import { readFileSync, writeFileSync, copyFileSync, mkdirSync } from 'node:fs'
import { resolve } from 'node:path'
import { makeCatalog } from './catalog.mjs'

const root = resolve(process.argv[2], 'app/src/androidTest')
const assets = resolve(root, 'assets/showcase')
mkdirSync(assets, { recursive: true })
await makeCatalog(assets)
copyFileSync('tools/showcase/demo-plugin.js', resolve(assets, 'plugin.js'))
// Reuse the private viewport profiles and isolated host in the disposable build.
const fixture = resolve(root, 'java/tv/prism/ViewportMatrixContractTest.kt')
const source = readFileSync(fixture, 'utf8')
const marker = 'class ViewportMatrixContractTest {'
if (!source.includes(marker)) throw Error('Viewport fixture has changed')
writeFileSync(fixture, source.replace("import tv.prism.sources.cachedAccountInfo", "import tv.prism.sources.fetchAccountInfo\nimport tv.prism.sources.cachedAccountInfo").replace(marker, () => marker + '\n' + readFileSync('tools/showcase/Scenes.kt', 'utf8')))
