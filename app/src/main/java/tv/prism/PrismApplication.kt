package tv.prism

import android.app.Activity
import android.app.AlertDialog
import android.app.Application
import android.os.Bundle
import android.util.AtomicFile
import android.view.View
import android.view.ViewGroup
import android.animation.ValueAnimator
import android.graphics.Canvas
import android.view.animation.LinearInterpolator
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.work.Configuration
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.imageLoader
import coil.disk.DiskCache
import coil.memory.MemoryCache
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import tv.prism.sources.ArtworkRequestInterceptor
import tv.prism.sources.PlaylistCovers
import tv.prism.updates.AppUpdates
import tv.prism.remote.CrashReportServer
import tv.prism.remote.PrismQr
import tv.prism.remote.QR_DURATION_MS

/** Records uncaught Java exceptions in each process; Android still handles the fatal crash. */
class PrismApplication : Application(), ImageLoaderFactory, Configuration.Provider {
    internal val appUpdates by lazy { AppUpdates(this) }
    internal val playlistImageLoader by lazy {
        // The restricted playlist client must not share in-flight failures with the default client.
        imageLoader.newBuilder()
            .components { add(ArtworkRequestInterceptor()) }
            .okHttpClient { PlaylistCovers.client() }
            .build()
    }
    private val crashScanExecutor by lazy { Executors.newSingleThreadExecutor() }

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().build()

    companion object {
        @Volatile var processStartedAtMs: Long = 0L
            private set
    }

    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .components { add(ArtworkRequestInterceptor()) }
        .okHttpClient {
            // Raise per-host concurrency from OkHttp's default 5 so 12–18 artist portraits load in parallel.
            OkHttpClient.Builder()
                .dispatcher(Dispatcher().apply {
                    maxRequests = 32
                    maxRequestsPerHost = 12
                })
                .build()
        }
        // RGB_565 halves decoded RAM for opaque album covers with zero visible quality loss on TV.
        .allowRgb565(true)
        // Music CDNs frequently send short/no-cache headers on immutable artwork URLs.
        .respectCacheHeaders(false)
        .crossfade(false)
        .memoryCache {
            MemoryCache.Builder(this)
                .maxSizePercent(0.18)
                .build()
        }
        .diskCache {
            DiskCache.Builder()
                .directory(File(cacheDir, "image_cache"))
                .maxSizeBytes(64L * 1024 * 1024)
                .build()
        }
        .build()

    override fun onCreate() {
        super.onCreate()
        processStartedAtMs = android.os.SystemClock.elapsedRealtime()
        /* 登录态续期：插件实现 renewLogin 就由这里定时调度；只在进程存活期间跑，不做常驻保活。 */
        runCatching { tv.prism.sources.PluginRenew.start(this) }
            .onFailure { android.util.Log.w("PrismApplication", "续期调度启动失败：${it.message}") }
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                val trace = StringWriter().also { error.printStackTrace(PrintWriter(it)) }.toString()
                val header = buildString {
                    appendLine("PrismAura TV v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
                    appendLine("Device: ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} (Android ${android.os.Build.VERSION.RELEASE}, API ${android.os.Build.VERSION.SDK_INT})")
                    appendLine("Thread: ${thread.name}")
                    appendLine("Time: ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date())}")
                    appendLine()
                }
                val file = AtomicFile(File(filesDir, "crash-${android.os.Process.myPid()}.txt"))
                val output = file.startWrite()
                try { output.write((header + trace).toByteArray(Charsets.UTF_8)); file.finishWrite(output) }
                catch (e: Exception) { file.failWrite(output) }
            } catch (_: Exception) { }
            previous?.uncaughtException(thread, error)
        }
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            @Volatile private var showing = false
            @Volatile private var scanning = false
            override fun onActivityResumed(activity: Activity) {
                if (showing || scanning || activity !is MainActivity) return
                scanning = true
                val dir = filesDir
                crashScanExecutor.execute {
                    val found = try {
                        val file = dir.listFiles()?.filter { it.name.startsWith("crash-") && it.name.endsWith(".txt") }?.minByOrNull { it.lastModified() }
                        val trace = file?.let { runCatching { it.readText().take(50_000) }.getOrNull() }
                        if (file != null && trace != null) file to trace else null
                    } catch (_: Exception) {
                        null
                    }
                    if (found == null) {
                        scanning = false
                        return@execute
                    }
                    val (file, trace) = found
                    activity.runOnUiThread {
                        scanning = false
                        if (showing || activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                        showing = true
                        val reportServer = runCatching { CrashReportServer(trace) }.getOrNull()
                        val qrPayload = reportServer?.url ?: ("PrismAura v${BuildConfig.VERSION_NAME} 崩溃日志\n" +
                            "支持邮箱: prism@240524.xyz\n\n" + trace.take(650))
                        val content = LinearLayout(activity).apply {
                            orientation = LinearLayout.VERTICAL
                            setPadding(30, 16, 30, 8)
                            addView(TextView(activity).apply {
                                text = if (reportServer != null) {
                                    "上次发生异常（v${BuildConfig.VERSION_NAME} / ${BuildConfig.VERSION_CODE}）。同一 Wi-Fi 下用微信或手机相机扫码，即可在手机查看并一键复制完整堆栈日志；可发送至 prism@240524.xyz 或提交 GitHub Issue。"
                                } else {
                                    "上次发生异常（v${BuildConfig.VERSION_NAME} / ${BuildConfig.VERSION_CODE}）。当前未连接局域网，二维码包含异常摘要；支持邮箱：prism@240524.xyz。"
                                }
                            })
                            val qr = runCatching { PrismQr(qrPayload) }.getOrNull()
                            if (qr != null) {
                                val reduced = AppPreferences.safeBoolean(getSharedPreferences("appearance", MODE_PRIVATE), "reduce_motion", false)
                                addView(object : View(activity) {
                                    private var fraction = if (reduced) 1f else 0f
                                    private var entrance: ValueAnimator? = null

                                    init { contentDescription = "崩溃日志扫码页面二维码" }

                                    override fun onAttachedToWindow() {
                                        super.onAttachedToWindow()
                                        if (reduced) return
                                        entrance = ValueAnimator.ofFloat(0f, 1f).apply {
                                            duration = QR_DURATION_MS.toLong()
                                            interpolator = LinearInterpolator()
                                            addUpdateListener {
                                                fraction = it.animatedFraction
                                                invalidate()
                                            }
                                            start()
                                        }
                                    }

                                    override fun onDetachedFromWindow() {
                                        entrance?.cancel()
                                        super.onDetachedFromWindow()
                                    }

                                    override fun onDraw(canvas: Canvas) {
                                        qr.draw(canvas, width.toFloat(), fraction)
                                    }
                                }, LinearLayout.LayoutParams(300, 300))
                            }
                            addView(TextView(activity).apply { text = trace })
                        }
                        /* Selectable text and the scroll view are focusable on TV, and a D-pad that
                           lands in them never reaches the dialog buttons. The trace stays readable;
                           only the buttons take focus. */
                        val body = ScrollView(activity).apply {
                            isFocusable = false
                            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                            addView(content)
                        }
                        val dialog = AlertDialog.Builder(activity).setTitle("崩溃诊断")
                            .setView(body)
                            .setPositiveButton("关闭并清除") { _, _ -> file.delete() }
                            .setNegativeButton("稍后处理") { _, _ -> }
                            .setOnDismissListener {
                                runCatching { reportServer?.close() }
                                showing = false
                            }
                            .create()
                        /* The platform dialog leaves focus on the window, so the remote has nothing
                           to select until one button claims it. */
                        dialog.setOnShowListener {
                            dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.requestFocus()
                        }
                        dialog.show()
                    }
                }
            }
            override fun onActivityCreated(activity: Activity, state: Bundle?) {}
            override fun onActivityStarted(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }
}
