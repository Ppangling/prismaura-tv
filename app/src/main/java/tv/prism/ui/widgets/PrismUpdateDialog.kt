package tv.prism.ui.widgets

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import kotlinx.coroutines.launch
import tv.prism.BuildConfig
import tv.prism.remote.qrCodeBitmap
import tv.prism.ui.LocalDeviceProfile
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.requestKeyboardModeIfRemote
import tv.prism.ui.shouldSuppressAutoFocus
import tv.prism.updates.AppUpdateState

/** Remote-friendly release notes; downloaded content is never rendered as active HTML. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AppUpdateDialog(
    state: AppUpdateState,
    fallbackPage: String,
    onCheck: () -> Unit,
    onDownload: () -> Unit,
    onInstall: () -> Unit,
    onCancel: () -> Unit,
    onSkip: () -> Unit,
    onDismiss: () -> Unit,
) {
    val c = LocalPrismColors.current
    val focus = remember { FocusRequester() }
    val notesFocus = remember { FocusRequester() }
    val closeFocus = remember { FocusRequester() }
    var showQr by remember { mutableStateOf(false) }
    val release = state.release
    val scroll = rememberScrollState()
    val qrScroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    val toNotes = Modifier.focusProperties { up = if (release != null) notesFocus else closeFocus }
    PrismDialog(
        onDismissRequest = {
            if (showQr) showQr = false else {
                if (state.busy) onCancel()
                onDismiss()
            }
        },
    ) {
        ApplyPrismDialogWindow()
        val reveal = rememberPrismDialogReveal()
        val deviceProfile = LocalDeviceProfile.current
        val viewport = LocalPrismViewport.current
        val inputMode = LocalInputModeManager.current
        val view = LocalView.current
        val windowFocused = LocalWindowInfo.current.isWindowFocused
        var didInitialFocus by remember { mutableStateOf(false) }
        var dialogHasFocus by remember { mutableStateOf(false) }
        var lastShowQr by remember { mutableStateOf(showQr) }
        LaunchedEffect(state.checking, state.downloading, state.ready, showQr, windowFocused) {
            if (!windowFocused) return@LaunchedEffect
            val qrChanged = lastShowQr != showQr
            lastShowQr = showQr
            inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
            if (shouldSuppressAutoFocus(deviceProfile, inputMode, view.isInTouchMode)) return@LaunchedEffect
            if (!didInitialFocus || qrChanged) {
                didInitialFocus = true
                repeat(4) {
                    if (runCatching { focus.requestFocus() }.getOrDefault(false)) return@LaunchedEffect
                    withFrameNanos { }
                    inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
                    if (shouldSuppressAutoFocus(deviceProfile, inputMode, view.isInTouchMode)) return@LaunchedEffect
                }
            } else if (!dialogHasFocus) {
                if (!runCatching { focus.requestFocus() }.getOrDefault(false)) {
                    withFrameNanos { }
                    inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
                    if (!shouldSuppressAutoFocus(deviceProfile, inputMode, view.isInTouchMode) && !dialogHasFocus) {
                        runCatching { focus.requestFocus() }
                    }
                }
            } else {
                withFrameNanos { }
                inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
                if (!shouldSuppressAutoFocus(deviceProfile, inputMode, view.isInTouchMode) && !dialogHasFocus) {
                    runCatching { focus.requestFocus() }
                }
            }
        }
        val compactBody = viewport.isCompactBody
        val shortDialog = viewport.isShortHeight
        val dialogPad = if (compactBody || shortDialog) 18.dp else 24.dp
        val shape = RoundedCornerShape(20.dp)
        Column(
            Modifier.padding(horizontal = 16.dp)
                .widthIn(max = 680.dp)
                .fillMaxWidth()
                .heightIn(max = minOf(510.dp, (viewport.availableHeight - 16.dp).coerceAtLeast(140.dp)))
                .onFocusChanged { dialogHasFocus = it.hasFocus }
                .prismDialogMotion { reveal.value }
                .prismOpticalSurface(shape, c, isDialog = true)
                .padding(dialogPad),
            verticalArrangement = Arrangement.spacedBy(if (shortDialog) 10.dp else 12.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        if (release != null) "PrismAura ${release.tag}" else "检查更新",
                        color = c.foreground,
                        fontSize = if (viewport.isCompactWidth) 18.sp else 20.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "当前 ${BuildConfig.VERSION_NAME}" +
                            (release?.let { " · ${updateSize(it.size)} · ${it.source}" } ?: ""),
                        color = c.muted,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                AuraIconButton(
                    "close",
                    "关闭",
                    {
                        if (state.busy) onCancel()
                        onDismiss()
                    },
                    Modifier.focusRequester(closeFocus).focusProperties {
                        down = if (!showQr && release != null) notesFocus else focus
                    },
                )
            }
            if (showQr) {
                val url = release?.pageUrl ?: fallbackPage
                val bitmap = remember(url) { runCatching { qrCodeBitmap(url) }.getOrNull() }
                val qrSize = when {
                    compactBody -> if (shortDialog) 128.dp else 152.dp
                    shortDialog -> 124.dp
                    else -> 175.dp
                }
                val installHint = if (deviceProfile.isTv) {
                    "电视下载失败时，可换用手机网络下载 APK，再通过 U 盘或局域网工具安装到电视。"
                } else {
                    "当前设备下载失败时，可换用手机扫码打开页面，或换用浏览器下载并安装更新。"
                }
                val qrDetails = @Composable { mod: Modifier ->
                    Column(mod, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("用手机打开下载页", color = c.foreground, fontSize = if (compactBody) 16.sp else 18.sp)
                        Text(installHint, color = c.muted, fontSize = 13.sp, lineHeight = 19.sp)
                        Text(url, color = c.muted, fontSize = 10.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            PrismAction(
                                "返回更新说明",
                                { showQr = false },
                                Modifier.focusRequester(focus).focusProperties { up = closeFocus },
                                compact = viewport.isCompactWidth,
                            )
                        }
                    }
                }
                if (compactBody) {
                    Column(
                        Modifier.fillMaxWidth()
                            .weight(1f, fill = false)
                            .viewportScrollFade(qrScroll)
                            .verticalScroll(qrScroll),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        if (bitmap != null) {
                            Image(
                                bitmap.asImageBitmap(),
                                contentDescription = "手机下载页面二维码",
                                modifier = Modifier.size(qrSize),
                            )
                        }
                        qrDetails(Modifier.fillMaxWidth())
                    }
                } else {
                    Row(
                        Modifier.fillMaxWidth()
                            .weight(1f, fill = false)
                            .viewportScrollFade(qrScroll)
                            .verticalScroll(qrScroll),
                        horizontalArrangement = Arrangement.spacedBy(20.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (bitmap != null) {
                            Image(
                                bitmap.asImageBitmap(),
                                contentDescription = "手机下载页面二维码",
                                modifier = Modifier.size(qrSize),
                            )
                        }
                        qrDetails(Modifier.weight(1f))
                    }
                }
            } else {
                if (release != null) {
                    val blocks = remember(release.notes) { parseReleaseNoteBlocks(release.notes) }
                    Box(
                        Modifier.fillMaxWidth()
                            .heightIn(min = if (shortDialog) 56.dp else 84.dp, max = 230.dp)
                            .weight(1f, fill = false)
                            .focusRequester(notesFocus)
                            .focusProperties {
                                up = closeFocus; down = focus; left = focus; right = focus
                            }
                            .auraFocus(scale = 1f)
                            .onPreviewKeyEvent { event ->
                                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                val delta = when (event.key) {
                                    Key.DirectionDown -> 90f
                                    Key.DirectionUp -> -90f
                                    else -> return@onPreviewKeyEvent false
                                }
                                if ((delta > 0 && scroll.canScrollForward) || (delta < 0 && scroll.canScrollBackward)) {
                                    scope.launch { scroll.scrollTo((scroll.value + delta.toInt()).coerceIn(0, scroll.maxValue)) }
                                    true
                                } else false
                            }
                            .focusable(),
                    ) {
                        ReleaseNotesBody(
                            blocks,
                            Modifier.fillMaxWidth()
                                .viewportScrollFade(scroll)
                                .verticalScroll(scroll)
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                        )
                    }
                }
                Text(state.message, color = c.muted, fontSize = 12.sp, maxLines = if (shortDialog) 2 else 3, overflow = TextOverflow.Ellipsis)
                if (state.downloading) {
                    val fraction = if (state.total > 0) (state.received.toFloat() / state.total).coerceIn(0f, 1f) else 0f
                    Box(Modifier.fillMaxWidth().height(5.dp).background(c.line)) {
                        Box(Modifier.fillMaxWidth(fraction).fillMaxHeight().background(c.accent))
                    }
                    Text(
                        if (state.total > 0) "${(fraction * 100).toInt()}% · ${updateSize(state.received)} / ${updateSize(state.total)}"
                        else "已下载 ${updateSize(state.received)}",
                        color = c.muted,
                        fontSize = 12.sp,
                    )
                }
                val compactBtn = viewport.isCompactWidth
                FlowRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val primaryLabel = when {
                        state.busy -> if (state.downloading) "取消下载" else "取消检查"
                        state.ready != null -> "安装更新"
                        release != null -> if (state.downloadFailed) "重试下载" else "下载更新"
                        else -> "重新检查"
                    }
                    val primaryAction: () -> Unit = when {
                        state.busy -> onCancel
                        state.ready != null -> onInstall
                        release != null -> onDownload
                        else -> onCheck
                    }
                    PrismAction(
                        primaryLabel,
                        primaryAction,
                        Modifier.focusRequester(focus).then(toNotes),
                        primary = !state.busy,
                        compact = compactBtn,
                    )
                    if (!state.busy) {
                        PrismAction("稍后", onDismiss, toNotes, compact = compactBtn)
                        if (release != null) PrismAction("跳过此版本", onSkip, toNotes, compact = compactBtn)
                        if (!deviceProfile.isHandset) {
                            PrismAction("手机下载", { showQr = true }, toNotes, icon = "qr", compact = compactBtn)
                        }
                    }
                }
            }
        }
    }
}

private fun updateSize(bytes: Long) = java.lang.String.format(java.util.Locale.US, "%.1f MiB", bytes / (1024.0 * 1024.0))

internal enum class ReleaseAlertKind(val label: String) {
    IMPORTANT("重要提示"),
    NOTE("说明"),
    TIP("小贴士"),
    WARNING("注意"),
    CAUTION("警示");

    fun tint(c: PrismColors): Color {
        val light = c.panel.luminance() > .5f
        return when (this) {
            IMPORTANT -> c.accent
            NOTE -> if (light) Color(0xFF2B6CB0) else Color(0xFF8AB4F8)
            TIP -> if (light) Color(0xFF2F7D4E) else Color(0xFF81C995)
            WARNING -> if (light) Color(0xFF9C6214) else Color(0xFFE6B566)
            CAUTION -> c.danger
        }
    }
}

internal sealed class ReleaseNoteBlock {
    data class Heading(val text: String, val level: Int) : ReleaseNoteBlock()
    data class Alert(val kind: ReleaseAlertKind, val lines: List<String>) : ReleaseNoteBlock()
    data class Quote(val lines: List<String>) : ReleaseNoteBlock()
    data class Bullet(val text: String) : ReleaseNoteBlock()
    data class Paragraph(val text: String) : ReleaseNoteBlock()
}

private val GITHUB_ALERT_TAG = Regex("^\\[!(NOTE|TIP|IMPORTANT|WARNING|CAUTION)]$", RegexOption.IGNORE_CASE)
private val HEADING_PREFIX = Regex("^(#{1,6})\\s+(.+)$")
private val BULLET_PREFIX = Regex("^(?:[-*+]|\\d+[.)])\\s+(.+)$")
private val QUOTE_PREFIX = Regex("^(?:>\\s*)+")
private val IMAGE_MD = Regex("!\\[[^]]*]\\([^)]*\\)")
private val LINK_MD = Regex("\\[([^]]+)]\\([^)]*\\)")
private val BARE_URL = Regex("https?://[^\\s)）\\]】>]+")
private const val EMPTY_NOTES_FALLBACK = "此版本未提供更新说明，可在手机下载页面查看发布信息。"

internal fun parseReleaseNoteBlocks(raw: String): List<ReleaseNoteBlock> {
    val lines = raw.lines()
    val blocks = mutableListOf<ReleaseNoteBlock>()
    var i = 0
    while (i < lines.size) {
        val trimmed = lines[i].trim()
        if (trimmed.isEmpty() || trimmed.startsWith("<")) {
            i++
            continue
        }
        if (trimmed.startsWith(">")) {
            val quoted = mutableListOf<String>()
            while (i < lines.size && lines[i].trim().startsWith(">")) {
                quoted += lines[i].trim().replace(QUOTE_PREFIX, "").trim()
                i++
            }
            val firstNonBlank = quoted.indexOfFirst { it.isNotEmpty() }
            if (firstNonBlank >= 0) {
                val alertMatch = GITHUB_ALERT_TAG.matchEntire(quoted[firstNonBlank])
                if (alertMatch != null) {
                    val kind = runCatching {
                        ReleaseAlertKind.valueOf(alertMatch.groupValues[1].uppercase())
                    }.getOrDefault(ReleaseAlertKind.NOTE)
                    val body = quoted.drop(firstNonBlank + 1).filter { it.isNotEmpty() && !it.startsWith("<") }
                    if (body.isNotEmpty()) blocks += ReleaseNoteBlock.Alert(kind, body)
                } else {
                    val body = quoted.filter { it.isNotEmpty() && !it.startsWith("<") }
                    if (body.isNotEmpty()) blocks += ReleaseNoteBlock.Quote(body)
                }
            }
            continue
        }
        val heading = HEADING_PREFIX.matchEntire(trimmed)
        if (heading != null) {
            blocks += ReleaseNoteBlock.Heading(heading.groupValues[2].trim(), heading.groupValues[1].length)
            i++
            continue
        }
        val bullet = BULLET_PREFIX.matchEntire(trimmed)
        if (bullet != null) {
            blocks += ReleaseNoteBlock.Bullet(bullet.groupValues[1].trim())
            i++
            continue
        }
        blocks += ReleaseNoteBlock.Paragraph(trimmed)
        i++
    }
    return blocks.ifEmpty { listOf(ReleaseNoteBlock.Paragraph(EMPTY_NOTES_FALLBACK)) }
}

private const val OPENING_CODE_PUNCT = "(（[【「『《\"'/"
private const val CLOSING_CODE_PUNCT = ")）]】」』》，。、：；！？\"'/"

private fun sanitizeOutsideCode(segment: String): String = segment
    .replace(IMAGE_MD, "")
    .replace(LINK_MD, "$1")
    .replace(BARE_URL, "")
    .replace(Regex("[ \\t]{2,}"), " ")

private fun sanitizeInlineMarkdown(raw: String): String {
    if (!raw.contains('`')) return sanitizeOutsideCode(raw).trim()
    val sb = StringBuilder(raw.length)
    var i = 0
    while (i < raw.length) {
        val tick = raw.indexOf('`', i)
        if (tick < 0) {
            sb.append(sanitizeOutsideCode(raw.substring(i)))
            break
        }
        sb.append(sanitizeOutsideCode(raw.substring(i, tick)))
        val end = raw.indexOf('`', tick + 1)
        if (end > tick) {
            sb.append(raw, tick, end + 1)
            i = end + 1
        } else {
            sb.append('`')
            i = tick + 1
        }
    }
    return sb.toString().trim()
}

private fun findNextBoldOutsideCode(text: String, fromIndex: Int): Int {
    var i = fromIndex
    while (i < text.length) {
        when {
            text.startsWith("**", i) -> return i
            text[i] == '`' -> {
                val close = text.indexOf('`', i + 1)
                i = if (close > i) close + 1 else i + 1
            }
            else -> i++
        }
    }
    return -1
}

private fun AnnotatedString.Builder.appendCodeAndText(
    fullText: String,
    start: Int,
    endExclusive: Int,
    c: PrismColors,
    codeColor: Color,
) {
    var i = start
    while (i < endExclusive) {
        if (fullText[i] == '`') {
            val close = fullText.indexOf('`', i + 1)
            if (close in (i + 2) until endExclusive) {
                val prev = if (i > 0) fullText[i - 1] else ' '
                val next = if (close + 1 < fullText.length) fullText[close + 1] else ' '
                val padLeft = if (prev.isWhitespace() || prev in OPENING_CODE_PUNCT) "" else "\u00A0"
                val padRight = if (next.isWhitespace() || next in CLOSING_CODE_PUNCT) "" else "\u00A0"
                withStyle(
                    SpanStyle(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        color = codeColor,
                        background = c.foreground.copy(alpha = .09f),
                    ),
                ) {
                    append("$padLeft${fullText.substring(i + 1, close)}$padRight")
                }
                i = close + 1
                continue
            }
        }
        val nextTick = fullText.indexOf('`', i + 1).let { if (it < 0 || it >= endExclusive) endExclusive else it }
        append(fullText.substring(i, nextTick))
        i = nextTick
    }
}

internal fun buildNoteInlineText(raw: String, c: PrismColors, boldColor: Color = c.foreground): AnnotatedString {
    val cleaned = sanitizeInlineMarkdown(raw)
    return buildAnnotatedString {
        var i = 0
        while (i < cleaned.length) {
            if (cleaned.startsWith("**", i)) {
                val end = findNextBoldOutsideCode(cleaned, i + 2)
                if (end > i + 2) {
                    withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = boldColor)) {
                        appendCodeAndText(cleaned, i + 2, end, c, boldColor)
                    }
                    i = end + 2
                    continue
                }
                append("**")
                i += 2
            } else {
                val nextBold = findNextBoldOutsideCode(cleaned, i).let { if (it < 0) cleaned.length else it }
                appendCodeAndText(cleaned, i, nextBold, c, c.foreground)
                i = nextBold
            }
        }
    }
}

@Composable
private fun ReleaseNotesBody(blocks: List<ReleaseNoteBlock>, modifier: Modifier = Modifier) {
    val c = LocalPrismColors.current
    val bodyColor = c.foreground.copy(alpha = .86f)
    val renderedBlocks = remember(blocks, c) {
        blocks.map { block ->
            when (block) {
                is ReleaseNoteBlock.Alert -> block to block.lines.map { buildNoteInlineText(it, c) }
                is ReleaseNoteBlock.Quote -> block to block.lines.map { buildNoteInlineText(it, c) }
                is ReleaseNoteBlock.Heading -> block to listOf(buildNoteInlineText(block.text, c))
                is ReleaseNoteBlock.Bullet -> block to listOf(buildNoteInlineText(block.text, c))
                is ReleaseNoteBlock.Paragraph -> block to listOf(buildNoteInlineText(block.text, c))
            }
        }
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(7.dp)) {
        renderedBlocks.forEachIndexed { index, (block, inlineTexts) ->
            when (block) {
                is ReleaseNoteBlock.Alert -> {
                    val tint = block.kind.tint(c)
                    val cardShape = RoundedCornerShape(10.dp)
                    Row(
                        Modifier.fillMaxWidth()
                            .height(IntrinsicSize.Min)
                            .clip(cardShape)
                            .background(tint.copy(alpha = .10f))
                            .border(1.dp, tint.copy(alpha = .28f), cardShape)
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(
                            Modifier.width(3.dp)
                                .fillMaxHeight()
                                .clip(RoundedCornerShape(2.dp))
                                .background(tint),
                        )
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                block.kind.label,
                                color = tint,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            inlineTexts.forEach { line ->
                                Text(
                                    line,
                                    color = c.foreground.copy(alpha = .92f),
                                    fontSize = 13.sp,
                                    lineHeight = 19.sp,
                                )
                            }
                        }
                    }
                }
                is ReleaseNoteBlock.Quote -> {
                    Row(
                        Modifier.fillMaxWidth().height(IntrinsicSize.Min).padding(vertical = 2.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(
                            Modifier.width(2.dp)
                                .fillMaxHeight()
                                .background(c.line, RoundedCornerShape(1.dp)),
                        )
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            inlineTexts.forEach { line ->
                                Text(
                                    line,
                                    color = c.muted,
                                    fontSize = 13.sp,
                                    lineHeight = 19.sp,
                                )
                            }
                        }
                    }
                }
                is ReleaseNoteBlock.Heading -> {
                    Text(
                        inlineTexts.first(),
                        color = c.foreground,
                        fontSize = if (block.level <= 2) 15.sp else 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(top = if (index > 0) 6.dp else 0.dp),
                    )
                }
                is ReleaseNoteBlock.Bullet -> {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Text(
                            "•",
                            color = c.accent.copy(alpha = .88f),
                            fontSize = 13.sp,
                            lineHeight = 19.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            inlineTexts.first(),
                            color = bodyColor,
                            fontSize = 13.sp,
                            lineHeight = 19.sp,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                is ReleaseNoteBlock.Paragraph -> {
                    Text(
                        inlineTexts.first(),
                        color = bodyColor,
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                    )
                }
            }
        }
    }
}

internal fun readableNotes(raw: String): String = raw.lineSequence().map { line ->
    sanitizeInlineMarkdown(
        line.trim()
            .replace(QUOTE_PREFIX, "")
            .replace(Regex("^#{1,6}\\s+"), ""),
    )
        .replace("**", "")
        .replace("`", "")
}.filterNot { it.startsWith("<") || GITHUB_ALERT_TAG.matches(it) }
    .joinToString("\n")
    .replace(Regex("\n{3,}"), "\n\n")
    .trim()
    .ifBlank { EMPTY_NOTES_FALLBACK }
