package com.raulshma.lenscast.streaming

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.SystemClock
import android.media.AudioTrack
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.raulshma.lenscast.core.MicAccess
import com.raulshma.lenscast.core.StreamDefaults
import com.raulshma.lenscast.streaming.rtsp.AacFormat
import android.os.Process
import android.util.Log
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

// RtspAudioSource: the mic-capture seam [RtspOutput] drives the RTSP audio
// track through; the method set is already this interface's shape.
// Per-subscriber backpressure (bounded drop-oldest queue, blocking
// InputStream handoff, EOF after shutdown) lives in [AudioSubscriberPipe];
// the manager keeps capture, effects, and the reader fan-out.
class AudioStreamingManager(private val context: Context) : RtspAudioSource {

    data class Config(
        val bitrateKbps: Int = StreamDefaults.AUDIO_BITRATE_KBPS,
        val channelCount: Int = StreamDefaults.AUDIO_CHANNELS,
        val echoCancellation: Boolean = true,
    )

    private val isStreaming = AtomicBoolean(false)

    // Speaker writes and expiry serialize off-main. The capture thread only reads
    // one immutable snapshot and never waits for a blocking speaker write.
    private val speakerLock = Any()
    private val speakerScope = CoroutineScope(Dispatchers.IO)
    private var expiry: Job? = null
    private var speaker: AudioTrack? = null
    @Volatile private var talkbackPhase: TalkbackPhase = TalkbackPhase.Idle

    // The +6 dB camera-gain switch (issue #48): applied in publish() after
    // the detection tap, only to unmuted outgoing PCM. Off = the captured
    // bytes fan out verbatim (byte-identical, this manager never copies).
    @Volatile private var gainBoostEnabled: Boolean = false
    private var pcmGain = PcmGainBoost()

    /**
     * WebRTC echo suppression (issue #48): fired on speaker-hold transitions
     * so the streaming manager can mute the independent WHIP/WHEP mic
     * captures (`setMicrophoneMute`) for exactly the shared gate's lifetime.
     * Wired once by the streaming manager; null in isolation.
     */
    @Volatile var talkbackMuteListener: ((muted: Boolean) -> Unit)? = null

    @Volatile private var webRtcMuted: Boolean = false
    private val subscribers = ConcurrentHashMap<Long, AudioSubscriberPipe>()
    private val nextSubscriberId = AtomicLong(1L)

    @Volatile
    private var audioRecord: AudioRecord? = null

    @Volatile
    private var readerThread: Thread? = null

    @Volatile
    private var activeConfig: AacFormat.ResolvedBuffers = AacFormat.ResolvedBuffers()

    @Volatile
    private var echoCanceler: AcousticEchoCanceler? = null

    @Volatile
    private var noiseSuppressor: NoiseSuppressor? = null

    @Volatile
    private var chunkListener: ((pcm16: ByteArray) -> Unit)? = null

    /** Persisted mic selection: empty = the platform default. Applied live. */
    @Volatile private var preferredDeviceId: String = ""

    /** Input device list for pickers (id, human label, USB/BT/built-in). */
    fun inputDevices(): List<Pair<Int, String>> {
        val manager = context.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager ?: return emptyList()
        return manager.getDevices(android.media.AudioManager.GET_DEVICES_INPUTS)
            .filter { it.type != android.media.AudioDeviceInfo.TYPE_TELEPHONY }
            .map { it.id to deviceLabel(it) }
    }

    /** AudioDeviceInfo.getAddress is API 28+; below P only the type label exists. */
    private fun deviceLabel(device: android.media.AudioDeviceInfo): String {
        val address = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) device.address else null
        val typeLabel = deviceTypeLabel(device.type)
        return if (address.isNullOrEmpty()) typeLabel else "$typeLabel ($address)"
    }

    private fun deviceTypeLabel(type: Int): String = when (type) {
        android.media.AudioDeviceInfo.TYPE_BUILTIN_MIC -> "Built-in mic"
        android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "Bluetooth (SCO)"
        android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "Bluetooth (A2DP)"
        android.media.AudioDeviceInfo.TYPE_USB_DEVICE, android.media.AudioDeviceInfo.TYPE_USB_HEADSET -> "USB"
        android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Wired headset"
        else -> "Input 0x" + Integer.toHexString(type)
    }

    fun setPreferredDeviceId(id: String) {
        preferredDeviceId = id
        applyPreferredDevice()
    }

    private fun applyPreferredDevice() {
        val record = audioRecord ?: return
        if (preferredDeviceId.isBlank()) {
            record.preferredDevice = null
            return
        }
        val manager = context.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager ?: return
        val match = manager.getDevices(android.media.AudioManager.GET_DEVICES_INPUTS)
            .firstOrNull { it.id.toString() == preferredDeviceId }
        if (match != null) {
            runCatching { record.preferredDevice = match }
        }
    }

    override fun start(config: Config): Boolean {
        if (isStreaming.get()) return true
        if (!MicAccess.isGranted(context)) {
            Log.w(TAG, "Microphone permission is not granted, skipping audio stream")
            return false
        }

        return try {
            val resolved = resolveConfig(config)
            val recorder = buildAudioRecord(resolved, config.echoCancellation)
            recorder.startRecording()

            audioRecord = recorder
            activeConfig = resolved
            pcmGain = PcmGainBoost(resolved.sampleRateHz, resolved.channelCount)
            isStreaming.set(true)
            applyPreferredDevice()
            startReader(recorder, resolved)

            Log.d(TAG, "Audio streaming started: $resolved")
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start audio streaming", e)
            cleanupRecorder()
            false
        }
    }

    override fun stop() {
        if (!isStreaming.getAndSet(false)) return

        cleanupRecorder()

        val activeSubscribers = subscribers.values.toList()
        subscribers.clear()
        activeSubscribers.forEach { it.shutdown() }

        Log.d(TAG, "Audio streaming stopped")
    }

    override fun openStream(): InputStream? {
        if (!isStreaming.get()) return null
        val subscriberId = nextSubscriberId.getAndIncrement()
        val pipe = AudioSubscriberPipe(onClose = { subscribers.remove(subscriberId) })
        subscribers[subscriberId] = pipe
        return pipe
    }

    override fun isRunning(): Boolean = isStreaming.get()

    override fun getSampleRateHz(): Int = activeConfig.sampleRateHz

    override fun getChannelCount(): Int = activeConfig.channelCount

    /** Raw-chunk tap for downstream consumers (sound detection); audio path thread. */
    fun setChunkListener(listener: ((pcm16: ByteArray) -> Unit)?) {
        chunkListener = listener
    }

    fun release() {
        stop()
    }

    private fun resolveConfig(config: Config): AacFormat.ResolvedBuffers {
        // The capture-resolution decision is pure buffer math in [AacFormat];
        // only the platform probe stays here.
        return AacFormat.resolveBuffers(config.channelCount) { sampleRate, channelConfig ->
            AudioRecord.getMinBufferSize(sampleRate, channelConfig, AUDIO_ENCODING)
        }
    }

    // RECORD_AUDIO is granted by the camera screen before streaming can start;
    // AudioRecord.Builder itself performs no permission preflight.
    @SuppressLint("MissingPermission")
    private fun buildAudioRecord(config: AacFormat.ResolvedBuffers, echoCancellation: Boolean): AudioRecord {
        val audioSource = if (echoCancellation) {
            MediaRecorder.AudioSource.VOICE_COMMUNICATION
        } else {
            MediaRecorder.AudioSource.MIC
        }

        return AudioRecord.Builder()
            .setAudioSource(audioSource)
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AUDIO_ENCODING)
                    .setSampleRate(config.sampleRateHz)
                    .setChannelMask(config.channelConfig)
                    .build()
            )
            .setBufferSizeInBytes(config.bufferSizeBytes)
            .build()
            .also { record ->
                if (record.state != AudioRecord.STATE_INITIALIZED) {
                    record.release()
                    throw IllegalStateException("AudioRecord failed to initialize")
                }
                if (echoCancellation) {
                    enableAudioEffects(record.audioSessionId)
                }
            }
    }

    private fun enableAudioEffects(sessionId: Int) {
        if (AcousticEchoCanceler.isAvailable()) {
            try {
                echoCanceler = AcousticEchoCanceler.create(sessionId)?.also {
                    it.enabled = true
                }
                if (echoCanceler != null) {
                    Log.d(TAG, "AcousticEchoCanceler enabled")
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed to enable AcousticEchoCanceler", e)
            }
        } else {
            Log.d(TAG, "AcousticEchoCanceler not available on this device")
        }

        if (NoiseSuppressor.isAvailable()) {
            try {
                noiseSuppressor = NoiseSuppressor.create(sessionId)?.also {
                    it.enabled = true
                }
                if (noiseSuppressor != null) {
                    Log.d(TAG, "NoiseSuppressor enabled")
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed to enable NoiseSuppressor", e)
            }
        } else {
            Log.d(TAG, "NoiseSuppressor not available on this device")
        }
    }

    private fun startReader(recorder: AudioRecord, config: AacFormat.ResolvedBuffers) {
        readerThread = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
            val buffer = ByteArray(config.readChunkBytes)
            try {
                while (!Thread.currentThread().isInterrupted && isStreaming.get()) {
                    val read = recorder.read(buffer, 0, buffer.size, AudioRecord.READ_BLOCKING)
                    if (read > 0) {
                        publish(buffer.copyOf(read))
                    } else if (read < 0) {
                        Log.w(TAG, "AudioRecord read error: $read")
                        break
                    }
                }
            } catch (e: Exception) {
                if (isStreaming.get()) {
                    Log.e(TAG, "Audio reader failed", e)
                }
            }
        }, "AudioStreamReader").apply {
            isDaemon = true
            start()
        }
    }

    private fun publish(chunk: ByteArray) {
        // Sound detection taps the raw chunk before the talkback gate: an
        // intruder's noise while a talkback clip plays is still an event.
        chunkListener?.invoke(chunk)
        // Half-duplex talkback: while the phone speaker plays browser audio
        // (one-shot clip or a held PTT stream), the uplink must not echo
        // back to the talker. The phase is read ONCE and never written back
        // — a clip's expiry is pure time, so there is no check-then-act
        // window for a concurrent PTT open to lose. Muted chunks are NOT
        // dropped from the fan-out (issue #48's sustained-hold gap): an
        // equal-length silence chunk keeps every subscriber's cadence —
        // AAC encoders, TS/HLS muxers, and the shared pre-roll keep
        // receiving samples at capture rate, so a long hold with pauses
        // surfaces as silence, never as a starved stream.
        val now = SystemClock.elapsedRealtime()
        val snapshot = subscribers.values.toList()
        if (TalkbackPolicy.shouldDropMic(talkbackPhase, now)) {
            val silence = ByteArray(chunk.size)
            snapshot.forEach { it.enqueue(silence) }
            return
        }
        // The camera gain rides only this unmuted fan-out leg — detection
        // above already saw the raw chunk, and a muted chunk never reaches
        // here. Settled unity passes the same bytes through unchanged.
        val target = if (gainBoostEnabled) PcmGainBoost.BOOST_GAIN else PcmGainBoost.UNITY
        val outgoing = pcmGain.applyPcm16Le(chunk, target)
        snapshot.forEach { it.enqueue(outgoing) }
    }

    /** The camera-mic +6 dB gain switch (issue #48); live, no capture restart. */
    fun setGainBoostEnabled(enabled: Boolean) {
        gainBoostEnabled = enabled
    }

    private fun applyWebRtcMute(muted: Boolean) {
        if (webRtcMuted == muted) return
        webRtcMuted = muted
        runCatching { talkbackMuteListener?.invoke(muted) }
            .onFailure { Log.w(TAG, "Could not update WebRTC talkback mute", it) }
    }

    // One timer follows the latest deadline. Reschedule immediately for a shorter
    // drain tail. It also runs when the only microphone belongs to WebRTC.
    private fun setGate(next: TalkbackPhase) {
        val previous = talkbackPhase
        talkbackPhase = next
        applyWebRtcMute(true)
        if (expiry != null && next.untilMs >= previous.untilMs) return
        expiry?.cancel()
        expiry = speakerScope.launch {
            while (true) {
                val remaining = synchronized(speakerLock) {
                    val left = talkbackPhase.untilMs - SystemClock.elapsedRealtime()
                    if (left <= 0) {
                        releaseSpeaker()
                        return@launch
                    }
                    left
                }
                delay(remaining)
            }
        }
    }

    private fun releaseSpeaker() {
        expiry?.cancel()
        expiry = null
        runCatching { speaker?.release() }
        speaker = null
        talkbackPhase = TalkbackPhase.Idle
        applyWebRtcMute(false)
    }

    private fun newSpeaker(continuous: Boolean): AudioTrack {
        val rate = 16_000
        val mono = AudioFormat.CHANNEL_OUT_MONO
        val minimum = AudioTrack.getMinBufferSize(rate, mono, AUDIO_ENCODING)
        // HTTP posts arrive in bursts. Bound the buffer independently of the
        // request size. Continuous WS playback needs less latency at release.
        val capacity = if (continuous) minimum else maxOf(minimum, 16 * 960)
        return AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build(),
            )
            .setAudioFormat(
                AudioFormat.Builder().setEncoding(AUDIO_ENCODING).setSampleRate(rate)
                    .setChannelMask(mono).build(),
            )
            .setBufferSizeInBytes(capacity)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
    }

    /** Shared 16 kHz PCM16 speaker for HTTP and WS. Non-owners cannot write or renew. */
    fun playUplink(pcm16: ByteArray, ownerId: Long? = null): Boolean = synchronized(speakerLock) {
        if (pcm16.isEmpty() || pcm16.size % 2 != 0) return false
        val now = SystemClock.elapsedRealtime()
        val next = TalkbackPolicy.receive(talkbackPhase, ownerId, now) ?: return false
        try {
            if ((next is TalkbackPhase.Held) != (talkbackPhase is TalkbackPhase.Held) ||
                now >= talkbackPhase.untilMs
            ) {
                speaker?.release()
                speaker = null
            }
            val track = speaker ?: newSpeaker(ownerId != null).also { speaker = it }
            setGate(next)
            if (track.playState != AudioTrack.PLAYSTATE_PLAYING) track.play()
            var offset = 0
            while (offset < pcm16.size) {
                val written = track.write(pcm16, offset, pcm16.size - offset)
                check(written > 0) { "Speaker write failed ($written)" }
                offset += written
            }
            // A large clip can spend most of its duration blocked in write().
            if (ownerId == null) setGate(TalkbackPhase.Clip(SystemClock.elapsedRealtime() + TalkbackPolicy.HTTP_HOLD_MS))
            true
        } catch (e: Exception) {
            Log.w(TAG, "Talkback playback failed", e)
            releaseSpeaker()
            false
        }
    }

    fun stopTalkback(ownerId: Long) = synchronized(speakerLock) {
        val next = TalkbackPolicy.release(talkbackPhase, ownerId, SystemClock.elapsedRealtime())
        if (next !== talkbackPhase) {
            // Let queued samples drain; expiry releases the track.
            setGate(next)
        }
    }

    private fun cleanupRecorder() {
        // Speaker ownership is independent of the shared microphone lifecycle.
        runCatching { echoCanceler?.release() }
        echoCanceler = null
        runCatching { noiseSuppressor?.release() }
        noiseSuppressor = null

        runCatching { readerThread?.interrupt() }
        readerThread = null

        runCatching { audioRecord?.stop() }
        runCatching { audioRecord?.release() }
        audioRecord = null
    }

    companion object {
        private const val TAG = "AudioStreamingManager"
        private const val AUDIO_ENCODING = AudioFormat.ENCODING_PCM_16BIT
    }
}
