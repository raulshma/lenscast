# Remote Access

LensCast serves everything from the phone itself: the dashboard, the streams,
and the API all live on the device. There is no cloud component, so viewing the
camera from outside your LAN means building an encrypted path to it. The
options below are ordered by recommendation.

## Endpoints and defaults

Defaults from `core/StreamDefaults.kt`. The web and RTSP ports are configurable
in the app (valid range 1024–65535). The dashboard's WebSockets (WebCodecs
video, talkback) ride the web port itself as same-origin `/ws/*` paths — one
port serves HTTP and WebSocket alike.

| Surface | Default port | HTTP mode | HTTPS mode |
|---|---|---|---|
| Dashboard (web root) | 8080 | `http://PHONE_IP:8080/` | `https://PHONE_IP:8080/` |
| M-JPEG stream | 8080 | `http://PHONE_IP:8080/stream` | `https://PHONE_IP:8080/stream` |
| Snapshot (JPEG frame) | 8080 | `http://PHONE_IP:8080/snapshot` | `https://PHONE_IP:8080/snapshot` |
| HLS playlist | 8080 | `http://PHONE_IP:8080/hls/playlist.m3u8` | `https://PHONE_IP:8080/hls/playlist.m3u8` |
| WebRTC viewer (WHEP SDP endpoint) | 8080 | `POST http://PHONE_IP:8080/whep` | `https://PHONE_IP:8080/whep` |
| WebSocket video / talkback | 8080 | `ws://PHONE_IP:8080/ws/video`, `/ws/talkback` | `wss://PHONE_IP:8080/ws/video`, `/ws/talkback` |
| RTSP (H.264/H.265 + AAC) | 8554 | `rtsp://PHONE_IP:8554/stream` | `rtsps://PHONE_IP:8554/stream` (TLS follows HTTPS mode) |
| RTSP sub-stream (low-res detect role) | 8554 | `rtsp://PHONE_IP:8554/sub` | `rtsps://PHONE_IP:8554/sub` |

Two toggles change how these URLs behave:

- **HTTPS** (`httpsEnabled`, off by default): the web server — its
  WebSocket routes included — and the RTSP listener all switch to TLS with a
  persistent self-signed
  certificate. The RTSP port stays 8554 — a TLS-enabled listener answers
  `rtsps://` on it, so clients switch their scheme (and the plain-
  and TLS-listener never run at the same time). The listener binds the
  dual-stack `::` address, so IPv4 and IPv6 clients reach both `rtsp://` and
  `rtsps://` URLs. The certificate's SHA-256 fingerprint is shown on the
  in-app Connect sheet for one-tap verification. Open dashboard tabs follow
  the toggle: the server announces the new scheme over the status stream just
  before restarting, and the page reloads onto it (accept the self-signed
  warning once per browser when first moving to HTTPS).
- **Stream auth** (off by default): when enabled, `/api/*`, `/stream`,
  `/audio`, `/snapshot`, `/hls/*`, and `/ws/*` require a session obtained by
  logging in
  on the dashboard. Passwords are stored PBKDF2-hashed and failed logins are
  rate-limited. The media routes (`/stream`, `/audio`, `/snapshot`, `/hls/*`)
  additionally accept HTTP Basic against the same credentials and answer
  unauthenticated requests with a `WWW-Authenticate: Basic` challenge, so
  camera clients (ffmpeg, Agent DVR, tinyCam) authenticate with URL
  credentials. The RTSP server advertises Basic by default using the same
  credentials (Digest is also accepted; turn RTSP Basic Auth Compatibility
  off to advertise Digest instead). For scripted clients that cannot hold
  a cookie (curl one-liners, Home Assistant's `still_image_url`), the settings
  can enable an API token: send it as `Authorization: Bearer <token>` or
  `X-Api-Token: <token>` and it authorizes GET and HEAD requests to the
  protected routes except `/api/auth/*` and the browser push subscription
  list, plus POSTs on an explicit allow-list (stream, web-stream, and RTSP
  start/stop, `/api/capture`, recording start/stop, the siren, the torch, and
  UnifiedPush receiver pairing (`/api/push/unifiedpush` and
  `/api/push/unifiedpush/remove` — see [UnifiedPush alerts](unifiedpush.md));
  the full list is in [NVR integration](nvr-integration.md)).
  It never authorizes the auth/session routes, and never the WebSocket
  paths — those stay cookie-session-only. Token requests skip the
  cookie path's CSRF origin check: they are header-authenticated, so there
  is nothing for a cross-site page to forge. While the token setting is off,
  token headers are ignored: protected routes behave exactly as if the header
  were absent.

On the LAN, the stream is also discoverable via mDNS/NSD.

## 1. Tailscale (recommended)

A tailnet gives you WireGuard connectivity with zero router changes, and the
phone serving the stream needs no Tailscale-specific setup.

1. Install Tailscale on the phone running LensCast and on every viewing device;
   sign both into the same tailnet.
2. Find the phone's tailnet IP (100.x.y.z) in the Tailscale admin console or
   with `tailscale ip` on the phone.
3. Open the dashboard at `https://100.x.y.z:8080/` (or plain `http://` if you
   run without the HTTPS toggle).

Certificate verification still works as designed: the self-signed certificate
shows its SHA-256 fingerprint on the Connect sheet — compare it once, then
accept the browser's one-tap exception.

MagicDNS caveat: the certificate carries SAN entries for the phone's LAN IPs
plus the fixed DNS name `lenscast.local` only. Your tailnet hostname (e.g.
`phone.your-tailnet.ts.net`) is not in the certificate today, so browsers show
a name-mismatch warning on top of the self-signed warning. Use the tailnet
IP-based URLs, or accept the exception after verifying the fingerprint.
`lenscast.local` does not route across the tailnet, and LensCast does not
advertise the name itself — the certificate merely keeps carrying its SAN, so
a network that maps the name (a router DNS override, Avahi, a hosts entry)
gets a bookmark that also validates. On a plain LAN without such a mapping,
bookmark the phone's IP URL from the Connect sheet instead.

## 2. WireGuard (self-hosted)

Run a WireGuard server inside your LAN (a router, a NAS, or any always-on
box), and route remote viewers through it to the phone's LAN IP. Only the
WireGuard UDP port is exposed to the internet — the phone's HTTP/RTSP ports
never leave the LAN.

Server (`/etc/wireguard/wg0.conf` on a box inside the LAN):

```ini
[Interface]
Address = 10.0.0.1/24
ListenPort = 51820
PrivateKey = <server-private-key>

[Peer]                      # remote viewer
PublicKey = <viewer-public-key>
AllowedIPs = 10.0.0.2/32
```

Viewer device:

```ini
[Interface]
Address = 10.0.0.2/24
PrivateKey = <viewer-private-key>

[Peer]
PublicKey = <server-public-key>
Endpoint = your-home-address.example.org:51820
# include the LAN subnet the phone sits on so PHONE_LAN_IP routes in-tunnel
AllowedIPs = 10.0.0.0/24, 192.168.1.0/24
PersistentKeepalive = 25
```

Then open `http://PHONE_LAN_IP:8080/` as usual. Forward only UDP 51820 on the
router; do not forward 8080 or 8554.

## 3. Reverse proxy (advanced)

One forwarded port is enough for everything the dashboard needs: the pages,
the streams, and the WebSockets (`/ws/video`, `/ws/talkback`) all share the
web port as same-origin URLs, so a proxy at `https://example.org/` terminates
TLS with a public certificate and forwards to the phone over a trusted path
(your LAN, or a Tailscale/WireGuard tunnel — don't carry the plain-HTTP hop
across the open internet).

The one requirement is **WebSocket upgrade passthrough** — without it the
dashboard silently loses the WebCodecs video rung and push-to-talk (it falls
back to M-JPEG/HLS and the one-shot uplink). nginx, for example:

```nginx
location / {
    proxy_pass http://PHONE_IP:8080;
    proxy_http_version 1.1;
    proxy_set_header Upgrade $http_upgrade;
    proxy_set_header Connection "upgrade";
    # Forward the real client address (see below).
    proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
    proxy_set_header X-Real-IP $remote_addr;
    # SSE status/detection events stream continuously; don't buffer them.
    proxy_buffering off;
    proxy_read_timeout 1h;
}
```

Stream auth keeps working unchanged — the session cookie rides the proxied
origin, and the `/ws/*` handshake accepts it exactly as on the LAN.

**Showing the real client address.** Behind a proxy, Lenscast's socket peer
is the proxy itself, so Active Sessions, the Audit Log and Connected Clients
would all show the proxy's address for every device. Enable **Access &
Sessions → Trust forwarded client IP** in the dashboard to let the proxy's
`X-Forwarded-For` / `X-Real-IP` headers name the caller instead (the nginx
example above sets them; a NAS reverse proxy forwards them too). With
`$proxy_add_x_forwarded_for` the proxy appends the address it actually
received the connection from as the last entry, which is the one Lenscast
trusts. Leave the switch **off** whenever browsers can also reach Lenscast
directly — a direct client could then fake those headers, and the recorded
address (also the login rate-limit key) would no longer be trustworthy.

## 4. Port forwarding — NOT recommended

Forwarding the web or RTSP port publishes the phone's server stack — a
NanoHTTPD-based HTTP server plus a custom RTSP implementation — directly to
the open internet. Authentication is optional and off by default, so a default
setup would serve the camera to anyone who finds the port. When auth is
enabled, logins are PBKDF2-hashed and rate-limited, but the HTTP stack itself
was not built to face internet-scale hostile traffic: any future parsing bug
becomes a remotely reachable one.

If you insist despite this:

- **Require auth** — enable stream auth before anything else.
- **Keep HTTPS on** so credentials and streams are not plaintext on the wire.
- Use a strong, unique password.
- Restrict the forwarded port's source IPs at the router if your router
  supports it.

The Tailscale and WireGuard options above achieve the same reachability
without this exposure.

## WebRTC viewing (WHEP)

Browsers can watch the live camera sub-second over WebRTC: the dashboard's
player ladder tries **WHEP** (WebRTC-HTTP Egress Protocol, the viewing twin of
the WHIP *publish* protocol) first whenever the browser offers
`RTCPeerConnection`, falling back to the WebCodecs-over-WebSocket, M-JPEG, and
HLS paths as before.

- **URL / handshake** — `POST /whep` on the web port with an
  `application/sdp` offer body; the answer SDP comes back as `201 Created`
  (`application/sdp`) with the session resource in `Location: /whep/{id}`.
  `DELETE /whep/{id}` tears the session down (and the device reaps sessions
  that never connect or die silently, so a closed tab cannot hold an encoder
  slot). Any WebRTC player that speaks WHEP works; the dashboard's own client
  is `web/src/lib/whepClient.ts`.
- **Auth** — the endpoint is protected exactly like `/stream`: a dashboard
  session cookie, or the API token as `Authorization: Bearer <token>`
  (media egress rides the token's *read* verdict, so curl viewers need no
  session cookie):

  ```sh
  curl -X POST https://PHONE_IP:8080/whep \
       -H "Authorization: Bearer YOUR_TOKEN" \
       -H "Content-Type: application/sdp" \
       --data-binary @offer.sdp
  ```

- **Latency** — sub-second glass-to-glass, the same class as the WebCodecs
  WebSocket rung, with standard-player A/V sync and browser-native decoding.
- **Media** — video is always sent; audio (16 kHz mono Opus) rides along only
  while the device's microphone is free — the same arbitration as the WHIP
  push (a live recording or talkback claims it, and the session runs
  video-only).
- **Limits** — the wire codec is whatever libwebrtc negotiates per viewer
  (VP8 or H.264, device-dependent; H.265 is *not* offered over WHEP), each
  viewer gets its own encoder, independent of the RTSP codec setting, at
  most `WHEP_MAX_VIEWERS` (4) concurrent viewers, one-shot ICE with no
  trickle, and **no TURN server** — like the WHIP push, only the WHIP STUN
  setting is honored, so both ends must be routable to each other (LAN or a
  VPN such as Tailscale/WireGuard; WHEP does not magically cross NATs or the
  open internet).

## What does not work today

- There is no built-in cloud relay — LensCast has no hosted service; traffic
  never leaves your network unless you add a tunnel yourself.
- There is no TURN server support — WebRTC works where the peers are directly
  routable: WHEP viewing (above) and WHIP push are LAN/VPN surfaces, not
  internet-crossover relays.

---

See also [NVR integration](nvr-integration.md) for Home Assistant, VLC/ffmpeg,
Frigate, and webhook recipes.
