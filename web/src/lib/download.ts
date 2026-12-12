// Programmatic-download ladder — the single home for every blob/URL
// anchor-triggered download (the push.ts/share.ts pattern: browser
// primitives resolved lazily at call time, injectable for tests).
//
// Revoke policy (ONE policy for every blob URL these helpers create):
// the object URL is revoked DEFERRED — `setTimeout(fn, 0)` after the
// anchor's click() returns. Revoking synchronously right after click()
// can cancel the download in some browsers before it starts; holding
// the URL for seconds (the old StreamPreview 10 s) just keeps it alive
// for no benefit once the browser has taken its reference. A 0 ms
// deferral is the safe common policy. Non-blob URLs handed to
// downloadUrl are caller-owned (server routes), so nothing is revoked.
//
// The anchor is appended to <body> before clicking (Firefox ignores
// clicks on detached anchors), clicked, and removed synchronously.

/** Primitive seams for the blob helpers; production defaults use the globals. */
export interface DownloadDeps {
  createObjectURL?: (blob: Blob) => string
  revokeObjectURL?: (url: string) => void
  /** Schedules the deferred revoke. Default: `setTimeout(fn, 0)`. */
  defer?: (fn: () => void) => void
}

function clickAnchor(href: string, download: string): void {
  const a = document.createElement('a')
  a.href = href
  a.download = download
  document.body.appendChild(a)
  try {
    a.click()
  } finally {
    document.body.removeChild(a)
  }
}

/**
 * Download a Blob under `fileName` via a temporary object URL + anchor
 * click; the object URL is revoked deferred (see the module policy).
 */
export function downloadBlob(blob: Blob, fileName: string, deps: DownloadDeps = {}): void {
  const createObjectURL = deps.createObjectURL ?? ((b: Blob) => URL.createObjectURL(b))
  const revokeObjectURL = deps.revokeObjectURL ?? ((u: string) => URL.revokeObjectURL(u))
  const defer = deps.defer ?? ((fn: () => void) => { setTimeout(fn, 0) })
  const url = createObjectURL(blob)
  clickAnchor(url, fileName)
  defer(() => revokeObjectURL(url))
}

/**
 * Download `data` as pretty-printed JSON (`application/json`, 2-space
 * indent — the settings-export / inspector-layout envelope shape).
 */
export function downloadJson(data: unknown, fileName: string, deps: DownloadDeps = {}): void {
  downloadBlob(new Blob([JSON.stringify(data, null, 2)], { type: 'application/json' }), fileName, deps)
}

/**
 * Download `text` as a CSV file (the audit trail, issue #41). The byte-order
 * mark goes first on purpose: a spreadsheet handed plain UTF-8 reads the
 * bytes in the system's legacy code page, and every non-ASCII name in the
 * file turns to mojibake; with the mark it reads UTF-8.
 */
export function downloadCsv(text: string, fileName: string, deps: DownloadDeps = {}): void {
  downloadBlob(new Blob(['\ufeff', text], { type: 'text/csv;charset=utf-8' }), fileName, deps)
}

/**
 * Download a (non-blob) URL — a server route or media URL — via a
 * temporary anchor click. No object URL is created, so nothing is
 * revoked. `fileName` defaults to the browser's own naming (the route's
 * Content-Disposition / URL tail). Safe to call in a loop (the gallery
 * batch download): each item gets its own appended/clicked/removed
 * anchor in turn.
 */
export function downloadUrl(url: string, fileName = ''): void {
  clickAnchor(url, fileName)
}

/**
 * The high-resolution snapshot route — the one spelling, shared by the Snap
 * link and the S shortcut. `save` asks the device to keep the capture in its
 * gallery: an operator's write, so a viewer session's deck passes false and
 * only downloads.
 */
export function snapshotUrl(save: boolean): string {
  return save ? '/snapshot?highres=1&save=1' : '/snapshot?highres=1'
}
