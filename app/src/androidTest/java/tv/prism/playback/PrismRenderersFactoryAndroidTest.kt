package tv.prism.playback

import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@OptIn(UnstableApi::class)
class PrismRenderersFactoryAndroidTest {

    @Test
    fun audioRendererDisablesPlatformLoudnessCodecController() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val handler = Handler(Looper.getMainLooper())
        val renderers = PrismRenderersFactory(context).createRenderers(
            handler,
            object : VideoRendererEventListener {},
            object : AudioRendererEventListener {},
            { },
            { },
        )
        val audioRenderer = renderers.filterIsInstance<MediaCodecAudioRenderer>().firstOrNull()
        assertNotNull("Expected MediaCodecAudioRenderer", audioRenderer)

        val field = MediaCodecAudioRenderer::class.java.getDeclaredField("loudnessCodecController").apply {
            isAccessible = true
        }
        assertNull(
            "Platform LoudnessCodecController must stay disabled (androidx/media#3381, maotoumao/MusicFree#763)",
            field.get(audioRenderer),
        )
    }
}
