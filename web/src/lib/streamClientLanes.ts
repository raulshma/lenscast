import type { StreamClients } from '../types'

// Which lanes the roster shows, and in what order — the one place the two
// surfaces (the classic ClientsCard and the next ClientsPanel) read the
// roster's lanes from, so a lane added to the wire is added here once.

/** One lane's badge: its protocol name, its count, and whether the firmware reported it. */
export interface ClientLane {
  label: string
  count: number
  /** False on older firmware, which omits the lane — its badge then withholds itself. */
  present: boolean
}

function lane(label: string, count: number | undefined): ClientLane {
  return { label, count: count ?? 0, present: count !== undefined }
}

/**
 * The lanes the device serves viewers on: HTTP and RTSP are always
 * reported, the rest (issue #38) are additive and absent on older firmware.
 * The HTTP preview lane merges the MJPEG (`mjpeg_N`) and muxed-TS (`ts_N`)
 * viewers: each pump enforces its own viewer cap (StreamDefaults'
 * MAX_HTTP_CLIENTS per pump, so the merged count can reach twice maxHttp)
 * and the wire reports only their merged count, so no badge may call it
 * MJPEG alone (the per-viewer rows below still name each id).
 */
export function clientLanes(clients: StreamClients): { preview: ClientLane[]; protocol: ClientLane[] } {
  return {
    preview: [
      lane('HTTP', clients.httpCount),
      lane('H264', clients.h264Count),
      lane('HLS', clients.hlsCount),
      lane('WHEP', clients.whepCount),
    ],
    protocol: [
      lane('RTSP', clients.rtspCount),
      lane('WHIP', clients.whipCount),
      lane('RTMP', clients.rtmpCount),
      lane('SRT', clients.srtCount),
    ],
  }
}

/** Every preview lane's viewers, absent lanes counting as 0. */
export function previewViewerTotal(clients: StreamClients): number {
  return clientLanes(clients).preview.reduce((total, entry) => total + entry.count, 0)
}
