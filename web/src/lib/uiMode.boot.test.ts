// The boot snippet in index.html is the pre-paint half of the UI-mode switch:
// it must mirror parseUiMode's "anything but classic is the default" rule, or
// a returning user sees a flash of the other shell/theme. Pin both halves
// together so a future default flip cannot land half-done.
import { readFileSync } from 'node:fs'
import { describe, expect, it } from 'vitest'
import { DEFAULT_UI_MODE } from './uiMode'

const html = readFileSync(new URL('../../index.html', import.meta.url), 'utf8')

describe('UI-mode boot contract', () => {
  it('ships the console as the default', () => {
    expect(DEFAULT_UI_MODE).toBe('next')
  })

  it('mirrors the parse predicate before first paint', () => {
    expect(html).toMatch(/localStorage\.getItem\('lenscast\.ui'\) === 'classic' \? 'classic' : 'next'/)
    expect(html).not.toMatch(/=== 'next' \? 'next' : 'classic'/)
  })
})
