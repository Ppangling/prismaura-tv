package tv.prism.playback

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Sample-accurate PCM gain processor for loudness normalization inside the `:player` process.
 *
 * - Supports 16-bit, 24-bit, 32-bit signed integer PCM and 32-bit float PCM natively without format downsampling.
 * - Passes through compressed / unsupported formats untouched by returning [AudioProcessor.AudioFormat.NOT_SET].
 * - Smoothly ramps gain over ~20ms when settings or container metadata update mid-track to avoid clicks/pops,
 *   and snaps immediately on track transition / flush so frame 0 plays at the exact target loudness.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class LoudnessNormalizerAudioProcessor(
    private val onConfigurationChanged: (() -> Unit)? = null,
) : BaseAudioProcessor() {
    @Volatile
    private var targetGain: Float = 1.0f

    @Volatile
    private var targetGainDb: Double = 0.0

    @Volatile
    private var softLimitEnabled: Boolean = false

    @Volatile
    private var formatConfigured: Boolean = false

    @Volatile
    private var formatSupported: Boolean = true

    private val snapPending = AtomicBoolean(true)

    private var currentGain: Float = 1.0f
    private var rampStepRemaining: Int = 0
    private var rampDeltaPerFrame: Float = 0.0f
    private var lastRampedTarget: Float = 1.0f

    fun setTargetGainDb(gainDb: Double, immediate: Boolean, softLimit: Boolean = false) {
        val clampedDb = gainDb.coerceIn(AudioLoudness.MAX_CUT_DB, AudioLoudness.MAX_BOOST_DB)
        targetGainDb = clampedDb
        targetGain = AudioLoudness.dbToLinear(clampedDb)
        softLimitEnabled = softLimit
        if (immediate) {
            snapPending.set(true)
        }
    }

    fun currentTargetGainDb(): Double = targetGainDb

    fun isSoftLimitEnabled(): Boolean = softLimitEnabled

    fun isFormatConfigured(): Boolean = formatConfigured

    fun isAudioPathSupported(): Boolean = !formatConfigured || formatSupported

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        val supported = isSupportedPcmEncoding(inputAudioFormat.encoding)
        formatConfigured = true
        formatSupported = supported
        onConfigurationChanged?.invoke()
        return if (supported) inputAudioFormat else AudioProcessor.AudioFormat.NOT_SET
    }

    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        currentGain = targetGain
        lastRampedTarget = targetGain
        rampStepRemaining = 0
        rampDeltaPerFrame = 0.0f
        snapPending.set(false)
    }

    override fun onReset() {
        formatConfigured = false
        formatSupported = true
        currentGain = targetGain
        lastRampedTarget = targetGain
        rampStepRemaining = 0
        rampDeltaPerFrame = 0.0f
        snapPending.set(true)
        onConfigurationChanged?.invoke()
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining <= 0) return

        val desired = targetGain
        if (snapPending.getAndSet(false)) {
            currentGain = desired
            lastRampedTarget = desired
            rampStepRemaining = 0
            rampDeltaPerFrame = 0.0f
        } else if (desired != lastRampedTarget) {
            val rampFrames = ((inputAudioFormat.sampleRate * RAMP_DURATION_MS) / 1000).coerceAtLeast(1)
            lastRampedTarget = desired
            rampStepRemaining = rampFrames
            rampDeltaPerFrame = (desired - currentGain) / rampFrames
        }

        val out = replaceOutputBuffer(remaining)
        if (rampStepRemaining == 0 && abs(currentGain - 1.0f) < UNITY_EPSILON) {
            out.put(inputBuffer)
            out.flip()
            return
        }

        val channels = inputAudioFormat.channelCount.coerceAtLeast(1)
        val encoding = inputAudioFormat.encoding
        val bytesPerSample = when (encoding) {
            C.ENCODING_PCM_16BIT -> 2
            C.ENCODING_PCM_24BIT -> 3
            C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT -> 4
            else -> {
                out.put(inputBuffer)
                out.flip()
                return
            }
        }
        val frameBytes = bytesPerSample * channels
        val frames = remaining / frameBytes
        val useSoftLimit = softLimitEnabled
        var pos = inputBuffer.position()

        for (frame in 0 until frames) {
            val gain = nextFrameGain()
            val applySoftKnee = useSoftLimit && gain > 1.0f
            when (encoding) {
                C.ENCODING_PCM_16BIT -> {
                    for (ch in 0 until channels) {
                        val sample = inputBuffer.getShort(pos).toInt()
                        val rawScaled = sample * gain.toDouble()
                        val limited = if (applySoftKnee && abs(rawScaled) > SOFT_KNEE_INT16) {
                            softLimitSample(rawScaled / MAX_INT16_DOUBLE) * MAX_INT16_DOUBLE
                        } else {
                            rawScaled
                        }
                        val scaled = limited.roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                        out.putShort(scaled.toShort())
                        pos += 2
                    }
                }
                C.ENCODING_PCM_24BIT -> {
                    for (ch in 0 until channels) {
                        val b0 = inputBuffer.get(pos).toInt() and 0xFF
                        val b1 = inputBuffer.get(pos + 1).toInt() and 0xFF
                        val b2 = inputBuffer.get(pos + 2).toInt()
                        val sample = (b2 shl 16) or (b1 shl 8) or b0
                        val rawScaled = sample * gain.toDouble()
                        val limited = if (applySoftKnee && abs(rawScaled) > SOFT_KNEE_INT24) {
                            softLimitSample(rawScaled / MAX_INT24_DOUBLE) * MAX_INT24_DOUBLE
                        } else {
                            rawScaled
                        }
                        val scaled = limited.roundToInt().coerceIn(MIN_INT24, MAX_INT24)
                        out.put((scaled and 0xFF).toByte())
                        out.put(((scaled shr 8) and 0xFF).toByte())
                        out.put(((scaled shr 16) and 0xFF).toByte())
                        pos += 3
                    }
                }
                C.ENCODING_PCM_32BIT -> {
                    for (ch in 0 until channels) {
                        val sample = inputBuffer.getInt(pos)
                        val rawScaled = sample.toDouble() * gain.toDouble()
                        val limited = if (applySoftKnee && abs(rawScaled) > SOFT_KNEE_INT32) {
                            softLimitSample(rawScaled / MAX_INT32_DOUBLE) * MAX_INT32_DOUBLE
                        } else {
                            rawScaled
                        }
                        val scaled = limited.roundToLong()
                            .coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong())
                            .toInt()
                        out.putInt(scaled)
                        pos += 4
                    }
                }
                C.ENCODING_PCM_FLOAT -> {
                    for (ch in 0 until channels) {
                        val sample = inputBuffer.getFloat(pos)
                        val rawScaled = sample.toDouble() * gain.toDouble()
                        val scaled = if (applySoftKnee && abs(rawScaled) > SOFT_KNEE_THRESHOLD) {
                            softLimitSample(rawScaled).toFloat().coerceIn(-1.0f, 1.0f)
                        } else {
                            rawScaled.toFloat().coerceIn(-1.0f, 1.0f)
                        }
                        out.putFloat(scaled)
                        pos += 4
                    }
                }
            }
        }

        val trailing = remaining - frames * frameBytes
        for (i in 0 until trailing) {
            out.put(inputBuffer.get(pos + i))
        }
        inputBuffer.position(inputBuffer.limit())
        out.flip()
    }

    private fun nextFrameGain(): Float {
        if (rampStepRemaining > 0) {
            rampStepRemaining--
            currentGain = if (rampStepRemaining == 0) {
                lastRampedTarget
            } else {
                currentGain + rampDeltaPerFrame
            }
        }
        return currentGain
    }

    companion object {
        private const val RAMP_DURATION_MS = 20
        private const val UNITY_EPSILON = 1e-5f
        private const val MIN_INT24 = -8_388_608
        private const val MAX_INT24 = 8_388_607

        /** -1.0 dBFS linear threshold (10^(-1/20)) where gentle soft-knee limiting engages on peak-less boosts. */
        internal const val SOFT_KNEE_THRESHOLD = 0.8912509381337456
        private const val SOFT_KNEE_HEADROOM = 1.0 - SOFT_KNEE_THRESHOLD
        private const val MAX_INT16_DOUBLE = 32_767.0
        private const val SOFT_KNEE_INT16 = MAX_INT16_DOUBLE * SOFT_KNEE_THRESHOLD
        private const val MAX_INT24_DOUBLE = 8_388_607.0
        private const val SOFT_KNEE_INT24 = MAX_INT24_DOUBLE * SOFT_KNEE_THRESHOLD
        private const val MAX_INT32_DOUBLE = 2_147_483_647.0
        private const val SOFT_KNEE_INT32 = MAX_INT32_DOUBLE * SOFT_KNEE_THRESHOLD

        internal fun isSupportedPcmEncoding(encoding: Int): Boolean = when (encoding) {
            C.ENCODING_PCM_16BIT,
            C.ENCODING_PCM_24BIT,
            C.ENCODING_PCM_32BIT,
            C.ENCODING_PCM_FLOAT,
            -> true
            else -> false
        }

        /** C1-continuous rational soft saturation from -1.0 dBFS up toward 0 dBFS; bit-exact linear below the knee. */
        internal fun softLimitSample(normalized: Double): Double {
            val mag = abs(normalized)
            if (mag <= SOFT_KNEE_THRESHOLD) return normalized
            val excess = mag - SOFT_KNEE_THRESHOLD
            val limited = SOFT_KNEE_THRESHOLD + SOFT_KNEE_HEADROOM * (excess / (excess + SOFT_KNEE_HEADROOM))
            return if (normalized < 0.0) -limited else limited
        }

        internal fun resolveAudioPathSupported(
            processorConfigured: Boolean,
            processorSupported: Boolean,
            audioTrackInitialized: Boolean,
            audioTrackEncoding: Int,
            audioTrackOffload: Boolean,
        ): Boolean {
            if (audioTrackOffload) return false
            if (audioTrackInitialized) {
                if (audioTrackEncoding != C.ENCODING_INVALID && !isSupportedPcmEncoding(audioTrackEncoding)) {
                    return false
                }
                if (!processorConfigured) return false
            }
            return !processorConfigured || processorSupported
        }
    }
}
