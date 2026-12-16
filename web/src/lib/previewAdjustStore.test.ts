import { describe, expect, it } from 'vitest'
import { createPreviewAdjustStore, type PreviewAdjustStoreDeps } from './previewAdjustStore'

function memoryDeps(initial: string | null = null) {
  let stored: string | null = initial
  const writes: string[] = []
  const deps: PreviewAdjustStoreDeps = {
    get: () => stored,
    set: (value) => {
      stored = value
      writes.push(value)
    },
  }
  return { deps, writes, read: () => stored }
}

describe('createPreviewAdjustStore', () => {
  it('starts neutral and full when storage is empty', () => {
    const store = createPreviewAdjustStore(memoryDeps().deps)
    expect(store.gamma()).toBe(1)
    expect(store.volume()).toBe(1)
    expect(store.muted()).toBe(false)
  })

  it('adjustments persist and a fresh store reads them back', () => {
    const mem = memoryDeps()
    const first = createPreviewAdjustStore(mem.deps)
    first.adjustGamma(3)
    first.adjustVolume(-8)
    expect(first.gamma()).toBe(1.15)
    expect(first.volume()).toBe(0.6)

    const second = createPreviewAdjustStore(mem.deps)
    expect(second.gamma()).toBe(1.15)
    expect(second.volume()).toBe(0.6)
  })

  it('reset gamma returns to neutral and persists that too', () => {
    const mem = memoryDeps()
    const store = createPreviewAdjustStore(mem.deps)
    store.adjustGamma(5)
    store.resetGamma()
    expect(store.gamma()).toBe(1)
    expect(createPreviewAdjustStore(mem.deps).gamma()).toBe(1)
  })

  it('the mute toggle silences, remembers, and returns — across a reload', () => {
    const mem = memoryDeps()
    const store = createPreviewAdjustStore(mem.deps)
    store.adjustVolume(-10) // 0.5
    store.toggleMute()
    expect(store.volume()).toBe(0)
    expect(store.muted()).toBe(true)
    expect(store.lastVolume()).toBe(0.5)

    const reloaded = createPreviewAdjustStore(mem.deps)
    expect(reloaded.muted()).toBe(true)
    reloaded.toggleMute()
    expect(reloaded.volume()).toBe(0.5)
  })

  it('a sounding setVolume becomes the mute memory; silencing keeps the old one', () => {
    const store = createPreviewAdjustStore(memoryDeps().deps)
    store.setVolume(0.4)
    expect(store.lastVolume()).toBe(0.4)
    store.setVolume(0)
    expect(store.lastVolume()).toBe(0.4)
    store.toggleMute()
    expect(store.volume()).toBe(0.4)
  })

  it('out-of-range writes clamp; a no-op write does not touch storage', () => {
    const mem = memoryDeps()
    const store = createPreviewAdjustStore(mem.deps)
    store.setGamma(99)
    expect(store.gamma()).toBe(2)
    const writes = mem.writes.length
    store.setGamma(99)
    store.setVolume(1)
    expect(mem.writes.length).toBe(writes)
  })

  it('corrupt storage is the defaults, never a wedge', () => {
    const store = createPreviewAdjustStore(memoryDeps('{nope').deps)
    expect(store.gamma()).toBe(1)
    expect(store.volume()).toBe(1)
  })

  it('a storage failure keeps the adjustment for the session', () => {
    const store = createPreviewAdjustStore({
      get: () => null,
      set: () => {
        throw new Error('quota')
      },
    })
    store.adjustGamma(2)
    store.adjustVolume(-4)
    expect(store.gamma()).toBe(1.1)
    expect(store.volume()).toBe(0.8)
  })
})
