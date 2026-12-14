import { readFileSync } from 'node:fs'
import { describe, expect, it } from 'vitest'
// The emitter is a plain-node script with no type declarations; its runtime
// surface exercised here is the single pure `generate(doc) -> string`.
// @ts-expect-error -- untyped .mjs import, by design (zero dependencies)
import { generate } from '../../../scripts/gen-wire.mjs'

const document = JSON.parse(
  readFileSync(new URL('../../../contract/openapi.json', import.meta.url), 'utf8'),
)
const committed = readFileSync(new URL('./wire.ts', import.meta.url), 'utf8')

describe('generated wire types', () => {
  it('wire.ts is exactly what the committed document generates', () => {
    // A bare `npm test` is the staleness gate: a document change that skips
    // `npm run gen` fails here, with no Gradle step involved.
    expect(generate(document)).toBe(committed)
  })
})
