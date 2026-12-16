package tv.prism.ui.widgets

import android.os.Build
import android.os.SystemClock
import android.view.WindowManager
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.os.ConfigurationCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.tv.material3.Text
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.function.Consumer
import kotlin.math.PI
import kotlin.math.cos
import tv.prism.ui.LocalDeviceProfile
import tv.prism.ui.LocalPrismDensity
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.computePrismViewport

@Composable
fun Modifier.prismSafeDrawingPadding(
    sides: WindowInsetsSides = WindowInsetsSides.Horizontal + WindowInsetsSides.Vertical,
    includeIme: Boolean = false,
): Modifier {
    if (LocalDeviceProfile.current.isTv) return this
    // Filter system bars / cutouts by requested [sides] first so bottom sheets requesting
    // `sides = Top + Horizontal, includeIme = true` still receive the bottom IME inset.
    val base = WindowInsets.systemBars.union(WindowInsets.displayCutout).only(sides)
    val insets = if (includeIme) base.union(WindowInsets.ime) else base
    return this.windowInsetsPadding(insets)
}

/** Bottom navigation-bar inset for bottom sheets that collapses to 0 once the IME lifts the sheet. */
@Composable
internal fun Modifier.prismBottomSheetInset(): Modifier {
    if (LocalDeviceProfile.current.isTv) return this
    val bottomWithoutIme = WindowInsets.systemBars
        .union(WindowInsets.displayCutout)
        .exclude(WindowInsets.ime)
        .only(WindowInsetsSides.Bottom)
    return this.windowInsetsPadding(bottomWithoutIme)
}

@Composable
internal fun PrismDialog(
    onDismissRequest: () -> Unit,
    applyEdgeInsets: Boolean = true,
    content: @Composable () -> Unit,
) {
    val prismDensity = LocalPrismDensity.current
    val deviceProfile = LocalDeviceProfile.current
    val isTv = deviceProfile.isTv
    val parentViewport = LocalPrismViewport.current
    val latestOnDismiss by rememberUpdatedState(onDismissRequest)
    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = isTv,
        ),
    ) {
        val body: @Composable () -> Unit = {
            val dialogDensity = LocalDensity.current
            val dialogView = LocalView.current
            var dialogSafeSizePx by remember { mutableStateOf(IntSize.Zero) }
            val dialogImeOpen = WindowInsets.ime.getBottom(dialogDensity) > 0 ||
                ViewCompat.getRootWindowInsets(dialogView)?.isVisible(WindowInsetsCompat.Type.ime()) == true
            val dialogViewport = remember(
                dialogSafeSizePx,
                dialogDensity,
                dialogImeOpen,
                parentViewport,
                deviceProfile,
            ) {
                if (dialogSafeSizePx.width > 0 && dialogSafeSizePx.height > 0) {
                    val measuredW = with(dialogDensity) { dialogSafeSizePx.width.toDp() }
                    val measuredH = with(dialogDensity) { dialogSafeSizePx.height.toDp() }
                    computePrismViewport(
                        windowWidth = measuredW,
                        windowHeight = maxOf(parentViewport.windowHeight, measuredH),
                        availableHeight = measuredH,
                        defaultPagePaddingX = PrismPagePadding,
                        fontScale = dialogDensity.fontScale,
                        imeOpen = dialogImeOpen,
                        isTv = deviceProfile.isTv,
                        isHandset = deviceProfile.isHandset,
                        touchFirst = deviceProfile.touchFirst,
                    )
                } else {
                    parentViewport.copy(imeOpen = parentViewport.imeOpen || dialogImeOpen)
                }
            }
            val scrimModifier = Modifier.fillMaxSize()
                .trackPointerHoverGate()
                .then(if (applyEdgeInsets && !isTv) Modifier.prismSafeDrawingPadding(includeIme = true) else Modifier)
                .onSizeChanged { size ->
                    if (size.width > 0 && size.height > 0 && size != dialogSafeSizePx) {
                        dialogSafeSizePx = size
                    }
                }
                .then(
                    if (applyEdgeInsets) Modifier.pointerInput(Unit) { detectTapGestures { latestOnDismiss() } }
                    else Modifier
                )
            CompositionLocalProvider(LocalPrismViewport provides dialogViewport) {
                Box(scrimModifier, contentAlignment = Alignment.Center) {
                    content()
                }
            }
        }
        if (prismDensity != null) {
            CompositionLocalProvider(LocalDensity provides prismDensity, content = body)
        } else {
            body()
        }
    }
}

@Composable
internal fun ApplyPrismDialogWindow(
    dimAmount: Float? = null,
    blurRadius: Int = 12,
    allowBlur: Boolean = true,
) {
    val view = LocalView.current
    val tier = LocalAuraVisualTier.current
    val isTv = LocalDeviceProfile.current.isTv
    val enableBlur = allowBlur && tier == AuraVisualTier.Rich && Build.VERSION.SDK_INT >= 31
    DisposableEffect(view, dimAmount, blurRadius, enableBlur, isTv) {
        val window = (view.parent as? DialogWindowProvider)?.window
        val original = window?.attributes?.let { WindowManager.LayoutParams().apply { copyFrom(it) } }
        if (!isTv && window != null) {
            @Suppress("DEPRECATION")
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        window?.setWindowAnimations(0)
        window?.setDimAmount(dimAmount ?: .52f)
        val manager = if (enableBlur) view.context.getSystemService(WindowManager::class.java) else null
        val listener = if (enableBlur && window != null && manager != null && Build.VERSION.SDK_INT >= 31) {
            Consumer<Boolean> { enabled ->
                if (enabled) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                    window.attributes = window.attributes.apply { blurBehindRadius = blurRadius }
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                }
                window.setDimAmount(dimAmount ?: if (enabled) .32f else .52f)
            }.also { manager.addCrossWindowBlurEnabledListener(it) }
        } else null
        onDispose {
            if (Build.VERSION.SDK_INT >= 31 && listener != null && manager != null) {
                manager.removeCrossWindowBlurEnabledListener(listener)
            }
            if (original != null) window?.attributes = original
        }
    }
}

@Composable
internal fun rememberPrismDialogReveal(): State<Float> {
    val motion = LocalAuraMotion.current
    val tier = LocalAuraVisualTier.current
    val animate = motion && tier != AuraVisualTier.Lite
    val reveal = remember { Animatable(if (animate) 0f else 1f) }
    LaunchedEffect(animate) {
        if (animate && reveal.value < 1f) {
            reveal.animateTo(1f, tween(180, easing = FastOutSlowInEasing))
        } else {
            reveal.snapTo(1f)
        }
    }
    return reveal.asState()
}

internal fun Modifier.prismDialogMotion(progress: Float): Modifier = graphicsLayer {
    alpha = progress
    val s = .97f + .03f * progress
    scaleX = s
    scaleY = s
}

@Composable
internal fun Modifier.prismOpticalSurface(
    shape: RoundedCornerShape,
    c: PrismColors,
    tier: AuraVisualTier = LocalAuraVisualTier.current,
    isDialog: Boolean = false,
    washColor: Color? = null,
    washCenterFraction: Offset = Offset(0.84f, 0.52f),
    borderTint: Color? = null,
): Modifier = this.clip(shape).then(
    remember(shape, c, tier, isDialog, washColor, washCenterFraction, borderTint) {
        Modifier.drawWithCache {
            val isLight = c.background.luminance() > .5f
            val isMono = c.isMonoPalette()
            val baseColor = if (isDialog && tier == AuraVisualTier.Rich) {
                c.panel.copy(alpha = if (isLight) .96f else .94f)
            } else {
                c.panel
            }
            val washBrush = if (tier != AuraVisualTier.Lite && !isMono && washColor != null) {
                val calibratedWash = calibrateAmbienceColor(washColor, isLight)
                val alpha = if (isLight) .09f else .14f
                Brush.radialGradient(
                    colors = listOf(calibratedWash.copy(alpha = alpha), Color.Transparent),
                    center = Offset(size.width * washCenterFraction.x, size.height * washCenterFraction.y),
                    radius = (size.maxDimension * .54f).coerceAtLeast(1f),
                )
            } else null
            val sheenBrush = if (tier != AuraVisualTier.Lite) {
                Brush.verticalGradient(
                    colors = listOf(
                        Color.White.copy(alpha = if (isLight) .20f else .024f),
                        Color.Transparent,
                    ),
                    startY = 0f,
                    endY = (size.height * .42f).coerceAtLeast(1f),
                )
            } else null
            val strokePx = 1.dp.toPx()
            val half = strokePx / 2f
            val radiusPx = (shape.topStart.toPx(size, this) - half).coerceAtLeast(0f)
            val bottomTint = borderTint ?: c.line
            val borderBrush = if (tier != AuraVisualTier.Lite) {
                Brush.verticalGradient(
                    0f to Color.White.copy(alpha = if (isLight) .52f else .12f),
                    .42f to bottomTint.copy(alpha = (bottomTint.alpha * if (isLight) .75f else .85f).coerceIn(0f, 1f)),
                    1f to bottomTint.copy(alpha = (bottomTint.alpha * if (isLight) 1f else .55f).coerceIn(0f, 1f)),
                )
            } else null
            onDrawBehind {
                drawRect(baseColor)
                if (washBrush != null) drawRect(washBrush)
                if (sheenBrush != null) drawRect(sheenBrush)
                val rectSize = Size(
                    (size.width - strokePx).coerceAtLeast(0f),
                    (size.height - strokePx).coerceAtLeast(0f),
                )
                if (borderBrush != null) {
                    drawRoundRect(
                        brush = borderBrush,
                        topLeft = Offset(half, half),
                        size = rectSize,
                        cornerRadius = CornerRadius(radiusPx),
                        style = Stroke(strokePx),
                    )
                } else {
                    drawRoundRect(
                        color = bottomTint,
                        topLeft = Offset(half, half),
                        size = rectSize,
                        cornerRadius = CornerRadius(radiusPx),
                        style = Stroke(strokePx),
                    )
                }
            }
        }
    }
).then(if (isDialog) Modifier.pointerInput(Unit) { detectTapGestures {} } else Modifier)

/* The marker for the track that is actually playing. Equalizer bars rather than a static
   note: the list already has one row highlighted, and this says the highlight is live. */
private const val BARS_FPS = 30L

@Composable
fun NowPlayingBars(
    color: Color,
    modifier: Modifier = Modifier,
    height: Dp = 14.dp,
    barWidth: Dp = 3.dp,
    active: Boolean = true,
    centered: Boolean = false,
) {
    /* 柱子是「还在放」的记号，不是可视化器，但它必须真的在动，否则看起来像卡住了。
       上一版把它降到 8 帧/秒步进，节奏一顿一顿，反而更像掉帧——这是用户直接反馈的问题。
       这一版换了两处做法：
       1) 柱子画一次就不动，动画只改 RenderNode 的 transform（scaleY，原点在底边）。
          改层属性不重画、不重组、不重排，只是让 GPU 挪一下已画好的像素。
       2) 用帧时钟限制更新频率（Lite 最高 15 FPS），曲线用余弦，所以在任何帧率下看上去都在连续呼吸，
          而不是「跳一格、停一下」。 */
    val moving = LocalAuraMotion.current && LocalPlaybackActive.current && active
    val fps = if (LocalAuraVisualTier.current == AuraVisualTier.Lite) 15L else BARS_FPS
    val idle = remember(centered) { if (centered) floatArrayOf(.54f, 1f, .72f, .33f) else floatArrayOf(.55f, 1f, .35f) }
    val levels = remember(centered) { List(idle.size) { mutableFloatStateOf(idle[it]) } }
    LaunchedEffect(moving, centered, fps) {
        if (!moving) return@LaunchedEffect
        val stepMs = (1_000L / fps).coerceAtLeast(16L)
        val periods = longArrayOf(820, 1240, 660, 960)
        val phase = doubleArrayOf(.10, .55, .82, .36)
        while (true) {
            val seconds = SystemClock.uptimeMillis() / 1_000.0
            for (i in idle.indices) {
                val t = (seconds / (periods[i] / 1000.0) + phase[i]) % 1.0
                levels[i].floatValue = (.26 + .74 * (1 - cos(2 * PI * t)) / 2).toFloat()
            }
            delay(stepMs)
        }
    }
    Row(
        modifier.height(height).width(barWidth * idle.size + 2.dp * (idle.size - 1)),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = if (centered) Alignment.CenterVertically else Alignment.Bottom,
    ) {
        for (i in idle.indices) {
            Box(Modifier.width(barWidth).fillMaxHeight()
                .graphicsLayer {
                    scaleY = if (moving) levels[i].floatValue else idle[i]
                    transformOrigin = if (centered) TransformOrigin.Center else TransformOrigin(.5f, 1f)
                }
                .clip(RoundedCornerShape(1.dp)).background(color))
        }
    }
}

/* 进度条只有一套语法：已播是 accent→白 的横向渐变，未播是前景 α.15，接缝散开一圈光。
   三处（播放页主轨、沉浸底条、迷你胶囊）以前各自发明了一遍，差别其实只有「谁能被聚焦」
   和「有没有缓冲」；这两个差别用参数表达，形状本身不再分叉。
   主轨额外叠的彗尾、呼吸点、扫光留在 ProgressRail 里——那是「可聚焦」这一档的加料。 */
@Composable
internal fun AuraProgress(
    progress: () -> Float,
    modifier: Modifier = Modifier,
    height: Dp = 2.dp,
    buffered: (() -> Float)? = null,
    seam: Boolean = true,
) {
    val c = LocalPrismColors.current
    Spacer(modifier.fillMaxWidth().height(height).drawWithCache {
        val unplayedColor = c.foreground.copy(alpha = .15f)
        val bufferedColor = c.foreground.copy(alpha = .26f)
        val playedColors = listOf(c.accent.copy(alpha = .62f), lerp(c.accent, Color.White, .34f))
        val seamColors = listOf(c.accent.copy(alpha = .42f), c.accent.copy(alpha = .12f), Color.Transparent)
        val bloom = 9.dp.toPx()
        onDrawBehind {
            val y = size.height / 2f
            val end = size.width * progress().coerceIn(0f, 1f)
            drawRect(unplayedColor) // 未播段要读得出「还剩多少」
            buffered?.let {
                val inHand = size.width * it().coerceIn(0f, 1f)
                if (inHand > end) drawRect(bufferedColor, size = Size(inHand, size.height))
            }
            if (end <= 0f) return@onDrawBehind
            drawRect(
                Brush.horizontalGradient(playedColors, startX = 0f, endX = end.coerceAtLeast(1f)),
                size = Size(end, size.height),
            )
            /* 接缝散开一圈光：这条线是「亮着」的，不是一个色块压在底边。 */
            if (seam) {
                drawCircle(
                    Brush.radialGradient(seamColors, center = Offset(end, y), radius = bloom),
                    radius = bloom,
                    center = Offset(end, y),
                )
            }
        }
    })
}

/**
 * Press-only indication replacing Compose Foundation's DefaultDebugIndication (30% black rectangle).
 * Ignores FocusInteraction and HoverInteraction so TV D-pad focus rings and pointer hover layers
 * remain untouched, while giving touch, mouse, and D-pad confirm presses immediate luminous feedback.
 */
internal object PrismPressIndication : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode =
        PrismPressIndicationNode(interactionSource)

    override fun hashCode(): Int = -1849203841
    override fun equals(other: Any?): Boolean = other === this
}

private class PrismPressIndicationNode(
    private val interactionSource: InteractionSource,
) : Modifier.Node(), DrawModifierNode, CompositionLocalConsumerModifierNode {
    private var isPressed = false

    override fun onAttach() {
        coroutineScope.launch {
            var pressCount = 0
            interactionSource.interactions.collect { interaction ->
                when (interaction) {
                    is PressInteraction.Press -> pressCount++
                    is PressInteraction.Release, is PressInteraction.Cancel -> pressCount = (pressCount - 1).coerceAtLeast(0)
                }
                val next = pressCount > 0
                if (isPressed != next) {
                    isPressed = next
                    invalidateDraw()
                }
            }
        }
    }

    override fun onDetach() {
        isPressed = false
    }

    override fun ContentDrawScope.draw() {
        drawContent()
        if (isPressed) {
            val c = currentValueOf(LocalPrismColors)
            val isLight = c.background.luminance() > 0.5f
            val overlay = if (isLight) {
                c.accent.copy(alpha = 0.15f)
            } else {
                lerp(Color.White, c.accent, 0.45f).copy(alpha = 0.16f)
            }
            drawRect(color = overlay)
        }
    }
}

@Composable fun AuraMark(modifier: Modifier = Modifier) {
    val c = LocalPrismColors.current
    Canvas(modifier) {
        val s = size.minDimension
        val origin = center
        drawCircle(Brush.radialGradient(listOf(Color.Transparent, c.glow.copy(alpha = .34f), Color.Transparent), center = origin, radius = s * .5f), radius = s * .5f)
        drawCircle(Brush.sweepGradient(listOf(c.accent.copy(alpha = .04f), c.accent.copy(alpha = .8f), c.glow.copy(alpha = .12f), c.accent.copy(alpha = .04f))), radius = s * .34f, style = Stroke(s * .014f))
        val prism = Path().apply {
            moveTo(s * .5f, s * .29f); lineTo(s * .31f, s * .66f)
            lineTo(s * .63f, s * .66f); moveTo(s * .69f, s * .66f); lineTo(s * .5f, s * .29f)
        }
        drawPath(prism, Brush.linearGradient(listOf(c.foreground, c.accent, c.glow)), style = Stroke(s * .018f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawLine(c.accent.copy(alpha = .55f), Offset(s * .60f, s * .57f), Offset(s * .83f, s * .72f), s * .009f, StrokeCap.Round)
    }
}

@Composable fun AuraBrand(
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    iconOnly: Boolean = false,
    showSubtitle: Boolean = !compact,
) {
    val c = LocalPrismColors.current
    if (iconOnly) {
        AuraMark(modifier.size(32.dp))
        return
    }
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        AuraMark(Modifier.size(if (compact) 30.dp else 36.dp))
        Spacer(Modifier.width(8.dp))
        Column {
            Text("PrismAura", color = c.foreground, fontSize = if (compact) 16.sp else 19.sp, fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, letterSpacing = .2.sp)
            if (showSubtitle) Text("极 光 音 乐", color = c.muted, fontSize = 10.sp, fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium, letterSpacing = 2.sp)
        }
    }
}

/* The room is dark and there is one light. It rakes in from the top-left corner, so every
   surface is lit along the same axis — near edge bright, far edge gone — and the floor below
   falls back into black. Monochrome themes stay completely neutral (zero color wash). */
@Composable fun PrismBackground(content: @Composable BoxScope.() -> Unit) {
    val c = LocalPrismColors.current
    val isMono = c.isMonoPalette()
    Box(Modifier.fillMaxSize().background(c.background).drawWithCache {
        if (isMono) {
            onDrawBehind { }
        } else {
            val keyAlpha = if (c.isLight) .035f else .06f
            val haloAlpha = if (c.isLight) .02f else .035f
            val keyLight = Brush.linearGradient(
                0f to c.glow.copy(alpha = keyAlpha), .32f to c.glow.copy(alpha = keyAlpha * .28f), 1f to Color.Transparent,
                start = Offset.Zero, end = Offset(size.width * .72f, size.height))
            val halo = Brush.radialGradient(listOf(c.glow.copy(alpha = haloAlpha), Color.Transparent),
                center = Offset(size.width * .76f, size.height * .2f), radius = size.width * .48f)
            val floor = Brush.verticalGradient(listOf(Color.Transparent, c.background.copy(alpha = .50f)),
                startY = size.height * .55f, endY = size.height)
            onDrawBehind {
                drawRect(keyLight)
                drawRect(halo)
                drawRect(floor)
            }
        }
    }, content = content)
}

@Composable fun AuraClock(modifier: Modifier = Modifier, color: Color = Color.Unspecified) {
    val c = LocalPrismColors.current
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(15_000); now = System.currentTimeMillis() } }
    val locale = ConfigurationCompat.getLocales(LocalConfiguration.current)[0] ?: java.util.Locale.ROOT
    val formatter = remember(locale) { java.text.SimpleDateFormat("HH:mm", locale) }
    val resolvedColor = if (color == Color.Unspecified) c.foreground.copy(alpha = .88f) else color
    Text(formatter.format(java.util.Date(now)),
        modifier = modifier, color = resolvedColor, fontSize = 13.5.sp, fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium, letterSpacing = .6.sp,
        style = TextStyle(fontFeatureSettings = "tnum"), maxLines = 1)
}

@Composable fun AuraRemotePill(
    modifier: Modifier = Modifier,
    partyMode: Boolean = false,
    compact: Boolean = false,
    contrastBackdrop: Boolean = false,
    onClick: () -> Unit,
) {
    val c = LocalPrismColors.current
    val shape = RoundedCornerShape(50)
    val label = if (partyMode) "聚会点歌" else "手机遥控"
    val bg = when {
        partyMode -> c.accent.copy(alpha = if (c.isLight) .13f else .12f)
        contrastBackdrop -> c.background.copy(alpha = if (c.isLight) .72f else .42f)
        else -> Color.Transparent
    }
    val ink = if (partyMode) c.accent else c.foreground.copy(alpha = .86f)
    Row(modifier.height(30.dp).auraFocus(shape, 1f)
        .clip(shape)
        .then(if (partyMode) Modifier.border(1.dp, c.accent.copy(alpha = .42f), shape) else Modifier)
        .then(if (bg != Color.Transparent) Modifier.background(bg) else Modifier)
        .semantics {
            contentDescription = label
            if (partyMode) selected = true
        }
        .tvClickable(onClick = onClick, role = Role.Button)
        .padding(horizontal = if (partyMode || contrastBackdrop) 9.dp else 7.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Glyph(if (partyMode) "party" else "remote", Modifier.size(13.5.dp), ink)
        if (!compact) {
            Text(label, color = ink, fontSize = 12.sp, fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium, maxLines = 1)
        }
    }
}

/* Disabled actions stay in place at 42% alpha instead of vanishing, so the row
   layout never shifts under the remote. */
@Composable fun PrismAction(
    label: String, onClick: () -> Unit, modifier: Modifier = Modifier,
    primary: Boolean = false, live: Boolean = false,
    enabled: Boolean = true, onLongPress: (() -> Unit)? = null,
    icon: String? = null,
    leading: (@Composable () -> Unit)? = null,
    trailingIcon: String? = null,
    trailingRotation: Float = 0f,
    destructive: Boolean = false,
    active: Boolean = false,
    compact: Boolean = false,
) {
    val c = LocalPrismColors.current
    val highlighted = active && !primary && !destructive
    val ink = when {
        destructive -> c.danger
        primary -> c.onAccent
        highlighted -> c.accent
        else -> c.foreground
    }
    Box(modifier.heightIn(min = if (compact) 38.dp else 42.dp)
        .auraFocus(RoundedCornerShape(50), scale = 1f,
            ring = if (destructive) c.danger else c.focus)
        .alpha(if (enabled) 1f else .42f)
        .clip(RoundedCornerShape(50))
        .then(when {
            highlighted -> Modifier.border(1.dp, c.accent.copy(alpha = .36f), RoundedCornerShape(50))
            else -> Modifier
        })
        .background(when {
            destructive -> c.danger.copy(alpha = .12f)
            primary -> c.accent
            highlighted -> c.accent.copy(alpha = if (c.isLight) .13f else .14f)
            else -> c.lift
        })
        .tvClickable(
            onClick = { if (enabled) onClick() },
            onLongPress = onLongPress?.let { lp -> { if (enabled) lp() } },
            role = Role.Button,
        )
        .semantics {
            if (!enabled) disabled()
            if (active) selected = true
        }
        .padding(horizontal = if (compact) 14.dp else 18.dp, vertical = if (compact) 8.dp else 10.dp), contentAlignment = Alignment.Center) {
        Row(horizontalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (live) NowPlayingBars(if (destructive) c.danger else if (primary) c.onAccent else c.accent, height = 13.dp, barWidth = 2.5.dp)
            leading?.invoke()
            if (icon != null) Glyph(icon, Modifier.size(if (compact) 16.dp else 18.dp), if (destructive) c.danger else if (primary) c.onAccent else c.accent)
            Text(label, color = ink, fontSize = if (compact) 14.sp else 16.sp, fontFamily = FontFamily.SansSerif, fontWeight = if (primary || highlighted) FontWeight.SemiBold else FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (trailingIcon != null) Glyph(
                trailingIcon,
                Modifier.size(15.dp).graphicsLayer { rotationZ = trailingRotation },
                if (destructive) c.danger else if (primary) c.onAccent else if (highlighted) c.accent else c.muted,
            )
        }
    }
}

/* The film mark is what separates "watch the MV" from a quality or source pill that happens to
   read "MV". Text alone was read as a badge, not an action. */
@Composable fun MvAction(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val c = LocalPrismColors.current
    var focused by remember { mutableStateOf(false) }
    val visualFocused = rememberVisualFocusActive(focused)
    /* Two letters, no capsule. Next to the round transport icons a framed pill read as a
       section tab; the focus ring is enough. */
    Box(modifier.size(40.dp).auraFocus(RoundedCornerShape(50), 1f)
        .onFocusChanged { focused = it.isFocused }
        .clip(RoundedCornerShape(50))
        .semantics { contentDescription = "MV" }
        .tvClickable(onClick = onClick, role = Role.Button), contentAlignment = Alignment.Center) {
        Text("MV", color = if (visualFocused) c.foreground else c.muted, fontSize = 12.sp, fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium, letterSpacing = .8.sp)
    }
}

/* A filter is not an action. It keeps footnote weight until it is open, otherwise it competes
   with the primary button sitting next to it. */
@Composable fun PrismLink(
    label: String, onClick: () -> Unit, modifier: Modifier = Modifier, active: Boolean = false,
    trailingIcon: String? = null, trailingRotation: Float = 0f,
    destructive: Boolean = false,
) {
    val c = LocalPrismColors.current
    var focused by remember { mutableStateOf(false) }
    val visualFocused = rememberVisualFocusActive(focused)
    val ink = when {
        destructive -> c.danger
        active -> c.accent
        visualFocused -> c.foreground
        else -> c.muted
    }
    Row(modifier.heightIn(min = 36.dp)
        .auraFocus(RoundedCornerShape(8.dp), 1f, ring = if (destructive) c.danger else c.focus)
        .onFocusChanged { focused = it.isFocused }
        .clip(RoundedCornerShape(8.dp))
        .background(
            when {
                destructive && visualFocused -> c.danger.copy(alpha = .12f)
                active -> c.accent.copy(alpha = .12f)
                else -> Color.Transparent
            }
        )
        .semantics { selected = active }
        .tvClickable(onClick = onClick, role = Role.Button)
        .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(
            label,
            color = ink,
            fontSize = 14.sp,
            fontFamily = FontFamily.SansSerif,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (trailingIcon != null) {
            Glyph(
                trailingIcon,
                Modifier.size(12.dp).graphicsLayer { rotationZ = trailingRotation },
                ink,
            )
        }
    }
}
