import { streamToggleNotice } from '../lib/streamToggleNotice'
import { t } from '../lib/i18n'

/**
 * The on-screen answer to a stream toggle made by key (issue #41): what the
 * device confirmed, drawn where the hand is not looking. One component, two
 * places — App's edge on every view, and inside the preview container beside
 * the full-screen hint, wearing that hint's class so each skin seats it the
 * same way (the toggle's own class keeps the two told apart). Always mounted
 * as a status region: a region that appears with its text already in it is
 * not reliably announced, a change in one that is already there is.
 */
export default function StreamToggleNotice(props: { variant?: 'toast' | 'overlay'; hidden?: boolean }) {
  const text = () => {
    const notice = streamToggleNotice()
    if (!notice) return ''
    return t(notice.on ? 'preview.toggleNotice.on' : 'preview.toggleNotice.off', {
      stream: t(`preview.toggleNotice.${notice.lane}`),
    })
  }
  return (
    <div
      class={props.variant === 'overlay' ? 'preview-fullscreen-hint stream-toggle-notice-overlay' : 'stream-toggle-notice'}
      role="status"
      hidden={props.hidden === true || text() === ''}
    >
      {text()}
    </div>
  )
}
