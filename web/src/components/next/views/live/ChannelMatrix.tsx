import { createMemo, For, Show } from 'solid-js'
import type { NextState } from '../../NextState'
import { t } from '../../../../lib/i18n'
import { Led, Panel } from '../../ui'
import { SettingItem } from '../../ui/SettingItem'
import { channelStates, type ChannelState } from '../../lib/telemetry'
import { ChannelRow } from '../system/cards/fields'

/**
 * The channel rack: one row per output (WEB / RTSP / RTMP / WHIP) with
 * its LED, state code and start/stop verb. This is the first surface in
 * the next UI that exposes RTMP/WHIP control outside the System rack.
 * Status codes are console vocabulary (ON AIR / SYNC / FAULT / RDY) and
 * stay untranslated, like the channel codes themselves — the start/stop
 * buttons are ordinary verbs and ride the i18n catalogs.
 *
 * The row itself is the shared `ChannelRow` field (status-only in a custom
 * section); the start/stop verb injected here is this panel's extra.
 */
export default function ChannelMatrix(props: { state: NextState }) {
  const state = props.state

  const canToggle = (c: ChannelState): boolean => c.enabled && !state.isViewer()

  const toggle = (c: ChannelState) => {
    if (state.streamActionLoading() || !canToggle(c)) return
    if (c.code === 'WEB') {
      if (c.active) state.handleStopWebStream()
      else state.handleStartWebStream()
    } else if (c.code === 'RTSP') {
      if (c.active) state.handleStopRtspStream()
      else state.handleStartRtspStream()
    } else if (c.code === 'RTMP') {
      if (c.active) state.handleStopRtmp()
      else state.handleStartRtmp()
    } else if (c.code === 'WHIP') {
      if (c.active) state.handleStopWhip()
      else state.handleStartWhip()
    }
  }

  const channels = createMemo(() => channelStates(state.status()))
  const channelCodes = createMemo(() => channels().map((c) => c.code))

  return (
    <Panel title={t('next.channels')} badge={<Led tone={state.streamActionLoading() ? 'warn' : 'off'} />}>
      <SettingItem id="channels.status">
        <For each={channelCodes()}>
          {(code) => {
            let cached: ChannelState | undefined
            const channel = () => {
              const found = channels().find((entry) => entry.code === code)
              if (found) cached = found
              return found ?? cached!
            }
            return (
              <ChannelRow
                channel={channel}
                action={(ch) => (
                  <Show when={canToggle(ch())}>
                    <button
                      type="button"
                      class="nx-channel-btn"
                      classList={{ 'nx-channel-btn-stop': ch().active }}
                      disabled={state.streamActionLoading()}
                      onClick={() => toggle(ch())}
                    >
                      {ch().active ? t('common.stop') : t('common.start')}
                    </button>
                  </Show>
                )}
              />
            )
          }}
        </For>
      </SettingItem>
    </Panel>
  )
}
