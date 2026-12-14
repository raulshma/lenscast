// The push service worker (public/push-sw.js) localizes the alert title by
// payload type + browser language: the phone composes English copy, but the
// worker knows the dashboard's language. Loaded here against stub
// self/navigator globals so the shipped file itself is the test subject.
import { readFileSync } from 'node:fs'
import { describe, expect, it } from 'vitest'

const SW_SOURCE = readFileSync(new URL('../../public/push-sw.js', import.meta.url), 'utf8')

interface ShownNotification {
  title: string
  options: { body: string }
}

function loadWorker(languages: string[]): {
  push: (payload: unknown, parseFails?: boolean) => ShownNotification
} {
  const listeners = new Map<string, (event: never) => void>()
  const shown: ShownNotification[] = []
  const selfStub = {
    addEventListener: (name: string, fn: (event: never) => void) => listeners.set(name, fn),
    skipWaiting: () => {},
    clients: { claim: async () => {}, matchAll: async () => [], openWindow: async () => {} },
    registration: {
      scope: 'http://lenscast.test/',
      showNotification: (title: string, options: { body: string }) => {
        shown.push({ title, options })
        return Promise.resolve()
      },
    },
  }
  const run = new Function('self', 'navigator', SW_SOURCE) as (
    self: unknown,
    navigator: unknown,
  ) => void
  run(selfStub, { languages })
  const handler = listeners.get('push')
  if (!handler) throw new Error('push-sw.js registered no push listener')
  return {
    push: (payload, parseFails = false) => {
      shown.length = 0
      handler({
        data: {
          json: () => {
            if (parseFails) throw new Error('not json')
            return payload
          },
        },
        waitUntil: () => {},
      } as never)
      const first = shown[0]
      if (!first) throw new Error('push handler showed no notification')
      return first
    },
  }
}

describe('push-sw localization', () => {
  it('renders a German motion title and battery word for a German browser', () => {
    const sw = loadWorker(['de-DE'])
    const shown = sw.push({
      title: 'LensCast Motion alert',
      body: 'Driveway · battery 87%',
      tag: 'lenscast-motion',
      type: 'motion',
    })
    expect(shown.title).toBe('LensCast: Bewegung erkannt')
    expect(shown.options.body).toBe('Driveway · Akku 87%')
  })

  it('keeps the payload strings for an unknown type in an English browser', () => {
    const sw = loadWorker(['en-US'])
    const shown = sw.push({ title: 'Custom title', body: 'Custom body', type: 'custom' })
    expect(shown.title).toBe('Custom title')
    expect(shown.options.body).toBe('Custom body')
  })

  it('localizes the generic body when the payload does not parse', () => {
    const sw = loadWorker(['fr-FR'])
    const shown = sw.push(null, true)
    expect(shown.title).toBe('LensCast')
    expect(shown.options.body).toBe('Événement de détection')
  })

  it('falls back to the payload title when the type is known but the locale is not', () => {
    const sw = loadWorker(['ja-JP'])
    const shown = sw.push({ title: 'LensCast Motion alert', body: '', type: 'motion' })
    // ja is unsupported, so the worker locale is en — whose motion title
    // happens to equal the phone's English composition.
    expect(shown.title).toBe('LensCast Motion alert')
    expect(shown.options.body).toBe('Detection event')
  })
})
