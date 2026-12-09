package tv.prism.sources

import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Test

class PluginCookieHeaderUnitTest {
    private val url = "https://music.example.com/api".toHttpUrl()

    private fun cookie(name: String, value: String): Cookie =
        Cookie.Builder().domain("music.example.com").path("/").name(name).value(value).build()

    @Test
    fun mergesDeviceFlagsWithJarSessionCookies() {
        val jar = listOf(cookie("MUSIC_U", "qr_secret"), cookie("__csrf", "tok_1"))
        val merged = mergePluginCookieHeader(jar, "os=pc; appver=2.9.7")
        assertEquals("MUSIC_U=qr_secret; __csrf=tok_1; os=pc; appver=2.9.7", merged)
    }

    @Test
    fun emptyPlaceholderInExplicitCookieDoesNotOverwriteJarSessionCookie() {
        val jar = listOf(cookie("MUSIC_U", "qr_secret"))
        val merged = mergePluginCookieHeader(jar, "os=pc; MUSIC_U=")
        assertEquals("MUSIC_U=qr_secret; os=pc", merged)
    }

    @Test
    fun nonEmptyExplicitCookieOverridesOlderJarCookieWhileKeepingOthers() {
        val jar = listOf(cookie("MUSIC_U", "old_cookie"), cookie("NMTID", "keep_me"))
        val merged = mergePluginCookieHeader(jar, "os=pc; MUSIC_U=manual_new")
        assertEquals("MUSIC_U=manual_new; NMTID=keep_me; os=pc", merged)
    }
}
