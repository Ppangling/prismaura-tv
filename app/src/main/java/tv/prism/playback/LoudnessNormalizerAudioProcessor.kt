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
internal class LoudnessNormalizerAudioProcessor : BaseAudioProcessor() {
    @Volatile
    private var targetGain: Float = 1.0f

    @Volatile
    private var targetGainDb: Double = 0.0

    @Volatile
    private var formatConfigured: Boolean = false

    @Volatile
    private var formatSupported: Boolean = true

    private val snapPending = AtomicBoolean(true)

    private var currentGain: Float = 1.0f
    private var rampStepRemaining: Int = 0
    private var rampDeltaPerFrame: Float = 0.0f
    private var lastRampedTarget: Float = 1.0f

    fun setTargetGainDb(gainDb: Double, immediate: Boolean) {
        val clampedDb = gainDb.coerceIn(AudioLoudness.MAX_CUT_DB, AudioLoudness.MAX_BOOST_DB)
        targetGainDb = clampedDb
        targetGain = AudioLoudness.dbToLinear(clampedDb)
        if (immediate) {
            snapPending.set(true)
        }
    }

    fun currentTargetGainDb(): Double = targetGainDb

    fun isAudioPathSupported(): Boolean = !formatConfigured || formatSupported

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        val supported = when (inputAudioFormat.encoding) {
            C.ENCODING_PCM_16BIT,
            C.ENCODING_PCM_24BIT,
            C.ENCODING_PCM_32BIT,
            C.ENCODING_PCM_FLOAT,
            -> true
            else -> false
        }
        formatConfigured = true
        formatSupported = supported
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
        var pos = inputBuffer.position()

        for (frame in 0 until frames) {
            val gain = nextFrameGain()
            when (encoding) {
                C.ENCODING_PCM_16BIT -> {
                    for (ch in 0 until channels) {
                        val sample = inputBuffer.getShort(pos).toInt()
                        val scaled = (sample * gain).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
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
                        val scaled = (sample * gain.toDouble()).roundToInt().coerceIn(MIN_INT24, MAX_INT24)
                        out.put((scaled and 0xFF).toByte())
                        out.put(((scaled shr 8) and 0xFF).toByte())
                        out.put(((scaled shr 16) and 0xFF).toByte())
                        pos += 3
                    }
                }
                C.ENCODING_PCM_32BIT -> {
                    for (ch in 0 until channels) {
                        val sample = inputBuffer.getInt(pos)
                        val scaled = (sample.toDouble() * gain.toDouble()).roundToLong()
                            .coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong())
                            .toInt()
                        out.putInt(scaled)
                        pos += 4
                    }
                }
                C.ENCODING_PCM_FLOAT -> {
                    for (ch in 0 until channels) {
                        val sample = inputBuffer.getFloat(pos)
                        val scaled = (sample * gain).coerceIn(-1.0f, 1.0f)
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
    }
}
