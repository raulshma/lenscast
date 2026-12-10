// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render } from '@solidjs/testing-library'
import { createSignal, type Accessor } from 'solid-js'
import {
  InspectorSectionContext,
  SettingItem,
  useGuardedStreamingSave,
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
    let api: ReturnType<typeof useGuardedStreamingSave<{ enabled?: boolean }>>
    const Probe = () => {
      api = useGuardedStreamingSave(
        opts.debounced === false ? { updateStreamingAndSave: save } : { updateStreamingAndSave: save, updateStreamingDebounced: saveDebounced },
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
    return { save, saveDebounced, api: () => api! }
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
})
