// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render } from '@solidjs/testing-library'
import { createSignal, type Accessor } from 'solid-js'
import {
  InspectorSectionContext,
  SettingItem,
  useGuardedStreamingSave,
  useGuardedWriter,
  useInspectorReadOnly,
} from './SettingItem'

afterEach(cleanup)

describe('SettingItem', () => {
  it('renders children directly outside the configurable inspector', () => {
    const { container, getByText } = render(() => (
      <SettingItem id="exposure.iso"><span class="original-row">ISO</span></SettingItem>
    ))
    expect(getByText('ISO')).toBeTruthy()
    expect(container.firstElementChild?.className).toBe('original-row')
  })

  it('keeps a conditional written directly under it reactive outside the inspector', () => {
    // Issue #32: the no-provider path used to be a bare `return
    // props.children`, which reads the children once, untracked — a
    // conditional at the top of the children froze on its mount-time branch.
    const [on, setOn] = createSignal(false)
    const { getByText, queryByText } = render(() => (
      <SettingItem id="recording.start-stop">{on() ? <span>Stop</span> : <span>Start</span>}</SettingItem>
    ))
    expect(getByText('Start')).toBeTruthy()
    expect(queryByText('Stop')).toBeNull()

    setOn(true)

    expect(getByText('Stop')).toBeTruthy()
    expect(queryByText('Start')).toBeNull()
  })

  it('suppresses a hidden item without leaving a wrapper behind', () => {
    const { container, queryByText } = render(() => (
      <InspectorSectionContext.Provider value={{ hiddenItems: () => ['exposure.iso'], readOnly: () => false }}>
        <SettingItem id="exposure.iso"><span class="original-row">ISO</span></SettingItem>
      </InspectorSectionContext.Provider>
    ))
    expect(queryByText('ISO')).toBeNull()
    expect(container.childElementCount).toBe(0)
  })

  it('reacts when the placement hidden-item list changes', () => {
    const [hidden, setHidden] = createSignal<string[]>([])
    const { queryByText } = render(() => (
      <InspectorSectionContext.Provider value={{ hiddenItems: hidden, readOnly: () => false }}>
        <SettingItem id="exposure.iso"><span>ISO</span></SettingItem>
      </InspectorSectionContext.Provider>
    ))
    expect(queryByText('ISO')).toBeTruthy()
    setHidden(['exposure.iso'])
    expect(queryByText('ISO')).toBeNull()
    setHidden([])
    expect(queryByText('ISO')).toBeTruthy()
  })
})

describe('useInspectorReadOnly', () => {
  function mountReadOnly(opts: {
    extra?: Accessor<boolean>
    providerReadOnly?: Accessor<boolean>
  } = {}) {
    let readOnly: Accessor<boolean> = () => false
    const Probe = () => {
      readOnly = useInspectorReadOnly(opts.extra)
      return <span>probe</span>
    }
    render(() => (
      opts.providerReadOnly
        ? (
          <InspectorSectionContext.Provider value={{ hiddenItems: () => [], readOnly: opts.providerReadOnly }}>
            <Probe />
          </InspectorSectionContext.Provider>
        )
        : <Probe />
    ))
    return () => readOnly()
  }

  it('is false with neither an extra accessor nor a provider', () => {
    expect(mountReadOnly()()).toBe(false)
  })

  it('honours an extra accessor alone (a prop-only mount, no provider)', () => {
    expect(mountReadOnly({ extra: () => true })()).toBe(true)
  })

  it('honours the inspector context alone', () => {
    expect(mountReadOnly({ providerReadOnly: () => true })()).toBe(true)
  })

  it('ORs the two sources and stays a live accessor, not a snapshot', () => {
    const [extra, setExtra] = createSignal(false)
    const [framed, setFramed] = createSignal(false)
    const readOnly = mountReadOnly({ extra, providerReadOnly: framed })
    expect(readOnly()).toBe(false)
    setExtra(true)
    expect(readOnly()).toBe(true)
    setExtra(false)
    expect(readOnly()).toBe(false)
    setFramed(true)
    expect(readOnly()).toBe(true)
  })
})

describe('useGuardedStreamingSave', () => {
  function mountGuarded(opts: {
    providerReadOnly?: Accessor<boolean>
    extra?: Accessor<boolean>
    debounced?: boolean
  } = {}) {
    const save = vi.fn((_patch: { enabled?: boolean }) => {})
    const saveDebounced = vi.fn((_patch: { enabled?: boolean }) => {})
    // One props object for the mount's life, so a test can swap a writer
    // field on it — the adapter must re-read the field at call time.
    const writers = opts.debounced === false
      ? { updateStreamingAndSave: save }
      : { updateStreamingAndSave: save, updateStreamingDebounced: saveDebounced }
    let api: ReturnType<typeof useGuardedStreamingSave<{ enabled?: boolean }>>
    const Probe = () => {
      api = useGuardedStreamingSave(writers, opts.extra)
      return <span>probe</span>
    }
    render(() => (
      opts.providerReadOnly
        ? (
          <InspectorSectionContext.Provider value={{ hiddenItems: () => [], readOnly: opts.providerReadOnly }}>
            <Probe />
          </InspectorSectionContext.Provider>
        )
        : <Probe />
    ))
    return { save, saveDebounced, writers, api: () => api! }
  }

  it('forwards both writers while writable', () => {
    const { save, saveDebounced, api } = mountGuarded()
    api().save({ enabled: true })
    api().saveDebounced({ enabled: false })
    expect(save).toHaveBeenCalledExactlyOnceWith({ enabled: true })
    expect(saveDebounced).toHaveBeenCalledExactlyOnceWith({ enabled: false })
    expect(api().readOnly()).toBe(false)
  })

  it('refuses both writers for a read-only inspector', () => {
    const { save, saveDebounced, api } = mountGuarded({ providerReadOnly: () => true })
    api().save({ enabled: true })
    api().saveDebounced({ enabled: true })
    expect(save).not.toHaveBeenCalled()
    expect(saveDebounced).not.toHaveBeenCalled()
    expect(api().readOnly()).toBe(true)
  })

  it('refuses both writers on an extra (prop-only) verdict with no provider', () => {
    const { save, saveDebounced, api } = mountGuarded({ extra: () => true })
    api().save({ enabled: true })
    api().saveDebounced({ enabled: true })
    expect(save).not.toHaveBeenCalled()
    expect(saveDebounced).not.toHaveBeenCalled()
  })

  it('a missing debounced writer is a no-op, not a throw', () => {
    const { save, api } = mountGuarded({ debounced: false })
    expect(() => api().saveDebounced({ enabled: true })).not.toThrow()
    api().save({ enabled: true })
    expect(save).toHaveBeenCalledExactlyOnceWith({ enabled: true })
  })

  it('resolves writers at call time, so a replaced prop writer is never stale', () => {
    const { save, saveDebounced, writers, api } = mountGuarded()
    const replacementSave = vi.fn((_patch: { enabled?: boolean }) => {})
    const replacementDebounced = vi.fn((_patch: { enabled?: boolean }) => {})

    api().save({ enabled: true })
    api().saveDebounced({ enabled: true })
    expect(save).toHaveBeenCalledExactlyOnceWith({ enabled: true })
    expect(saveDebounced).toHaveBeenCalledExactlyOnceWith({ enabled: true })

    // Solid replaced the prop closures after mount: the guarded writers
    // must call the replacements, never the mount-time snapshots.
    writers.updateStreamingAndSave = replacementSave
    writers.updateStreamingDebounced = replacementDebounced
    api().save({ enabled: false })
    api().saveDebounced({ enabled: false })
    expect(replacementSave).toHaveBeenCalledExactlyOnceWith({ enabled: false })
    expect(replacementDebounced).toHaveBeenCalledExactlyOnceWith({ enabled: false })
    expect(save).toHaveBeenCalledTimes(1)
    expect(saveDebounced).toHaveBeenCalledTimes(1)
  })
})

describe('useGuardedWriter', () => {
  function mountWriter(opts: {
    providerReadOnly?: Accessor<boolean>
    extra?: Accessor<boolean>
    writerAccessor?: Accessor<((patch: { enabled?: boolean }, index: number) => void) | undefined>
  } = {}) {
    const write = vi.fn((_patch: { enabled?: boolean }, _index: number) => {})
    let api: ReturnType<typeof useGuardedWriter<[{ enabled?: boolean }, number]>>
    const Probe = () => {
      api = useGuardedWriter(
        opts.writerAccessor ?? (() => write),
        opts.extra,
      )
      return <span>probe</span>
    }
    render(() => (
      opts.providerReadOnly
        ? (
          <InspectorSectionContext.Provider value={{ hiddenItems: () => [], readOnly: opts.providerReadOnly }}>
            <Probe />
          </InspectorSectionContext.Provider>
        )
        : <Probe />
    ))
    return { write, api: () => api! }
  }

  it('forwards every argument while writable', () => {
    const { write, api } = mountWriter()
    api().guarded({ enabled: true }, 3)
    expect(write).toHaveBeenCalledExactlyOnceWith({ enabled: true }, 3)
    expect(api().readOnly()).toBe(false)
  })

  it('refuses the writer for a read-only inspector', () => {
    const { write, api } = mountWriter({ providerReadOnly: () => true })
    api().guarded({ enabled: true }, 3)
    expect(write).not.toHaveBeenCalled()
    expect(api().readOnly()).toBe(true)
  })

  it('refuses the writer on an extra (prop-only) verdict with no provider', () => {
    const { write, api } = mountWriter({ extra: () => true })
    api().guarded({ enabled: true }, 3)
    expect(write).not.toHaveBeenCalled()
  })

  it('an absent writer is a no-op, not a throw', () => {
    const { api } = mountWriter({ writerAccessor: () => undefined })
    expect(() => api().guarded({ enabled: true }, 3)).not.toThrow()
  })

  it('resolves the writer at call time, so a swapped accessor writer is never stale', () => {
    const first = vi.fn((_patch: { enabled?: boolean }, _index: number) => {})
    const second = vi.fn((_patch: { enabled?: boolean }, _index: number) => {})
    const [writer, setWriter] = createSignal<((patch: { enabled?: boolean }, index: number) => void) | undefined>(first)
    const { api } = mountWriter({ writerAccessor: writer })

    api().guarded({ enabled: true }, 1)
    expect(first).toHaveBeenCalledExactlyOnceWith({ enabled: true }, 1)

    // The prop closure was replaced after mount: the guarded writer
    // must call the new one, never the stale mount-time snapshot.
    setWriter(() => second)
    api().guarded({ enabled: false }, 2)
    expect(second).toHaveBeenCalledExactlyOnceWith({ enabled: false }, 2)
    expect(first).toHaveBeenCalledTimes(1)
  })
})
