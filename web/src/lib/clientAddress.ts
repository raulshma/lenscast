// A viewer's address on the connected-clients roster (issue #41): the
// device reports the bare address — its HTTP server exposes no remote port —
// and the list shows it beside the client id. `clientHost` also accepts the
// RTSP roster's `host:port` shape, should a lane ever send one.

/**
 * The host of an address, without a port where one rides along. The port is
 * the browser's ephemeral one — two tabs of one device differ by it and
 * nobody looks for it. An IPv6 address keeps its own colons; in its
 * bracketed form the port goes the same way.
 */
export function clientHost(address: string): string {
  const bracketed = /^\[(.*)\](?::\d*)?$/.exec(address)
  if (bracketed) return bracketed[1]
  const colon = address.indexOf(':')
  return colon !== -1 && colon === address.lastIndexOf(':') ? address.slice(0, colon) : address
}

/** One roster entry's text: the client id, then the host it connected from where the device reports one. */
export function clientLabel(id: string, address: string | undefined): string {
  return address ? `${id} · ${clientHost(address)}` : id
}
