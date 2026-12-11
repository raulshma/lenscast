package com.raulshma.lenscast.streaming.rtsp


/**
 * The codec-neutral video RTP packetizer surface [RtspServer] fans access
 * units through: [RtpPacketizer] for H.264 (RFC 6184), [H265RtpPacketizer]
 * for H.265 (RFC 7798). The server picks the implementation at start from
 * the configured codec, so the fan-out and the RTCP counters stay
 * codec-blind.
 */
internal interface VideoPacketizer {
    val currentSeq: Int

    val wireSsrc: Int

    val sentPacketCount: Long

    val sentOctetCount: Long

    /** Packetizes one NAL unit: single NAL packets or fragmentation units, codec-specific. */
    fun packetizeNalUnit(nalUnit: ByteArray, timestamp: Long, marker: Boolean): List<ByteArray>

    /**
     * Packetizes one access unit — the codec-neutral AU discipline both
     * RFCs share: every NAL unit of the frame carries the same [timestamp],
     * and the marker bit lands on exactly one packet, the last of the AU.
     * Per-NAL markers (the old behavior) announce frame ends mid-AU, which
     * strict depacketizers surface as corrupted frame boundaries.
     */
    fun packetizeAccessUnit(nalUnits: List<ByteArray>, timestamp: Long): List<ByteArray> {
        val packets = mutableListOf<ByteArray>()
        for ((index, nalUnit) in nalUnits.withIndex()) {
            packets.addAll(packetizeNalUnit(nalUnit, timestamp, marker = index == nalUnits.lastIndex))
        }
        return packets
    }
}

/**
 * The one RTP fragmentation skeleton behind [RtpPacketizer] (H.264, RFC 6184
 * FU-A) and [H265RtpPacketizer] (H.265, RFC 7798 FU): the per-session
 * [RtpStreamState] and its four delegations, the single-NAL/fragmentation
 * dispatch, the single-NAL packet body, the 12-byte header writer, and the
 * fragmentation loop (chunk sizing, marker on the last fragment only,
 * payload copy).
 *
 * A subclass supplies exactly the codec's fragmentation-header knowledge:
 * [nalHeaderSize] — the bytes of the original NAL header skipped as fragment
 * payload (1 for H.264, 2 for H.265) — and [fragmentHeader], the codec's FU
 * header bytes for one fragment. Every other fragmentation overhead derives
 * from [nalHeaderSize]: both FU layouts carry a payload header the size of
 * the original NAL header (the H.264 FU indicator / the H.265 PayloadHdr)
 * plus one FU header byte, so a fragment header is `nalHeaderSize + 1` bytes.
 */
abstract class AbstractVideoRtpPacketizer : VideoPacketizer {

    /** Bytes of the original NAL header the fragment payload starts after. */
    protected abstract val nalHeaderSize: Int

    /**
     * The codec's fragmentation header bytes for one fragment of [nalUnit]:
     * the H.264 FU indicator + FU header, or the H.265 PayloadHdr + FU
     * header. [first]/[last] drive the S/E bits. A pure function of its
     * inputs whose size is constant across the fragments of one NAL unit.
     */
    protected abstract fun fragmentHeader(nalUnit: ByteArray, first: Boolean, last: Boolean): ByteArray

    private companion object {
        const val RTP_HEADER_SIZE = 12
        const val MAX_PACKET_SIZE = 1400
        const val PAYLOAD_TYPE = 96
    }

    private val streamState = RtpStreamState()

    override val currentSeq: Int get() = streamState.currentSeq

    /** Low 32 bits of the random SSRC, as written on the wire. */
    override val wireSsrc: Int get() = streamState.wireSsrc

    override val sentPacketCount: Long get() = streamState.sentPacketCount

    override val sentOctetCount: Long get() = streamState.sentOctetCount

    override fun packetizeNalUnit(nalUnit: ByteArray, timestamp: Long, marker: Boolean): List<ByteArray> {
        if (nalUnit.isEmpty()) return emptyList()
        if (nalUnit.size <= MAX_PACKET_SIZE) {
            return listOf(createSingleNalPacket(nalUnit, timestamp, marker))
        }
        return createFragmentedPackets(nalUnit, timestamp, marker)
    }

    private fun createSingleNalPacket(nalUnit: ByteArray, timestamp: Long, marker: Boolean): ByteArray {
        val packet = ByteArray(RTP_HEADER_SIZE + nalUnit.size)
        writeRtpHeader(packet, timestamp, marker = marker, payloadSize = nalUnit.size)
        System.arraycopy(nalUnit, 0, packet, RTP_HEADER_SIZE, nalUnit.size)
        return packet
    }

    private fun createFragmentedPackets(nalUnit: ByteArray, timestamp: Long, marker: Boolean): List<ByteArray> {
        val packets = mutableListOf<ByteArray>()
        // FU indicator/PayloadHdr (nalHeaderSize bytes) + FU header (1 byte).
        val fragmentHeaderSize = nalHeaderSize + 1
        val maxPayload = MAX_PACKET_SIZE - RTP_HEADER_SIZE - fragmentHeaderSize
        var offset = nalHeaderSize

        var first = true
        while (offset < nalUnit.size) {
            val chunkSize = minOf(maxPayload, nalUnit.size - offset)
            val isLast = offset + chunkSize >= nalUnit.size

            val fragHeaderBytes = fragmentHeader(nalUnit, first, isLast)
            require(fragHeaderBytes.size == fragmentHeaderSize) {
                "fragmentHeader must return nalHeaderSize + 1 ($fragmentHeaderSize) bytes, got ${fragHeaderBytes.size}"
            }

            val packet = ByteArray(RTP_HEADER_SIZE + fragmentHeaderSize + chunkSize)

            writeRtpHeader(packet, timestamp, marker = isLast && marker, payloadSize = fragmentHeaderSize + chunkSize)

            System.arraycopy(fragHeaderBytes, 0, packet, RTP_HEADER_SIZE, fragHeaderBytes.size)

            System.arraycopy(nalUnit, offset, packet, RTP_HEADER_SIZE + fragmentHeaderSize, chunkSize)

            packets.add(packet)

            offset += chunkSize
            first = false
        }

        return packets
    }

    private fun writeRtpHeader(packet: ByteArray, timestamp: Long, marker: Boolean, payloadSize: Int) {
        val header = streamState.nextHeader(
            timestamp = timestamp,
            marker = marker,
            payloadType = PAYLOAD_TYPE,
            payloadSize = payloadSize,
        )
        System.arraycopy(header, 0, packet, 0, RTP_HEADER_SIZE)
    }
}

/**
 * RTP packetizer for H.264 NAL units (RFC 6184 FU-A + single NAL). Instance
 * state — sequence number, SSRC, counters — lives in the per-session
 * [RtpStreamState]; a fresh instance per start replaces the old global
 * reset() ritual. The shared skeleton is [AbstractVideoRtpPacketizer]; this
 * class supplies only the H.264 codec knowledge: the 1-byte NAL header and
 * the 2-byte FU-A header (FU indicator + FU header).
 */
class RtpPacketizer : AbstractVideoRtpPacketizer() {

    override val nalHeaderSize: Int = 1

    override fun fragmentHeader(nalUnit: ByteArray, first: Boolean, last: Boolean): ByteArray {
        val nalHeader = nalUnit[0]
        val fBit = nalHeader.toInt() and 0x80
        val nri = nalHeader.toInt() and 0x60
        val type = nalHeader.toInt() and 0x1F

        var fuHeader = type
        if (first) fuHeader = fuHeader or 0x80
        if (last) fuHeader = fuHeader or 0x40

        return byteArrayOf((fBit or nri or 0x1C).toByte(), fuHeader.toByte())
    }
}
