import { readFileSync } from 'node:fs'
import { dirname, join, relative } from 'node:path'
import { fileURLToPath } from 'node:url'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { newId } from './ids'
import { walkSource } from '../testing/sourceWalk'

// The mint under the insecure-origin conditions that motivated it: vitest
// always runs with Node's full webcrypto, so every fallback branch needs the
// global stubbed away — exactly what a browser on http://<phone>:8080 does
// not provide (issue #28: both Detection Add zone buttons threw there).
afterEach(() => vi.unstubAllGlobals())

const UUID = '01890a5d-ac96-774b-bcce-b302099a8057'

function stubCrypto(value: unknown): void {
  vi.stubGlobal('crypto', value)
}

describe('newId — the shared client-side id mint', () => {
  it('returns the engine UUID when the crypto object offers one', () => {
    stubCrypto({ randomUUID: () => UUID })
    expect(newId()).toBe(UUID)
  })

  it('falls back on the plain-http shape — crypto present, the UUID mint absent', () => {
    // What a browser hands out on http://<phone-ip>:8080: a Crypto object,
    // but no randomUUID method on it.
    stubCrypto({})
    const first = newId()
    const second = newId()
    expect(first).toMatch(/^[a-z0-9]+-[a-z0-9]+$/)
    expect(first).not.toBe('')
    expect(second).not.toBe(first)
  })

  it('falls back when there is no crypto object at all', () => {
    stubCrypto(undefined)
    const id = newId()
    expect(id).toMatch(/^[a-z0-9]+-[a-z0-9]+$/)
    expect(id).not.toBe('')
  })

  it('falls back when the UUID mint exists but throws', () => {
    stubCrypto({ randomUUID: () => { throw new Error('denied') } })
    const id = newId()
    expect(id).toMatch(/^[a-z0-9]+-[a-z0-9]+$/)
    expect(id).not.toBe('')
  })
})

// The dialect test, in the noNativeTitle shape: the token is legal in exactly
// one production file, so a new bare call is a human decision recorded here,
// not a silent regression of issue #28. Rooted at web/ rather than web/src,
// because not everything the dashboard ships is TypeScript: public/ is copied
// verbatim (push-sw.js runs in the browser) and index.html is the page. Test
// files and src/testing/ (the shared test support) are exempt — they name the
// token to stub it away, and production code never imports them.
const WEB_ROOT = join(dirname(fileURLToPath(import.meta.url)), '..', '..')
const SOURCE_EXTENSIONS = ['.ts', '.tsx', '.js', '.mjs', '.cjs', '.html']

/** Every shipped web source, as a path relative to web/. */
function* productionSources(): Generator<string> {
  for (const file of walkSource(WEB_ROOT, SOURCE_EXTENSIONS)) {
    const rel = relative(WEB_ROOT, file).split('\\').join('/')
    if (rel.startsWith('src/testing/')) continue
    yield rel
  }
}

describe('the mint is the one home of the UUID token', () => {
  it('no production source outside lib/ids.ts names randomUUID', () => {
    const offenders: string[] = []
    for (const rel of productionSources()) {
      if (rel === 'src/lib/ids.ts') continue
      if (readFileSync(join(WEB_ROOT, rel), 'utf8').includes('randomUUID')) offenders.push(rel)
    }
    expect(offenders, 'a bare UUID mint outside lib/ids — import { newId } from the shared helper instead, ' +
      'or extend this test with the reason').toEqual([])
  })

  // A scan with no offender to show cannot prove what it looked at: pin the
  // reach here, so a narrowed extension list or a mis-rooted walk fails loudly.
  it('the scan reaches the TypeScript and the files Vite ships verbatim', () => {
    const walked = [...productionSources()]
    expect(walked).toEqual(expect.arrayContaining(['index.html', 'public/push-sw.js', 'tailwind.config.js', 'src/lib/ids.ts']))
    expect(walked.filter((rel) => rel.includes('.test.') || rel.startsWith('src/testing/'))).toEqual([])
  })
})
