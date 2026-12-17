package tv.prism.playback

import androidx.media3.common.C
import androidx.media3.common.Metadata
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.extractor.metadata.id3.InternalFrame
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import androidx.media3.extractor.metadata.vorbis.VorbisComment
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.prism.library.Song

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class AudioLoudnessUnitTest {

    private fun songWithData(data: JSONObject): Song = Song(pluginId = "demo", data = data)

    @Test
    fun parseMediaSourceEnforcesMusicFree748RangesAndKeepsZeroPeak() {
        val full = AudioLoudness.parseMediaSource(
            JSONObject()
                .put("url", "https://example.invalid/a.flac")
                .put("loudness", -9.4)
                .put("peak", 0.0),
        )
        assertNotNull(full)
        assertEquals(-9.4, full!!.loudnessLufs!!, 1e-6)
        assertEquals(0.0, full.peakDbfs!!, 1e-6)

        // Single-field peak-only is valid
        val peakOnly = AudioLoudness.parseMediaSource(JSONObject().put("peak", 1.2))
        assertNotNull(peakOnly)
        assertNull(peakOnly!!.loudnessLufs)
        assertEquals(1.2, peakOnly.peakDbfs!!, 1e-6)

        // Boundary limits: loudness [-70, 0], peak [-60, +6]
        val minBounds = AudioLoudness.parseMediaSource(JSONObject().put("loudness", -70).put("peak", -60))
        assertEquals(AudioLoudnessMetadata(-70.0, -60.0), minBounds)
        val maxBounds = AudioLoudness.parseMediaSource(JSONObject().put("loudness", 0).put("peak", 6))
        assertEquals(AudioLoudnessMetadata(0.0, 6.0), maxBounds)

        // Out-of-range or wrong-typed fields are treated as unknown
        assertNull(AudioLoudness.parseMediaSource(JSONObject().put("loudness", -70.1).put("peak", 6.1)))
        assertNull(AudioLoudness.parseMediaSource(JSONObject().put("loudness", 0.5).put("peak", -60.1)))
        assertNull(AudioLoudness.parseMediaSource(JSONObject().put("loudness", "-14").put("peak", true)))

        // Partial valid + partial out-of-range keeps the valid field
        val partial = AudioLoudness.parseMediaSource(JSONObject().put("loudness", 2.0).put("peak", -0.5))
        assertEquals(AudioLoudnessMetadata(null, -0.5), partial)
    }

    @Test
    fun resolveForSongPrefersMediaSourceAndFallsBackOnlyToMatchingQualityTier() {
        val song = songWithData(
            JSONObject()
                .put("id", "1")
                .put("title", "Test")
                .put("artist", "Artist")
                .put(
                    "source",
                    JSONObject()
                        .put("super", JSONObject().put("loudness", -12.5).put("peak", -0.4))
                        .put("standard", JSONObject().put("loudness", -8.0).put("peak", 0.0)),
                ),
        )

        // Direct MediaSource takes precedence; missing peak filled from matching super tier
        val merged = AudioLoudness.resolveForSong(
            song = song,
            source = JSONObject().put("url", "https://example.invalid/s.flac").put("quality", "super").put("loudness", -11.0),
            requestedQuality = "standard",
        )
        assertEquals(AudioLoudnessMetadata(-11.0, -0.4), merged)

        // Different quality tier without embedded data must NOT borrow standard's loudness
        val unmatched = AudioLoudness.resolveForSong(
            song = song,
            source = JSONObject().put("url", "https://example.invalid/h.mp3").put("quality", "high"),
            requestedQuality = "high",
        )
        assertNull(unmatched)
    }

    @Test
    fun computeGainDbAppliesTargetAlignmentPeakCeilingAndSafetyClamps() {
        // Disabled or missing metadata -> 0 dB unity
        assertEquals(0.0, AudioLoudness.computeGainDb(false, -16.0, AudioLoudnessMetadata(-8.0, -0.2)), 1e-6)
        assertEquals(0.0, AudioLoudness.computeGainDb(true, -16.0, null), 1e-6)

        // Loud pop track: -8 LUFS -> -8 dB cut to hit -16 LUFS
        assertEquals(-8.0, AudioLoudness.computeGainDb(true, -16.0, AudioLoudnessMetadata(-8.0, -0.2)), 1e-6)

        // Quiet acoustic track: wants +8 dB (-24 -> -16), but peak=-3 dBFS caps gain at -1 - (-3) = +2 dB
        assertEquals(2.0, AudioLoudness.computeGainDb(true, -16.0, AudioLoudnessMetadata(-24.0, -3.0)), 1e-6)

        // Peak-only clipped track: no boost, cuts to keep ceiling at -1.0 dBFS
        assertEquals(-2.2, AudioLoudness.computeGainDb(true, -16.0, AudioLoudnessMetadata(null, 1.2)), 1e-6)

        // Peak-only quiet track: stays at 0.0 dB (never boosts blindly without LUFS)
        assertEquals(0.0, AudioLoudness.computeGainDb(true, -16.0, AudioLoudnessMetadata(null, -4.0)), 1e-6)

        // Extreme quiet track without peak is clamped to MAX_BOOST_DB (+12 dB)
        assertEquals(AudioLoudness.MAX_BOOST_DB, AudioLoudness.computeGainDb(true, -14.0, AudioLoudnessMetadata(-65.0, null)), 1e-6)
    }

    @Test
    fun parseContainerMetadataSupportsR128ReplayGainId3AndAppleSoundCheck() {
        // VorbisComment: R128_TRACK_GAIN (Q7.8) has priority over REPLAYGAIN_TRACK_GAIN
        val vorbisMeta = Metadata(
            VorbisComment("R128_TRACK_GAIN", "-1280"), // -5.0 dB relative to -23 LUFS => -18.0 LUFS
            VorbisComment("REPLAYGAIN_TRACK_GAIN", "-8.00 dB"),
            VorbisComment("REPLAYGAIN_TRACK_PEAK", "0.5"), // -6.0206 dBFS
        )
        val parsedVorbis = AudioLoudness.parseContainerMetadata(vorbisMeta)
        assertNotNull(parsedVorbis)
        assertEquals(-18.0, parsedVorbis!!.loudnessLufs!!, 1e-4)
        assertEquals(-6.0206, parsedVorbis.peakDbfs!!, 1e-3)

        // ID3 TXXX ReplayGain
        val id3Meta = Metadata(
            TextInformationFrame("TXXX", "REPLAYGAIN_TRACK_GAIN", listOf("-6.50 dB")),
            TextInformationFrame("TXXX", "REPLAYGAIN_TRACK_PEAK", listOf("1.0")),
        )
        val parsedId3 = AudioLoudness.parseContainerMetadata(id3Meta)
        assertNotNull(parsedId3)
        assertEquals(-11.5, parsedId3!!.loudnessLufs!!, 1e-4)
        assertEquals(0.0, parsedId3.peakDbfs!!, 1e-4)

        // Apple Sound Check (iTunNORM): 4000 (0x0FA0) -> +6.02 dB above -16 LUFS => ~ -9.98 LUFS; peak 0x8000 => 0.0 dBFS
        val soundCheckMeta = Metadata(
            InternalFrame(
                "com.apple.iTunes",
                "iTunNORM",
                " 00000FA0 00000FA0 00000000 00000000 00000000 00000000 00008000 00008000 00000000 00000000",
            ),
        )
        val parsedSoundCheck = AudioLoudness.parseContainerMetadata(soundCheckMeta)
        assertNotNull(parsedSoundCheck)
        assertEquals(-9.9794, parsedSoundCheck!!.loudnessLufs!!, 1e-3)
        assertEquals(0.0, parsedSoundCheck.peakDbfs!!, 1e-4)
    }

    @Test
    fun audioProcessorScalesPcm16AndFloatClampsOverflowAndRampsSmoothly() {
        val processor = LoudnessNormalizerAudioProcessor()
        val format16 = AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT)
        assertEquals(format16, processor.configure(format16))

        // -6.0206 dB => ~0.5x linear gain, immediate snap on flush
        processor.setTargetGainDb(-6.0205999, immediate = true)
        processor.flush(AudioProcessor.StreamMetadata.DEFAULT)

        val input = ByteBuffer.allocateDirect(8).order(ByteOrder.nativeOrder())
        input.putShort(20_000).putShort(-20_000).putShort(10_000).putShort(-10_000)
        input.flip()

        processor.queueInput(input)
        val output = processor.output
        assertEquals(8, output.remaining())
        assertTrue(abs(output.getShort().toInt() - 10_000) <= 2)
        assertTrue(abs(output.getShort().toInt() + 10_000) <= 2)
        assertTrue(abs(output.getShort().toInt() - 5_000) <= 2)
        assertTrue(abs(output.getShort().toInt() + 5_000) <= 2)

        // Mid-track non-immediate update ramps gradually instead of jumping on frame 0
        processor.setTargetGainDb(0.0, immediate = false)
        val rampFrames = 100
        val rampIn = ByteBuffer.allocateDirect(rampFrames * 4).order(ByteOrder.nativeOrder())
        repeat(rampFrames) { rampIn.putShort(10_000).putShort(10_000) }
        rampIn.flip()
        processor.queueInput(rampIn)
        val rampOut = processor.output
        val firstSample = rampOut.getShort(0).toInt()
        val lastSample = rampOut.getShort((rampFrames - 1) * 4).toInt()
        assertTrue("First sample should stay near previous gain (5000), got $firstSample", firstSample in 5_000..5_200)
        assertTrue("Later sample should ramp upward toward 10000, got $lastSample", lastSample > firstSample + 300)

        // Float PCM boost with saturation clamp at [-1.0, 1.0]
        val formatFloat = AudioProcessor.AudioFormat(48_000, 1, C.ENCODING_PCM_FLOAT)
        assertEquals(formatFloat, processor.configure(formatFloat))
        processor.setTargetGainDb(6.0205999, immediate = true)
        processor.flush(AudioProcessor.StreamMetadata.DEFAULT)

        val floatIn = ByteBuffer.allocateDirect(12).order(ByteOrder.nativeOrder())
        floatIn.putFloat(0.25f).putFloat(0.8f).putFloat(-0.9f)
        floatIn.flip()

        processor.queueInput(floatIn)
        val floatOut = processor.output
        assertEquals(0.5f, floatOut.getFloat(), 0.005f)
        assertEquals(1.0f, floatOut.getFloat(), 1e-5f)
        assertEquals(-1.0f, floatOut.getFloat(), 1e-5f)

        // 24-bit PCM attenuation
        val format24 = AudioProcessor.AudioFormat(48_000, 1, C.ENCODING_PCM_24BIT)
        assertEquals(format24, processor.configure(format24))
        processor.setTargetGainDb(-6.0205999, immediate = true)
        processor.flush(AudioProcessor.StreamMetadata.DEFAULT)
        val sample24 = 4_000_000
        val in24 = ByteBuffer.allocateDirect(3).order(ByteOrder.nativeOrder())
        in24.put((sample24 and 0xFF).toByte())
            .put(((sample24 shr 8) and 0xFF).toByte())
            .put(((sample24 shr 16) and 0xFF).toByte())
        in24.flip()
        processor.queueInput(in24)
        val out24 = processor.output
        val got24 = (out24.get().toInt() and 0xFF) or
            ((out24.get().toInt() and 0xFF) shl 8) or
            (out24.get().toInt() shl 16)
        assertTrue("24-bit sample should halve to ~2,000,000, got $got24", abs(got24 - 2_000_000) <= 10)

        // Unsupported compressed encoding stays inactive (pass-through)
        val passthrough = AudioProcessor.AudioFormat(48_000, 6, C.ENCODING_AC3)
        processor.configure(passthrough)
        assertFalse(processor.isActive)
    }

    @Test
    fun configureServiceMediaItemsStripsLoudnessExtrasAndIsolatesExternalControllers() {
        val extras = android.os.Bundle().apply {
            putDouble(LOUDNESS_LUFS_EXTRA, -10.5)
            putDouble(LOUDNESS_PEAK_DBFS_EXTRA, -0.4)
        }
        val base = androidx.media3.common.MediaItem.Builder()
            .setUri("https://example.invalid/track.flac")
            .setMediaMetadata(
                androidx.media3.common.MediaMetadata.Builder()
                    .setTitle("Test")
                    .setExtras(extras)
                    .build(),
            )
            .build()

        // External controller gets tag cleared & internal loudness extras stripped
        val externalConfigured = configureServiceMediaItems(listOf(base), isInternalController = false).single()
        assertNull(externalConfigured.localConfiguration?.tag)
    }

    @Test
    fun sourceLoudnessStorePreservesPluginLoudnessAcrossTimelineTagStrippingAndClearsStaleEntries() {
        val store = SourceLoudnessStore()
        val loudness = AudioLoudnessMetadata(loudnessLufs = -11.2, peakDbfs = -0.5)
        val config = PlaybackSourceConfig(
            headers = mapOf("Authorization" to "Bearer secret"),
            cipher = null,
            clearKey = null,
            loudness = loudness,
        )
        val item = androidx.media3.common.MediaItem.Builder()
            .setMediaId("track-uuid-1")
            .build()

        // Stripping PlaybackSourceConfig for Timeline retains zero secrets on the MediaItem
        // while keeping sanitized plugin loudness retrievable by mediaId/uri.
        val timelineItem = stripSourceConfigForTimeline(item, store, configOverride = config)
        assertNull(timelineItem.localConfiguration?.tag)
        assertEquals(loudness, store.lookup(timelineItem))
        assertEquals(1, store.size())

        // A later item with the same identity and no plugin loudness removes any stale entry.
        val noLoudnessItem = stripSourceConfigForTimeline(
            item,
            store,
            configOverride = PlaybackSourceConfig(emptyMap(), null, null, loudness = null),
        )
        assertNull(store.lookup(noLoudnessItem))
        assertEquals(0, store.size())

        // Clear removes all entries (on playlist replacement or service destroy).
        stripSourceConfigForTimeline(item, store, configOverride = config)
        assertEquals(1, store.size())
        store.clear()
        assertEquals(0, store.size())
        assertNull(store.lookup(item))
    }

    @Test
    fun audioPathDiagnosticsDetectBitstreamPassthroughAndOffloadAsUnsupported() {
        // Before AudioTrack initializes, path reports supported so UI doesn't flash unsupported before playback.
        assertTrue(
            LoudnessNormalizerAudioProcessor.resolveAudioPathSupported(
                processorConfigured = false,
                processorSupported = true,
                audioTrackInitialized = false,
                audioTrackEncoding = C.ENCODING_INVALID,
                audioTrackOffload = false,
            ),
        )

        // Normal PCM track configured through processor -> supported.
        assertTrue(
            LoudnessNormalizerAudioProcessor.resolveAudioPathSupported(
                processorConfigured = true,
                processorSupported = true,
                audioTrackInitialized = true,
                audioTrackEncoding = C.ENCODING_PCM_16BIT,
                audioTrackOffload = false,
            ),
        )

        // Audio offload bypasses PCM AudioProcessors -> unsupported even if processor was configured earlier.
        assertFalse(
            LoudnessNormalizerAudioProcessor.resolveAudioPathSupported(
                processorConfigured = true,
                processorSupported = true,
                audioTrackInitialized = true,
                audioTrackEncoding = C.ENCODING_PCM_16BIT,
                audioTrackOffload = true,
            ),
        )

        // Bitstream passthrough (AC-3 / E-AC-3) -> unsupported, and snapshot reports UNSUPPORTED_PATH (not APPLIED).
        val passthroughSupported = LoudnessNormalizerAudioProcessor.resolveAudioPathSupported(
            processorConfigured = false,
            processorSupported = true,
            audioTrackInitialized = true,
            audioTrackEncoding = C.ENCODING_AC3,
            audioTrackOffload = false,
        )
        assertFalse(passthroughSupported)
        val snap = AudioLoudness.buildProcessingSnapshot(
            enabled = true,
            targetLufs = -16,
            sourceMetadata = AudioLoudnessMetadata(-10.0, -0.3),
            containerMetadata = null,
            audioPathSupported = passthroughSupported,
            hasActiveMedia = true,
            mediaReady = true,
        )
        assertEquals(LoudnessDiagnosticStatus.UNSUPPORTED_PATH, snap.status)
        assertFalse(snap.audioPathSupported)
        assertEquals(0.0, snap.appliedGainDb, 1e-6)
    }

    @Test
    fun peaklessBoostEnablesSoftKneeLimiterWithoutHardClippingTransients() {
        val peaklessBoost = AudioLoudness.evaluate(true, -16.0, AudioLoudnessMetadata(-28.0, null))
        assertTrue(peaklessBoost.softLimitRequired)
        assertEquals(12.0, peaklessBoost.appliedGainDb, 1e-6)

        // Known-peak boost or attenuation does not require peak-less soft limiter.
        assertFalse(AudioLoudness.evaluate(true, -16.0, AudioLoudnessMetadata(-24.0, -3.0)).softLimitRequired)
        assertFalse(AudioLoudness.evaluate(true, -16.0, AudioLoudnessMetadata(-8.0, null)).softLimitRequired)

        val processor = LoudnessNormalizerAudioProcessor()
        val formatFloat = AudioProcessor.AudioFormat(48_000, 1, C.ENCODING_PCM_FLOAT)
        assertEquals(formatFloat, processor.configure(formatFloat))
        processor.setTargetGainDb(12.0, immediate = true, softLimit = true)
        processor.flush(AudioProcessor.StreamMetadata.DEFAULT)

        // Linear gain at +12 dB is ~3.981x:
        // 0.10 -> 0.3981 (below -1 dBFS knee: bit-exact linear)
        // 0.30 -> 1.1943, 0.50 -> 1.9905, 0.80 -> 3.1849 (above knee: smooth monotonic soft saturation < 1.0)
        // -0.50 -> symmetric negative soft saturation > -1.0
        val floatIn = ByteBuffer.allocateDirect(20).order(ByteOrder.nativeOrder())
        floatIn.putFloat(0.10f).putFloat(0.30f).putFloat(0.50f).putFloat(0.80f).putFloat(-0.50f)
        floatIn.flip()

        processor.queueInput(floatIn)
        val out = processor.output
        val quiet = out.getFloat()
        val trans1 = out.getFloat()
        val trans2 = out.getFloat()
        val trans3 = out.getFloat()
        val negTrans2 = out.getFloat()

        assertEquals(0.10f * AudioLoudness.dbToLinear(12.0), quiet, 1e-4f)
        assertTrue("Expected soft-limited transient above -1 dBFS and < 1.0, got $trans1", trans1 > 0.89f && trans1 < 1.0f)
        assertTrue("Expected monotonic soft compression ($trans1 < $trans2 < $trans3 < 1.0)", trans1 < trans2 && trans2 < trans3 && trans3 < 1.0f)
        assertEquals(-trans2, negTrans2, 1e-5f)

        // PCM16 peak-less boost also soft-limits smoothly below Short.MAX_VALUE
        val format16 = AudioProcessor.AudioFormat(48_000, 1, C.ENCODING_PCM_16BIT)
        assertEquals(format16, processor.configure(format16))
        processor.setTargetGainDb(12.0, immediate = true, softLimit = true)
        processor.flush(AudioProcessor.StreamMetadata.DEFAULT)
        val in16 = ByteBuffer.allocateDirect(6).order(ByteOrder.nativeOrder())
        in16.putShort(10_000).putShort(20_000).putShort(-20_000)
        in16.flip()
        processor.queueInput(in16)
        val out16 = processor.output
        val s1 = out16.getShort().toInt()
        val s2 = out16.getShort().toInt()
        val s3 = out16.getShort().toInt()
        assertTrue("PCM16 soft limiter must keep contrast ($s1 < $s2 < 32767)", s1 in 29_200..32_765 && s2 > s1 && s2 < Short.MAX_VALUE)
        assertEquals(-s2, s3)
    }
}
