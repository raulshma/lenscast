// @vitest-environment jsdom
import { afterEach, describe, expect, it } from 'vitest'
import { cleanup, render } from '@solidjs/testing-library'
import { createSignal } from 'solid-js'
import { InspectorSectionContext, SettingItem } from './SettingItem'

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
