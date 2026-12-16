// Injected into the isolated viewport fixture in a temporary build only.
    @Test
    fun captureShowcase() = runBlocking<Unit> {
        val assets = instrumentation.context.assets
        fun read(name: String) = assets.open("showcase/$name").use { it.readBytes() }
        val catalog = JSONObject(read("catalog.json").decodeToString())
        val records = catalog.getJSONArray("records")
        val plugin = read("plugin.js").decodeToString()
        val art = (0 until records.length()).associate { n ->
            val name = if (n == 0) "0.webp" else "$n.png"
            "/$name" to read(name)
        }
        val server = okhttp3.mockwebserver.MockWebServer()
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): okhttp3.mockwebserver.MockResponse {
                val path = request.requestUrl?.encodedPath
                val bytes = art[path] ?: return okhttp3.mockwebserver.MockResponse().setResponseCode(404)
                return okhttp3.mockwebserver.MockResponse()
                    .setHeader("Content-Type", if (path == "/0.webp") "image/webp" else "image/png")
                    .setBody(okio.Buffer().write(bytes))
            }
        }
        server.start(java.net.InetAddress.getByName("127.0.0.1"), 0)
        val base = "http://127.0.0.1:${server.port}/"
        catalog.put("base", base)
        lateinit var songs: List<Song>
        val host = launchIsolated { plugins, library, storage ->
            val platforms = catalog.getJSONArray("platforms")
            for (i in 0 until platforms.length()) {
                val source = plugin.replace("DEMO_DATA", catalog.put("source", i).toString())
                val result = plugins.importSource(source)
                check(!result.failed) { result.message }
                val item = plugins.state.value.plugins.first { it.name == platforms.getString(i) }
                if (i < 2) plugins.fetchAccountInfo(item, storage)
            }
            val sources = plugins.state.value.plugins
            songs = (0 until records.length()).map { n ->
                val record = records.getJSONArray(n)
                val source = sources[n % sources.size]
                Song(source.id, JSONObject()
                    .put("id", n.toString()).put("title", record.getString(0))
                    .put("artist", record.getString(1)).put("album", record.getString(2))
                    .put("duration", if (n == 0) 201 else 180 + n * 11)
                    .put("artwork", base + if (n == 0) "0.webp" else "$n.png"), source.name)
            }
            for (song in songs.reversed()) {
                library.toggleFavorite(song)
                library.record(song)
                library.recordListen(song, System.currentTimeMillis())
            }
            listOf("夜色与钢琴", "公路放映厅", "周末的爵士", "海边散步").forEachIndexed { i, title ->
                library.create(title, songs.drop(i))
            }
        }
        try {
            val activity = host.activity
            val plugins = host.plugins.state.value.plugins
            val song = songs.first()
            val line = "细雨漫漫飘落大地"
            val lyrics = listOf(
                LyricLine(10_000L, "微风吹着浮云"),
                LyricLine(14_000L, line, words = line.mapIndexed { i, ch ->
                    tv.prism.lyrics.LyricWord(14000L + i * 500, ch.toString(), 14500L + i * 500)
                }),
                LyricLine(20_000L, "淋着我"),
                LyricLine(24_000L, "看这世界多么美丽"),
            )
            var spec by mutableStateOf(canonicalSpecs[0])
            var overlay by mutableStateOf("")
            var scale = 2f
            val clock = mutableLongStateOf(16_000L)
            instrumentation.runOnMainSync {
                activity.reduceMotion = true
                activity.queue = songs
                activity.queueIndex = 0
                activity.durationMs = 201_000L
                activity.positionMs = clock.longValue
                activity.playbackPhase = PlaybackPhase.Ready
                activity.streamFormat = "FLAC · 24-bit · 96 kHz"
                activity.streamSeekable = true
                activity.lyrics = lyrics
                activity.lyricStatus = LyricStatus.Ready
                activity.setContent {
                    val frame = spec
                    val bounds = activity.window.decorView
                    scale = minOf(bounds.width / frame.width.value, bounds.height / frame.height.value).coerceAtLeast(1f)
                    val density = Density(scale, 1f)
                    val viewport = computePrismViewport(frame.width, frame.height, fontScale = 1f,
                        isTv = frame.profile.isTv, isHandset = frame.profile.isHandset,
                        touchFirst = frame.profile.touchFirst)
                    val focus = remember { FocusRequester() }
                    CompositionLocalProvider(
                        LocalDensity provides density,
                        LocalPrismDensity provides density,
                        LocalDeviceProfile provides frame.profile,
                        LocalPrismViewport provides viewport,
                        LocalPrismColors provides prismColors("gold"),
                    ) {
                        Box(Modifier.size(frame.width, frame.height)) {
                            when (overlay) {
                                "vinyl", "architect", "poster" -> AmbientGallery(
                                    song = song, lyrics = lyrics, lyricStatus = LyricStatus.Ready,
                                    active = 1, clock = clock, duration = 201_000L, playing = true,
                                    phase = PlaybackPhase.Ready, level = 0, barVisible = false,
                                    motion = true, focus = focus, onPlay = {}, onInteraction = {},
                                    seekHint = "", message = "", canSeek = true, oledPixelShift = false,
                                    showQuietBack = false, galleryStyle = overlay,
                                )
                                "immersion" -> Immersion(
                                    song = song, lyrics = lyrics, lyricStatus = LyricStatus.Ready,
                                    showLyricPane = true, clock = clock, lyricClock = clock,
                                    duration = 201_000L, active = 1, sizes = lyricSizes("标准", immersion = true),
                                    subLyrics = true, playing = true, phase = PlaybackPhase.Ready, level = 0,
                                    barVisible = false, motion = true, focus = focus, onPlay = {},
                                    onInteraction = {}, seekHint = "", message = "", canSeek = true,
                                    oledPixelShift = false, showQuietBack = false,
                                )
                                else -> with(activity) { PrismApp() }
                            }
                            if (overlay == "lyrics") {
                                val lookup = remember { LyricSearch(activity, song, plugins) }
                                tv.prism.ui.playback.LyricSearchDialog(lookup, {}, {})
                            }
                            if (overlay == "alternates") {
                                tv.prism.ui.playback.OtherSourcesDialog(
                                    original = song, sources = plugins.filter { it.id != song.pluginId },
                                    plugins = host.plugins, favoriteKeys = emptySet(), onDismiss = {}, onPlay = {},
                                )
                            }
                        }
                    }
                }
            }
            val output = File(targetContext.cacheDir, "showcase").apply { mkdirs() }
            suspend fun take(name: String, waitFor: String = "", setup: MainActivity.() -> Unit = {}) {
                instrumentation.runOnMainSync {
                    activity.status = ""
                    activity.setup()
                }
                if (waitFor.isNotEmpty()) await(name, 18000L) { findNodeContaining(waitFor) }
                // Let cover fetches and the player entrance finish even on software-rendered AVDs.
                delay(if (name in setOf("player", "quiet", "car")) 4200L else 2200L)
                instrumentation.waitForIdleSync()
                val screen = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
                val image = android.graphics.Bitmap.createBitmap(screen, 0, 0,
                    (spec.width.value * scale).toInt(), (spec.height.value * scale).toInt())
                File(output, "$name.webp").outputStream().use {
                    check(image.compress(android.graphics.Bitmap.CompressFormat.WEBP_LOSSY, 95, it))
                }
                image.recycle()
                screen.recycle()
            }
            suspend fun record(name: String) {
                val recording = instrumentation.uiAutomation.executeShellCommand(
                    "screenrecord --size 1280x720 --time-limit 7 /data/local/tmp/$name.mp4"
                )
                val start = SystemClock.elapsedRealtime()
                repeat(175) {
                    val time = 16_000L + SystemClock.elapsedRealtime() - start
                    instrumentation.runOnMainSync {
                        clock.longValue = time
                        activity.positionMs = time
                    }
                    delay(40)
                }
                android.os.ParcelFileDescriptor.AutoCloseInputStream(recording).use { it.readBytes() }
                instrumentation.runOnMainSync {
                    clock.longValue = 16_000L
                    activity.positionMs = clock.longValue
                }
            }
            suspend fun click(label: String) {
                val item = await(label) { findNodeContaining(label) }
                val button = generateSequence(item) { it.parent }.first { it.isClickable }
                check(button.performAction(AccessibilityNodeInfo.ACTION_CLICK)) { label }
            }
            delay(3000)
            take("home", "极光电台") { page = "home" }
            take("radio") { ActiveQueue.radio = true }
            take("queue") { queueOpen = true }
            take("discover") {
                queueOpen = false
                ActiveQueue.radio = false
                page = "discover"
            }
            click("我的")
            take("library", "城市夜航") {
                libraryViewModel.open("favorites")
            }
            click("云端")
            take("cloud", "私人雷达")
            click("设置")
            take("sources", "已安装音源") { settingsViewModel.open("音源") }
            click("外观与护屏")
            take("settings", "氛围画框")
            take("search") {
                page = "search"
                searchViewModel.setType("music")
                searchViewModel.setTerm("微风细雨")
                searchViewModel.setPage(SearchResultsPage(songs = plugins.mapIndexed { i, src ->
                    Song(src.id, JSONObject(song.data.toString()).put("id", "live$i")
                        .put("title", listOf(song.title, "微风细雨", "微风细雨 (现场版)")[i]), src.name)
                }))
            }
            take("player") { playerOpen = true }
            take("alternates", "星河音乐") { overlay = "alternates" }
            instrumentation.runOnMainSync { overlay = "lyrics" }
            await("lyrics") { findNodeContaining("搜索歌词") }
            delay(500)
            instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_DPAD_CENTER)
            take("lyrics", "选择与当前录音匹配的版本")
            take("quiet") {
                overlay = ""
                reduceMotion = false
                queueIndex = 3
                playing = true
                this.lyrics = emptyList()
                lyricStatus = LyricStatus.Empty("纯音乐")
            }
            record("quiet")
            instrumentation.runOnMainSync {
                activity.playing = false
                activity.reduceMotion = true
                activity.queueIndex = 0
                activity.lyrics = lyrics
                activity.lyricStatus = LyricStatus.Ready
            }
            for (style in listOf("immersion", "architect", "poster", "vinyl")) take(style) { overlay = style }
            record("vinyl")
            instrumentation.setInTouchMode(true)
            take("car") { spec = canonicalSpecs[4]; overlay = ""; playerOpen = true }
            take("tablet") { spec = canonicalSpecs[1].copy(height = 640.dp) }
            take("phone") { spec = canonicalSpecs[2].copy(height = 730.dp) }
        } finally {
            host.close()
            server.shutdown()
        }
    }
