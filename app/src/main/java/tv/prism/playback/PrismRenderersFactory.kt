package tv.prism.playback

import android.content.Context
import android.os.Handler
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector

/**
 * Shared Media3 renderers factory that disables Android 15+ platform [android.media.LoudnessCodecController].
 *
 * Why disabled:
 * 1. AOSP Android 15/16+ `LoudnessCodecController.close()` omits removing its binder listener from
 *    `AudioService`, leaking a client registration on every ExoPlayer lifecycle until process death
 *    (see `androidx/media#3381`, AOSP `b/548326241`).
 * 2. Media3's `LoudnessCodecController.removeMediaCodec()` invokes the platform method without
 *    guarding `IllegalArgumentException`, which can kill the playback thread on track transitions
 *    when OEM audio frameworks drop a codec early (see `maotoumao/MusicFree#763`).
 * 3. PrismAura already owns cross-version PCM loudness normalization (`AudioLoudnessProcessor` in
 *    `PlaybackService`, linear gain control in `MvExoSession`) and does not want platform DRC
 *    metadata adjustments fighting user settings.
 */
@OptIn(UnstableApi::class)
internal open class PrismRenderersFactory(context: Context) : DefaultRenderersFactory(context) {
    override fun buildAudioRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        audioSink: AudioSink,
        eventHandler: Handler,
        eventListener: AudioRendererEventListener,
        out: ArrayList<Renderer>,
    ) {
        out.add(
            MediaCodecAudioRenderer(
                context,
                codecAdapterFactory,
                mediaCodecSelector,
                enableDecoderFallback,
                eventHandler,
                eventListener,
                audioSink,
                /* loudnessCodecController = */ null,
            ),
        )
    }
}
