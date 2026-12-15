package com.raulshma.lenscast.streaming.srt

/**
 * The SRT wire-format core: packet headers, the caller handshake
 * (induction + conclusion), and the control packets the publisher side
 * exchanges (keepalive, shutdown) or receives (full ACK, NAK). Pure over
 * byte arrays, big-endian throughout, per the SRT specification
 * (draft-sharabayko-srt / RFC draft form); every build/parse pair is pinned
 * by JVM tests including known-good recorded byte patterns and fuzz.
 *
 * Layouts implemented here, byte-checked against libsrt's own headers
 * (`packet.h`/`handshake.h`, the implementation every ffmpeg/GStreamer/
 * OBS-style listener runs — an interop failure here once shipped silently
 * because builder and parser agreed on a wrong layout while no real
 * listener could parse either):
 *  - every packet opens with a 16-byte header of four words: word 0 selects
 *    control (bit 31) vs data (0) and carries the control type (bits 30–16)
 *    + control flags (bits 15–0) or the 31-bit data sequence number; word 1
 *    is the data msgno flags or 0 on control packets; word 2 is the µs
 *    timestamp; word 3 is the destination socket id — 0 on handshake
 *    requests (induction and conclusion alike: libsrt's caller sends both
 *    with id 0, and a nonzero id routes the packet away from handshake
 *    processing), the peer's socket id on established-session packets.
 *  - the handshake body is the 48-byte CHandShake structure: version, the
 *    type/flags word, initial sequence number, MTU, flow window, request
 *    type (1 = induction, −1 = conclusion — libsrt's `UDTRequestType`
 *    `URQ_INDUCTION`/`URQ_CONCLUSION`), socket id, syn cookie, 16-byte peer
 *    address. SRT extension blocks (HSREQ/HSRESP) trail the body.
 *  - MPEG-TS rides data packets whose payload is a multiple of 188 bytes,
 *    conventionally 7 TS packets (1316) per UDP datagram; each datagram is
 *    a solo-message packet (boundary bits `11`).
 */
object SrtPacket {

    // ── header words ──

    const val FLAG_CONTROL = 0x8000
    const val FLAG_DATA = 0x0000

    /** SRT control packet types. */
    const val TYPE_HANDSHAKE = 0
    const val TYPE_KEEPALIVE = 1
    const val TYPE_ACK = 2
    const val TYPE_NAK = 3
    const val TYPE_SHUTDOWN = 5

    const val HEADER_BYTES = 16

    /**
     * Handshake request types — libsrt's `UDTRequestType` values verbatim
     * (`URQ_INDUCTION = 1`, `URQ_CONCLUSION = -1`): a conclusion typed 2 is
     * silently dropped by every libsrt listener.
     */
    const val HS_INDUCTION = 1
    const val HS_CONCLUSION = -1

    /** The serialized handshake body's size (`CHandShake::m_iContentSize`). */
    const val HANDSHAKE_BODY_BYTES = 48

    /** SRT handshake extension block types. */
    const val EXT_HSREQ = 1
    const val EXT_HSRESP = 2

    /**
     * The HSREQ extension flag in the handshake type/flags word's low 16
     * bits (`HS_EXT_HSREQ = BIT(0)` in libsrt's `handshake.h`): set on the
     * conclusion to announce the trailing HSREQ block. (The draft-era
     * `0x8000` bit belongs to a superseded extension-field reading no
     * libsrt release checks.)
     */
    const val HS_EXT_HSREQ = 0x0001

    /**
     * The v4 induction's type/flags word: the UDT socket type `UDT_DGRAM`
     * (the only value a v4 induction carries there) — *not* an extension
     * flag; v5 conclusions switch the same word to extension flags.
     */
    const val HS_UDT_DGRAM = 2

    /** The SRT magic the induction response's Extension Field must carry (version-5 peers). */
    const val HS_MAGIC = 0x4A17

    /** Handshake Version field values: the caller induces at UDT 4, both conclude at SRT 5. */
    const val HS_VERSION_UDT = 4
    const val HS_VERSION_SRT = 5

    /** The SRT library version carried in the HSREQ block (1.4.3, major*0x10000 + minor*0x100 + patch). */
    const val SRT_VERSION = 0x010403

    /**
     * The SRT config flags this publisher advertises (libsrt `SRT_OPT_*`
     * bits): TSBPDSND + TSBPDRCV (valid µs timestamps both ways, both
     * latencies carried in HSREQ) and CRYPT (legacy capability bit — we
     * understand the data packet's KK field; the stream itself is
     * unencrypted, kk = 0). The API-mode bit ([SRT_FLAG_STREAM]) is *not*
     * part of the base set: libsrt hard-rejects API-mismatched peers
     * (`SRT_REJ_MESSAGEAPI`), ingest listeners run both modes (ffmpeg
     * and GStreamer defaults are message mode — each MPEG-TS datagram is
     * one SRT message, which is exactly how the muxer frames them), and
     * the publisher declares MESSAGE first, flipping to STREAM only when
     * a listener rejects with MESSAGEAPI (see `SrtPublisher`).
     */
    const val SRT_FLAG_TSBPDSND = 0x00000001
    const val SRT_FLAG_TSBPDRCV = 0x00000002
    const val SRT_FLAG_CRYPT = 0x00000004
    const val SRT_FLAG_STREAM = 0x00000040
    const val SRT_ADVERTISED_FLAGS =
        SRT_FLAG_TSBPDSND or SRT_FLAG_TSBPDRCV or SRT_FLAG_CRYPT

    /** Request-type floor for listener rejections (`URQ_FAILURE_TYPES`): the low bits carry the reason. */
    const val HS_FAILURE_TYPES = 1000

    /** The reject reason for an API-mode mismatch (`SRT_REJ_MESSAGEAPI`). */
    const val REJECT_MESSAGEAPI = 12

    /** The stream-id extension block type (`SRT_CMD_SID`). */
    const val EXT_STREAMID = 5

    /** libsrt's `CSrtConfig::MAX_SID_LENGTH`: longer stream ids are protocol errors. */
    const val MAX_STREAM_ID_BYTES = 512

    /** The latency advertised in HSREQ/HSRESP, in milliseconds (both delay halves). */
    const val LATENCY_MS = 120

    /** The datagram payload size the muxer aligns to (7 MPEG-TS packets). */
    const val DATA_PAYLOAD_BYTES = 7 * 188

    /** A data packet: header + payload, capped at the 1500-byte MTU the handshake declares. */
    const val MAX_DATAGRAM_BYTES = HEADER_BYTES + DATA_PAYLOAD_BYTES

    // ── builders ──

    /**
     * The caller's induction request, as libsrt's caller sends it: Version 4
     * (listeners answer SRT only to a v4 induction), type word
     * [HS_UDT_DGRAM], dst socket id 0, zero cookie. Randomness (ISN, socket
     * id) arrives from the caller so tests can pin the bytes.
     */
    fun inductionRequest(
        timestampUs: Long,
        socketId: Int,
        initialSequence: Int,
    ): ByteArray =
        handshakePacket(
            timestampUs = timestampUs,
            dstSocketId = 0,
            version = HS_VERSION_UDT,
            extensionField = HS_UDT_DGRAM,
            initialSequence = initialSequence,
            handshakeType = HS_INDUCTION,
            socketId = socketId,
            cookie = 0,
            extensions = emptyList(),
        )

    /**
     * The caller's conclusion request: Version 5, the listener's cookie,
     * the HSREQ extension block announcing this side's version/flags/
     * latency, and — when the URL carries one — the stream-id extension
     * block (servers route/filter on it; libsrt callers always send it).
     *
     * The header id word stays 0 on handshake *requests* (libsrt's caller
     * does the same: the mux routes handshake requests by destination
     * address, and a nonzero id here is read as "for an established
     * socket" and dropped). The peer's socket id travels in the response
     * header and the handshake body, not in our request header.
     */
    fun conclusionRequest(
        timestampUs: Long,
        socketId: Int,
        cookie: Int,
        initialSequence: Int,
        streamId: String? = null,
        streamMode: Boolean = false,
    ): ByteArray =
        handshakePacket(
            timestampUs = timestampUs,
            dstSocketId = 0,
            version = HS_VERSION_SRT,
            extensionField = HS_EXT_HSREQ,
            initialSequence = initialSequence,
            handshakeType = HS_CONCLUSION,
            socketId = socketId,
            cookie = cookie,
            extensions = listOf(hsReqBlock(streamMode)) + listOfNotNull(streamId?.let { streamIdBlock(it) }),
        )

    /**
     * The stream-id extension block: type 5, the id's bytes zero-padded to
     * a 4-byte multiple with each 4-byte chunk byte-reversed — libsrt
     * copies the string through `uint32_t` words in host order and sends
     * network order, so receivers un-swap per word (`ItoHLA`); a verbatim
     * copy would arrive scrambled on every real listener.
     */
    private fun streamIdBlock(streamId: String): ByteArray {
        val raw = streamId.toByteArray(Charsets.UTF_8)
        require(raw.isNotEmpty() && raw.size <= MAX_STREAM_ID_BYTES) {
            "SRT stream id must be 1..$MAX_STREAM_ID_BYTES bytes (got ${raw.size})"
        }
        val words = (raw.size + 3) / 4
        val block = ByteArray(4 + words * 4)
        putU16(block, 0, EXT_STREAMID)
        putU16(block, 2, words)
        for (word in 0 until words) {
            for (i in 0 until 4) {
                val src = word * 4 + (3 - i)
                block[4 + word * 4 + i] = if (src < raw.size) raw[src] else 0
            }
        }
        return block
    }

    /**
     * The HSREQ extension block: type 1, four 32-bit words — SRT version,
     * config flags, then the receiver and sender TSBPD delays as two u16s in
     * milliseconds (both halves the same value).
     */
    private fun hsReqBlock(streamMode: Boolean): ByteArray {
        val block = ByteArray(20)
        putU16(block, 0, EXT_HSREQ)
        putU16(block, 2, 4) // four 32-bit words follow
        putU32(block, 4, SRT_VERSION)
        putU32(block, 8, if (streamMode) SRT_ADVERTISED_FLAGS or SRT_FLAG_STREAM else SRT_ADVERTISED_FLAGS)
        putU16(block, 12, LATENCY_MS)
        putU16(block, 14, LATENCY_MS)
        return block
    }

    private fun handshakePacket(
        timestampUs: Long,
        dstSocketId: Int,
        version: Int,
        extensionField: Int,
        initialSequence: Int,
        handshakeType: Int,
        socketId: Int,
        cookie: Int,
        extensions: List<ByteArray>,
    ): ByteArray {
        val body = ByteArray(HANDSHAKE_BODY_BYTES)
        putU32(body, 0, version)
        putU16(body, 4, 0) // encryption field: no encryption
        putU16(body, 6, extensionField)
        putU32(body, 8, initialSequence)
        putU32(body, 12, 1500) // MTU
        putU32(body, 16, 8192) // max flow window size
        putU32(body, 20, handshakeType)
        putU32(body, 24, socketId)
        putU32(body, 28, cookie)
        // Peer IP: 16 zero bytes (unspecified) — listeners bind by address,
        // not by what the caller guesses.
        val payload = body + extensions.fold(ByteArray(0)) { acc, block -> acc + block }
        return controlPacket(TYPE_HANDSHAKE, 0, 0, timestampUs, dstSocketId, payload)
    }

    /** A 16-byte keepalive control packet (header only); [dstSocketId] is the peer's socket id. */
    fun keepalive(timestampUs: Long, dstSocketId: Int): ByteArray =
        controlPacket(TYPE_KEEPALIVE, 0, 0, timestampUs, dstSocketId, ByteArray(0))

    /** A 16-byte shutdown control packet — the clean-close notice on stop. */
    fun shutdown(timestampUs: Long, dstSocketId: Int): ByteArray =
        controlPacket(TYPE_SHUTDOWN, 0, 0, timestampUs, dstSocketId, ByteArray(0))

    /**
     * One data packet header + payload: MPEG-TS bytes as a single, ordered,
     * unencrypted message. Sequence numbers are u31 and wrap naturally;
     * [dstSocketId] is the destination (peer's) socket id — the header id
     * word names the destination on every packet, handshake requests
     * excepted (id 0 there).
     */
    fun dataPacket(
        sequence: Int,
        messageNumber: Int,
        timestampUs: Long,
        dstSocketId: Int,
        payload: ByteArray,
    ): ByteArray {
        require(payload.size in 1..DATA_PAYLOAD_BYTES) {
            "SRT data payload must be 1..$DATA_PAYLOAD_BYTES bytes (got ${payload.size})"
        }
        val out = ByteArray(HEADER_BYTES + payload.size)
        putU32(out, 0, sequence and 0x7FFFFFFF)
        // FF=11 (solo message: this datagram is the whole message), O=1
        // (ordered), kk=00 (unencrypted), R=0 (not a rexmit), msgno top bits.
        // FF=10 (first-of-message) would leave every message unterminated at
        // the listener — libsrt delivers only on LAST/SOLO.
        out[4] = (0b11 shl 6 or (1 shl 5) or (messageNumber shr 24 and 0b11)).toByte()
        putU24(out, 5, messageNumber)
        putU32(out, 8, timestampUs.toInt())
        putU32(out, 12, dstSocketId)
        payload.copyInto(out, HEADER_BYTES)
        return out
    }

    /**
     * The generic 16-byte control header + payload frame. [dstSocketId]
     * fills the header's destination-id word (offset 12): 0 on handshake
     * requests, the peer's socket id everywhere else — libsrt's mux routes
     * packets to sockets by this word.
     */
    fun controlPacket(
        type: Int,
        subtype: Int,
        typeSpecific: Int,
        timestampUs: Long,
        dstSocketId: Int,
        payload: ByteArray,
    ): ByteArray {
        val out = ByteArray(HEADER_BYTES + payload.size)
        putU16(out, 0, FLAG_CONTROL or (type and 0x7FFF))
        putU16(out, 2, subtype)
        putU32(out, 4, typeSpecific)
        putU32(out, 8, timestampUs.toInt())
        putU32(out, 12, dstSocketId)
        payload.copyInto(out, HEADER_BYTES)
        return out
    }

    // ── parsers ──

    /**
     * The inbound packet classification: [Incoming.Control] (handshake
     * responses, ACKs, NAKs, keepalives) or [Incoming.Data] (ignored by a
     * publisher, parsed defensively so a malformed frame never wedges the
     * read loop); null when the bytes are too short to even carry the
     * header.
     */
    sealed interface Incoming {
        data class Control(
            val type: Int,
            val subtype: Int,
            val typeSpecific: Int,
            val timestampUs: Long,
            /** The header's destination socket id word (offset 12). */
            val dstSocketId: Int,
            val payload: ByteArray,
        ) : Incoming

        data class Data(val sequence: Int, val timestampUs: Long) : Incoming
    }

    fun parseIncoming(bytes: ByteArray, length: Int = bytes.size): Incoming? {
        if (length < HEADER_BYTES) return null
        val first = u16(bytes, 0)
        val timestamp = u32(bytes, 8).toLong() and 0xFFFFFFFFL
        val dst = u32(bytes, 12)
        return if (first and 0x8000 != 0) {
            Incoming.Control(
                type = first and 0x7FFF,
                subtype = u16(bytes, 2),
                typeSpecific = u32(bytes, 4),
                timestampUs = timestamp,
                dstSocketId = dst,
                payload = bytes.copyOfRange(HEADER_BYTES, length),
            )
        } else {
            Incoming.Data(sequence = u32(bytes, 0) and 0x7FFFFFFF, timestampUs = timestamp)
        }
    }

    /**
     * The induction response's answer, parsed: the listener's cookie (the
     * conclusion must echo it) and socket id (every later packet's
     * destination). Null when this is not a version-4 handshake with an
     * induction/conclusion shape we can use.
     */
    /**
     * The handshake struct's fields this publisher consumes, parsed
     * tolerantly across the two versions it must handle: the induction
     * response arrives at Version 5 (with the [HS_MAGIC] in the Extension
     * Field) while a legacy peer may answer at Version 4 — the cookie and
     * socket id parse the same either way. Null for anything else.
     */
    fun handshakeFrom(payload: ByteArray): Handshake? {
        if (payload.size < HANDSHAKE_BODY_BYTES) return null
        val version = u32(payload, 0)
        if (version != HS_VERSION_UDT && version != HS_VERSION_SRT) return null
        return Handshake(
            version = version,
            extensionField = u16(payload, 6),
            initialSequence = u32(payload, 8),
            handshakeType = u32(payload, 20),
            socketId = u32(payload, 24),
            cookie = u32(payload, 28),
        )
    }

    /** The parsed 52-byte handshake struct's fields this publisher consumes. */
    data class Handshake(
        val version: Int,
        val extensionField: Int,
        val initialSequence: Int,
        val handshakeType: Int,
        val socketId: Int,
        val cookie: Int,
    )

    /**
     * The HSRESP extension block from a conclusion response: the listener's
     * SRT version, config flags, and the two TSBPD delay halves (ms) —
     * parsed as stats context. Null when the peer answered conclusion
     * without extensions.
     */
    fun hsRespFrom(payload: ByteArray): PeerConfig? {
        var offset = HANDSHAKE_BODY_BYTES
        while (offset + 4 <= payload.size) {
            val type = u16(payload, offset)
            val words = u16(payload, offset + 2)
            if (words <= 0 || offset + 4 + words * 4 > payload.size) return null
            if (type == EXT_HSRESP && words == 4) {
                return PeerConfig(
                    version = u32(payload, offset + 4),
                    flags = u32(payload, offset + 8),
                    latencyMs = u16(payload, offset + 12),
                )
            }
            offset += 4 + words * 4
        }
        return null
    }

    /** The listener's SRT configuration, as the conclusion response announced it. */
    data class PeerConfig(val version: Int, val flags: Int, val latencyMs: Int)

    /**
     * The full ACK's numbers: the last contiguously-received data sequence
     * (u31) and the measured round-trip time in microseconds. Null for a
     * light ACK or a truncated body.
     */
    fun ackFrom(payload: ByteArray): Ack? {
        if (payload.size < 12) return null
        val lastAck = u32(payload, 0) and 0x7FFFFFFF
        val rttUs = u32(payload, 4)
        val rttVarUs = u32(payload, 8)
        return Ack(lastAckSequence = lastAck, rttUs = rttUs, rttVarUs = rttVarUs)
    }

    data class Ack(val lastAckSequence: Int, val rttUs: Int, val rttVarUs: Int)

    /**
     * The NAK's loss list: single sequence numbers and first..last ranges,
     * as u31 pairs. Bounded at [MAX_NAK_SEQUENCES] so a hostile frame cannot
     * balloon the parse; an oversized list degrades to the first entries.
     */
    fun nakFrom(payload: ByteArray): List<IntRange> {
        val words = payload.size / 4
        val ranges = mutableListOf<IntRange>()
        var index = 0
        while (index < words && ranges.size < MAX_NAK_RANGES) {
            val first = u32(payload, index * 4)
            if (first and 0x80000000.toInt() != 0 && index + 1 < words) {
                // Range: (first | 0x80000000), last — both inclusive, u31.
                val rangeStart = first and 0x7FFFFFFF
                val rangeEnd = u32(payload, (index + 1) * 4) and 0x7FFFFFFF
                if (rangeStart <= rangeEnd) {
                    val cappedEnd = minOf(rangeEnd, rangeStart + MAX_NAK_RANGE_SPAN - 1)
                    ranges.add(rangeStart..cappedEnd)
                }
                index += 2
            } else {
                val single = first and 0x7FFFFFFF
                ranges.add(single..single)
                index += 1
            }
        }
        return ranges
    }

    const val MAX_NAK_RANGES = 256
    const val MAX_NAK_RANGE_SPAN = 8192

    // ── little big-endian helpers (internal: tests exercise the packet API) ──

    internal fun putU16(target: ByteArray, offset: Int, value: Int) {
        target[offset] = (value shr 8 and 0xFF).toByte()
        target[offset + 1] = (value and 0xFF).toByte()
    }

    internal fun putU24(target: ByteArray, offset: Int, value: Int) {
        target[offset] = (value shr 16 and 0xFF).toByte()
        target[offset + 1] = (value shr 8 and 0xFF).toByte()
        target[offset + 2] = (value and 0xFF).toByte()
    }

    internal fun putU32(target: ByteArray, offset: Int, value: Int) {
        target[offset] = (value shr 24 and 0xFF).toByte()
        target[offset + 1] = (value shr 16 and 0xFF).toByte()
        target[offset + 2] = (value shr 8 and 0xFF).toByte()
        target[offset + 3] = (value and 0xFF).toByte()
    }

    internal fun u16(source: ByteArray, offset: Int): Int =
        (source[offset].toInt() and 0xFF) shl 8 or (source[offset + 1].toInt() and 0xFF)

    internal fun u24(source: ByteArray, offset: Int): Int =
        (source[offset].toInt() and 0xFF) shl 16 or
            (source[offset + 1].toInt() and 0xFF) shl 8 or
            (source[offset + 2].toInt() and 0xFF)

    internal fun u32(source: ByteArray, offset: Int): Int =
        (source[offset].toInt() and 0xFF) shl 24 or
            ((source[offset + 1].toInt() and 0xFF) shl 16) or
            ((source[offset + 2].toInt() and 0xFF) shl 8) or
            (source[offset + 3].toInt() and 0xFF)
}
