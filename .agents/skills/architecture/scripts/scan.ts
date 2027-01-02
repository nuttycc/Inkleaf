// Read a committed tree only. Usage and sampling assumptions: ../references/coupling.md
import { execFileSync } from 'node:child_process'
import { parseArgs } from 'node:util'

const { values } = parseArgs({
  options: {
    ref: { type: 'string', default: 'HEAD' },
    commits: { type: 'string', default: '100' },
    limit: { type: 'string', default: '12' },
    focus: { type: 'string', default: '' },
    help: { type: 'boolean' },
  },
})
if (values.help) {
  console.log('bun scan.ts [--ref HEAD] [--commits 1..2000] [--limit 1..100] [--focus path-substring]')
  process.exit(0)
}

function positive(value: string, max: number): number {
  if (!/^\d+$/.test(value) || Number(value) < 1 || Number(value) > max) {
    throw new Error(`Expected an integer in 1..${max}, received ${value}`)
  }
  return Number(value)
}

const count = positive(values.commits, 2000)
const limit = positive(values.limit, 100)
const focus = values.focus.toLowerCase()
const matches = (path: string) => path.toLowerCase().includes(focus)
const root = execFileSync('git', ['rev-parse', '--show-toplevel'], { encoding: 'utf8' }).trimEnd()
function git(...args: string[]) {
  return execFileSync('git', ['--no-pager', ...args], {
    cwd: root, encoding: 'utf8', maxBuffer: 64 * 1024 * 1024,
  })
}

const revision = git('rev-parse', '--verify', '--end-of-options', `${values.ref}^{commit}`).trim()
const paths = new Set(git('ls-tree', '-rz', '--name-only', revision).split('\0').filter(path =>
  /^(app\/src\/(main|debug)\/|plugin-sources\/(?!dist\/)|gradle\/libs\.versions\.toml$|(?:app\/)?(?:build|settings)\.gradle\.kts$|gradle\.properties$)/.test(path),
))

function history() {
  const touches = new Map<string, number>()
  const eligible = new Map<string, number>()
  const pairs = new Map<string, { a: string, b: string, together: number, example: string }>()
  const log = git('log', '--no-merges', '--no-renames', '--no-show-signature', '--format=%x00commit:%H',
    '-z', '--name-only', '-n', String(count), revision, '--')
  // With -z each header is NUL-prefixed; the first path follows a formatting newline.
  const commits = log.split('\0commit:').slice(1)
  let skippedWide = 0
  for (const entry of commits) {
    const [hash, ...changed] = entry.replace('\0\n', '\0').split('\0')
    const files = changed.filter(path => paths.has(path)).sort()
    for (const file of files) touches.set(file, (touches.get(file) ?? 0) + 1)
    if (files.length > 30) {
      skippedWide++
      continue
    }
    for (const [i, a] of files.entries()) {
      eligible.set(a, (eligible.get(a) ?? 0) + 1)
      for (const b of files.slice(i + 1)) {
        if (!matches(a) && !matches(b)) continue
        const key = `${a}\0${b}`
        const pair = pairs.get(key) ?? { a, b, together: 0, example: hash.slice(0, 12) }
        pair.together++
        pairs.set(key, pair)
      }
    }
  }
  const hotspots = [...touches].filter(([path]) => matches(path))
    .sort((a, b) => b[1] - a[1]).slice(0, limit).map(([path, commits]) => ({ path, commits }))
  const cochanges = [...pairs.values()].filter(pair => pair.together >= 2)
    .sort((a, b) => b.together - a.together).slice(0, limit)
    .map(pair => ({ ...pair, aTouches: eligible.get(pair.a), bTouches: eligible.get(pair.b) }))
  return { sampled: commits.length, skippedWide, hotspots, cochanges }
}

function imports() {
  const sources = [...paths].filter(p => p.startsWith('app/src/main/') && p.endsWith('.kt'))
  if (!sources.length) return { kotlinFiles: 0, imports: [] }
  const text = git('grep', '--no-color', '--no-textconv', '-z', '-I', '-E', '^(package|import) ',
    revision, '--', 'app/src/main/*.kt')
  const packages = new Map<string, string>()
  const imports = new Map<string, string[]>()
  // git grep -z on a tree prints <hash>:<file> NUL <matching line> LF.
  for (const [, path, kind, name] of text.matchAll(/(?:^|\n)[a-f0-9]+:([^\0]+)\0(package|import) +([^\s;]+)/g)) {
    if (kind === 'package') packages.set(path, name)
    else if (matches(path)) {
      const names = imports.get(path) ?? []
      names.push(name)
      imports.set(path, names)
    }
  }
  const known = [...new Set(packages.values())].sort((a, b) => b.length - a.length)
  type Edge = { from: string, to: string, files: number, examples: string[] }
  const edges = new Map<string, Edge>()
  for (const [file, names] of imports) {
    const from = packages.get(file)
    if (!from) continue
    // Android-generated imports say little about dependencies on the root application package.
    const targets = new Set(names.filter(name => !/\.(R|BuildConfig)(\.|$)/.test(name))
      .map(name => known.find(pkg => name.startsWith(pkg + '.'))))
    for (const to of targets) {
      if (!to || from === to) continue
      const key = `${from}\0${to}`
      const edge: Edge = edges.get(key) ?? { from, to, files: 0, examples: [] }
      edge.files++
      if (edge.examples.length < 2) edge.examples.push(file)
      edges.set(key, edge)
    }
  }
  return {
    kotlinFiles: sources.length, parsedPackages: packages.size,
    imports: [...edges.values()].sort((a, b) => b.files - a.files).slice(0, limit),
  }
}

console.log(JSON.stringify({
  revision, shallow: git('rev-parse', '--is-shallow-repository').trim() === 'true',
  focus: values.focus, limit, ...history(), ...imports(),
}, null, 2))
