package tv.prism.ui.widgets

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import tv.prism.ui.currentPrismViewport

/* One switch style everywhere: the whole row owns focus, OK toggles, the capsule slides. */
@Composable
internal fun PrismSwitchRow(
    label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier, description: String? = null,
) {
    val c = LocalPrismColors.current
    Row(
        modifier.fillMaxWidth()
            .heightIn(min = 54.dp)
            .keepFocusVisible()
            .rowFocus()
            .pointerHoverIcon(PointerIcon.Hand)
            .toggleable(checked, role = Role.Switch, onValueChange = onCheckedChange)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, color = c.foreground, fontSize = 15.sp, fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium, lineHeight = 21.sp)
            if (description != null) {
                Text(description, color = c.muted, fontSize = 12.sp, fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium, lineHeight = 17.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        PrismCapsule(checked)
    }
}

@Composable
internal fun PrismCapsule(checked: Boolean) {
    val c = LocalPrismColors.current
    val motion = LocalAuraMotion.current
    val t by animateFloatAsState(if (checked) 1f else 0f, tween(if (motion) 180 else 0), label = "capsule switch")
    val offTrack = if (c.isLight) Color(0x26120B0E) else Color(0x24FFFFFF)
    val offThumb = if (c.isLight) c.foreground.copy(alpha = .72f) else Color.White.copy(alpha = .88f)
    Box(
        Modifier.size(44.dp, 24.dp)
            .clip(RoundedCornerShape(50))
            .background(lerp(offTrack, c.accent, t))
            .border(1.dp, lerp(c.line, c.accent.copy(alpha = .75f), t), RoundedCornerShape(50)),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            Modifier.padding(start = 3.dp)
                .offset(x = 20.dp * t)
                .size(18.dp)
                .clip(CircleShape)
                .background(lerp(offThumb, c.onAccent, t)),
        )
    }
}

@Composable
internal fun SettingsCard(
    title: String? = null, hint: String? = null,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = LocalPrismColors.current
    val viewport = currentPrismViewport()
    Column(modifier.fillMaxWidth()) {
        if (title != null) {
            Row(
                Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    title,
                    Modifier.weight(1f, fill = false)
                        .then(if (hint != null) Modifier.padding(end = 12.dp) else Modifier)
                        .alignByBaseline(),
                    color = c.muted,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium,
                    lineHeight = 18.sp,
                    letterSpacing = .4.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (hint != null) {
                    Text(
                        hint,
                        Modifier.widthIn(max = (viewport.pageBodyWidth * 0.52f).coerceAtLeast(96.dp))
                            .alignByBaseline(),
                        color = c.muted,
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        Column(
            Modifier.fillMaxWidth(),
            content = content,
        )
    }
}

@Composable
internal fun SettingsDivider() {
    val c = LocalPrismColors.current
    Box(Modifier.fillMaxWidth().padding(horizontal = 14.dp).height(1.dp).background(c.line))
}

/* The whole row owns focus: left focus bar + neutral row highlight. Read-only rows (device,
   WebView) pass no callback and are never focusable. 左右键不归行：设置页左键是回导航栏，
   行内只认 OK——所以这里没有 onLeft/onRight，别再把左键借给「改个值」。 */
@Composable
internal fun SettingsRow(
    label: String, description: String? = null, labelDim: Boolean = false,
    modifier: Modifier = Modifier,
    leadingIcon: String? = null,
    onActivate: (() -> Unit)? = null,
    control: @Composable RowScope.() -> Unit,
) {
    val c = LocalPrismColors.current
    val compact = currentPrismViewport().isCompactWidth
    val actionable = onActivate != null
    Row(
        modifier.fillMaxWidth()
            .heightIn(min = if (actionable) 54.dp else 46.dp)
            .then(
                if (onActivate == null) Modifier
                else Modifier.keepFocusVisible().rowFocus().tvClickable(onActivate, role = Role.Button)
            )
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (compact) 12.dp else 16.dp),
    ) {
        if (leadingIcon != null) {
            Glyph(
                leadingIcon,
                Modifier.size(19.dp),
                if (labelDim) c.muted.copy(alpha = .7f) else c.muted,
            )
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                label,
                color = if (labelDim) c.muted else c.foreground,
                fontSize = 15.sp,
                fontFamily = FontFamily.SansSerif,
                fontWeight = FontWeight.Medium,
                lineHeight = 21.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (description != null) {
                Text(
                    description,
                    color = c.muted,
                    fontSize = 12.sp,
                    fontFamily = FontFamily.SansSerif,
                    fontWeight = FontWeight.Medium,
                    lineHeight = 17.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        control()
    }
}

/* Checked state must read as a Checkbox to accessibility, not just a gold fill with a tick. */
@Composable
internal fun SettingsChip(label: String, checked: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val c = LocalPrismColors.current
    val shape = RoundedCornerShape(6.dp)
    Row(
        modifier.auraFocus(RoundedCornerShape(10.dp), 1f, ring = c.focus)
            .clip(RoundedCornerShape(10.dp))
            .pointerHoverIcon(PointerIcon.Hand)
            .toggleable(value = checked, role = Role.Checkbox, onValueChange = { onClick() })
            .padding(4.dp)
            .height(32.dp)
            .clip(shape)
            .then(
                if (checked) Modifier.background(c.accent)
                else Modifier.border(1.dp, c.foreground.copy(alpha = .10f), shape)
            )
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.5.dp),
    ) {
        if (checked) Glyph("check", Modifier.size(8.dp), c.onAccent)
        Text(
            label,
            color = if (checked) c.onAccent else c.muted,
            fontSize = 12.sp,
            fontFamily = FontFamily.SansSerif,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun SettingsRailItem(
    label: String,
    icon: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    horizontalChip: Boolean = false,
    showTrailingChevron: Boolean = false,
    onFocused: () -> Unit,
) {
    val c = LocalPrismColors.current
    var focused by remember { mutableStateOf(false) }
    val visualFocused = rememberVisualFocusActive(focused)
    val hoverSource = remember { MutableInteractionSource() }
    val rawHovered by hoverSource.collectIsHoveredAsState()
    val hovered = rememberVisualHoverActive(rawHovered)
    if (horizontalChip) {
        val chipShape = RoundedCornerShape(999.dp)
        val chipBringIntoView = remember { BringIntoViewRequester() }
        LaunchedEffect(selected) {
            if (selected) {
                withFrameNanos { }
                runCatching { chipBringIntoView.bringIntoView() }
            }
        }
        val chipBg = when {
            visualFocused -> c.focus
            selected -> c.accent.copy(alpha = 0.12f)
            hovered -> c.lift
            else -> Color.Transparent
        }
        val chipInk = when {
            visualFocused -> c.background
            selected -> c.accent
            hovered -> c.foreground
            else -> c.muted
        }
        Row(
            modifier
                .heightIn(min = 38.dp)
                .bringIntoViewRequester(chipBringIntoView)
                .keepFocusVisible()
                .hoverable(hoverSource)
                .clip(chipShape)
                .background(chipBg)
                .then(
                    if (selected && !visualFocused) {
                        Modifier.border(1.dp, c.accent.copy(alpha = 0.28f), chipShape)
                    } else if (!selected && !visualFocused) {
                        Modifier.border(1.dp, c.line, chipShape)
                    } else {
                        Modifier
                    }
                )
                .onFocusChanged {
                    focused = it.isFocused
                    if (focused) onFocused()
                }
                .tvClickable(onClick = onClick, role = Role.Button)
                .semantics { this.selected = selected }
                .padding(horizontal = 13.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Glyph(icon, Modifier.size(16.dp), chipInk)
            Text(
                label,
                color = chipInk,
                fontSize = 14.sp,
                fontFamily = FontFamily.SansSerif,
                fontWeight = if (visualFocused) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                softWrap = false,
            )
        }
        return
    }
    /* Single-focus Room-04 sidebar semantics:
       - High-contrast solid fill ONLY when this rail item owns real window focus (visualFocused).
       - Once focus moves to the right detail panel or a child dialog opens, the selected category
         silently degrades to soft accent wash (12% alpha) + accent text, with zero competing focus ring. */
    val shape = RoundedCornerShape(10.dp)
    val inScrollableRail = LocalFocusRevealInScroll.current
    val railBg = when {
        visualFocused -> c.focus
        selected -> c.accent.copy(alpha = 0.12f)
        hovered -> c.lift
        else -> Color.Transparent
    }
    val railInk = when {
        visualFocused -> c.background
        selected -> c.accent
        hovered -> c.foreground
        else -> c.muted
    }
    Row(
        modifier.fillMaxWidth()
            .heightIn(min = 44.dp)
            .then(if (inScrollableRail) Modifier.keepFocusVisible() else Modifier)
            .hoverable(hoverSource)
            .clip(shape)
            .background(railBg)
            .onFocusChanged {
                focused = it.isFocused
                if (focused) onFocused()
            }
            .tvClickable(onClick = onClick, role = Role.Button)
            .semantics { this.selected = selected }
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Glyph(icon, Modifier.size(19.dp), railInk)
        Text(
            label,
            color = railInk,
            fontSize = 15.sp,
            fontFamily = FontFamily.SansSerif,
            fontWeight = if (visualFocused) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (showTrailingChevron) {
            Glyph("chevR", Modifier.size(15.dp), railInk.copy(alpha = 0.72f))
        }
    }
}

/* Settings page actions. passive shows the button inline: focus & click semantics live on the whole
   SettingsRow, so passive attaches no clickable node of its own (avoiding nested clickable semantics). */
@Composable
internal fun SettingsButton(
    label: String, onClick: () -> Unit, modifier: Modifier = Modifier,
    primary: Boolean = false, icon: String? = null, passive: Boolean = false,
    leading: (@Composable () -> Unit)? = null, trailingIcon: String? = null,
    trailingRotation: Float = 0f,
) {
    val c = LocalPrismColors.current
    val compactViewport = currentPrismViewport().isCompactWidth
    val shape = RoundedCornerShape(9.dp)
    val contentColor = if (primary) c.onAccent else c.foreground
    val passiveWidthCap = if (passive) {
        if (compactViewport) Modifier.widthIn(max = 148.dp) else Modifier.widthIn(max = 240.dp)
    } else {
        Modifier
    }
    Row(
        modifier
            .then(passiveWidthCap)
            .heightIn(min = 36.dp)
            .then(if (passive) Modifier else Modifier.auraFocus(shape, 1f))
            .clip(shape)
            .then(if (passive) Modifier.focusProperties { canFocus = false } else Modifier)
            .background(if (primary) c.accent else c.lift)
            .then(if (passive) Modifier else Modifier.tvClickable(onClick = onClick, role = Role.Button))
            .padding(horizontal = if (passive && compactViewport) 11.dp else 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.weight(1f, fill = false),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            leading?.invoke()
            if (icon != null) Glyph(icon, Modifier.size(18.dp), if (primary) c.onAccent else c.muted)
            Text(
                label,
                color = contentColor,
                fontSize = 14.sp,
                fontFamily = FontFamily.SansSerif,
                fontWeight = if (primary) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (trailingIcon != null) {
            Spacer(Modifier.width(8.dp))
            Glyph(
                trailingIcon,
                Modifier.size(14.dp).graphicsLayer { rotationZ = trailingRotation },
                if (primary) c.onAccent else c.muted,
            )
        }
    }
}

@Composable
private fun ThemePreviewStage(colors: PrismColors, modifier: Modifier = Modifier) {
    Box(
        modifier.background(colors.background).drawBehind {
            drawRect(
                Brush.linearGradient(
                    0f to colors.glow.copy(alpha = .24f),
                    .45f to colors.glow.copy(alpha = .06f),
                    1f to Color.Transparent,
                    start = Offset.Zero,
                    end = Offset(size.width * .84f, size.height),
                ),
            )
            drawCircle(
                Brush.radialGradient(
                    listOf(colors.glow.copy(alpha = .16f), Color.Transparent),
                    center = center,
                    radius = size.minDimension * .46f,
                ),
                radius = size.minDimension * .46f,
                center = center,
            )
        },
    ) {
        Canvas(Modifier.align(Alignment.Center).size(22.dp)) {
            val prism = Path().apply {
                moveTo(size.width / 2, size.height * .16f)
                lineTo(size.width * .17f, size.height * .84f)
                lineTo(size.width * .83f, size.height * .84f)
                close()
            }
            drawPath(prism, colors.accent, style = Stroke(1.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        Column(Modifier.align(Alignment.BottomStart).padding(start = 7.dp, bottom = 5.dp)) {
            Box(Modifier.size(28.dp, 2.dp).background(colors.accent.copy(alpha = .34f)))
            Spacer(Modifier.height(2.5.dp))
            Box(Modifier.size(17.dp, 2.dp).background(colors.accent.copy(alpha = .18f)))
        }
    }
}

@Composable
fun AuraThemeCard(
    label: String,
    subtitle: String,
    colors: PrismColors,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    horizontalCompact: Boolean = false,
) {
    val c = LocalPrismColors.current
    val shape = RoundedCornerShape(10.dp)
    val baseMod = modifier.keepFocusVisible()
        .auraFocus(shape, 1f)
        .clip(shape)
        .background(if (selected) c.accent.copy(alpha = .09f) else c.lift)
        .border(1.dp, if (selected) c.accent.copy(alpha = .65f) else c.line, shape)
        .semantics { this.selected = selected }
        .tvClickable(onClick = onClick, role = Role.Button)
    if (horizontalCompact) {
        Row(
            baseMod.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val thumbShape = RoundedCornerShape(7.dp)
            ThemePreviewStage(
                colors,
                Modifier.size(72.dp, 48.dp).clip(thumbShape).border(1.dp, c.line, thumbShape),
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(label, color = c.foreground, fontSize = 15.sp, lineHeight = 20.sp,
                    fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(subtitle, color = c.muted, fontSize = 12.sp, lineHeight = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (selected) {
                Box(Modifier.size(18.dp).clip(CircleShape).background(c.accent), contentAlignment = Alignment.Center) {
                    Glyph("check", Modifier.size(11.dp), c.onAccent)
                }
            }
        }
        return
    }
    Column(baseMod) {
        Box(Modifier.fillMaxWidth().height(86.dp)) {
            ThemePreviewStage(colors, Modifier.fillMaxSize())
            if (selected) {
                Box(
                    Modifier.align(Alignment.TopEnd).padding(7.dp).size(14.dp).clip(CircleShape).background(c.accent),
                    contentAlignment = Alignment.Center,
                ) {
                    Glyph("check", Modifier.size(9.dp), c.onAccent)
                }
            }
        }
        Column(Modifier.padding(horizontal = 12.dp, vertical = 9.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, color = c.foreground, fontSize = 15.sp, lineHeight = 20.sp,
                fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, color = c.muted, fontSize = 12.sp, lineHeight = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun GalleryStylePreviewStage(styleId: String, compactThumb: Boolean, modifier: Modifier = Modifier) {
    val c = LocalPrismColors.current
    val isLight = c.background.luminance() > .5f
    val stageBg = if (isLight) c.background else Color(0xFF07080B)
    Box(modifier.background(stageBg)) {
        when (styleId) {
            "vinyl" -> {
                Canvas(Modifier.fillMaxSize()) {
                    val discCenter = Offset(size.width * (if (compactThumb) .36f else .30f), size.height * .52f)
                    val discR = size.height * (if (compactThumb) .34f else .30f)
                    drawCircle(
                        Brush.radialGradient(
                            listOf(c.glow.copy(alpha = .24f), Color.Transparent),
                            center = discCenter,
                            radius = discR * 1.65f,
                        ),
                        radius = discR * 1.65f,
                        center = discCenter,
                    )
                    drawCircle(Color(0xFF0E1014), radius = discR, center = discCenter)
                    drawCircle(
                        Brush.sweepGradient(
                            0f to Color.Transparent,
                            .10f to Color.White.copy(alpha = .11f),
                            .20f to Color.Transparent,
                            .50f to Color.Transparent,
                            .60f to c.accent.copy(alpha = .09f),
                            .70f to Color.Transparent,
                            1f to Color.Transparent,
                            center = discCenter,
                        ),
                        radius = discR * .96f,
                        center = discCenter,
                    )
                    for (g in listOf(.56f, .70f, .84f)) {
                        drawCircle(
                            Color.White.copy(alpha = .08f),
                            radius = discR * g,
                            center = discCenter,
                            style = Stroke(0.7.dp.toPx()),
                        )
                    }
                    drawCircle(Color.White.copy(alpha = .15f), radius = discR, center = discCenter, style = Stroke(0.9.dp.toPx()))
                    drawCircle(
                        Brush.linearGradient(
                            listOf(c.glow.copy(alpha = .85f), c.accent.copy(alpha = .75f)),
                            start = Offset(discCenter.x - discR * .38f, discCenter.y - discR * .38f),
                            end = Offset(discCenter.x + discR * .38f, discCenter.y + discR * .38f),
                        ),
                        radius = discR * .38f,
                        center = discCenter,
                    )
                    drawCircle(Color(0xFF141311), radius = 1.5.dp.toPx(), center = discCenter)
                    val pivot = Offset(discCenter.x + discR * 1.15f, size.height * .23f)
                    drawCircle(c.panel, radius = 3.2.dp.toPx(), center = pivot)
                    drawCircle(c.accent.copy(alpha = .65f), radius = 3.2.dp.toPx(), center = pivot, style = Stroke(0.9.dp.toPx()))
                    val arm = Path().apply {
                        moveTo(pivot.x, pivot.y)
                        lineTo(pivot.x - 2.5.dp.toPx(), pivot.y + discR * .76f)
                        lineTo(pivot.x - 7.dp.toPx(), pivot.y + discR * .98f)
                    }
                    drawPath(arm, c.accent.copy(alpha = .88f), style = Stroke(1.3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                }
                if (!compactThumb) {
                    Column(
                        Modifier.align(Alignment.CenterEnd).fillMaxWidth(.46f).padding(end = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            "21:48",
                            color = c.foreground.copy(alpha = .82f),
                            fontSize = 11.sp,
                            fontFamily = FontFamily.SansSerif,
                            fontWeight = FontWeight.Medium,
                            letterSpacing = .8.sp,
                            maxLines = 1,
                            softWrap = false,
                        )
                        Box(Modifier.size(15.dp, 1.dp).background(c.accent.copy(alpha = .45f)))
                        Box(Modifier.fillMaxWidth(.88f).height(2.5.dp).clip(CircleShape).background(c.foreground.copy(alpha = .58f)))
                        Box(Modifier.fillMaxWidth(.58f).height(2.dp).clip(CircleShape).background(c.muted.copy(alpha = .38f)))
                    }
                }
            }
            "poster" -> {
                Canvas(Modifier.fillMaxSize()) {
                    val mid = Offset(size.width * .5f, size.height * .43f)
                    drawCircle(
                        Brush.radialGradient(
                            listOf(c.glow.copy(alpha = .28f), Color.Transparent),
                            center = mid,
                            radius = size.height * .52f,
                        ),
                        radius = size.height * .52f,
                        center = mid,
                    )
                }
                val boxSide = if (compactThumb) 24.dp else 38.dp
                Column(
                    Modifier.align(Alignment.Center),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(if (compactThumb) 3.dp else 5.dp),
                ) {
                    val miniShape = RoundedCornerShape(if (compactThumb) 5.dp else 7.dp)
                    Box(
                        Modifier.size(boxSide)
                            .clip(miniShape)
                            .background(c.panel.copy(alpha = .7f))
                            .border(1.dp, c.accent.copy(alpha = .38f), miniShape)
                            .padding(2.dp),
                    ) {
                        Box(
                            Modifier.fillMaxSize().clip(RoundedCornerShape(if (compactThumb) 3.5.dp else 5.dp)).background(
                                Brush.linearGradient(
                                    listOf(
                                        lerp(c.panel, c.glow, .35f),
                                        lerp(c.glow, c.accent, .55f),
                                    ),
                                ),
                            ),
                        )
                    }
                    Box(Modifier.size(if (compactThumb) 22.dp else 34.dp, 2.dp).clip(CircleShape).background(c.foreground.copy(alpha = .66f)))
                    Box(Modifier.size(if (compactThumb) 32.dp else 50.dp, 1.6.dp).clip(CircleShape).background(c.accent.copy(alpha = .52f)))
                }
            }
            else -> {
                Row(
                    Modifier.fillMaxSize().padding(start = if (compactThumb) 8.dp else 14.dp, end = if (compactThumb) 6.dp else 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(if (compactThumb) 2.5.dp else 4.dp)) {
                        Text(
                            "21:48",
                            color = c.foreground.copy(alpha = .88f),
                            fontSize = if (compactThumb) 12.sp else 18.sp,
                            lineHeight = if (compactThumb) 14.sp else 20.sp,
                            fontFamily = FontFamily.SansSerif,
                            fontWeight = if (compactThumb) FontWeight.Medium else FontWeight.Light,
                            letterSpacing = if (compactThumb) .6.sp else 1.sp,
                            maxLines = 1,
                            softWrap = false,
                        )
                        Box(Modifier.size(if (compactThumb) 12.dp else 18.dp, 1.dp).background(c.accent.copy(alpha = .45f)))
                        Box(Modifier.size(if (compactThumb) 22.dp else 36.dp, 2.dp).clip(CircleShape).background(c.foreground.copy(alpha = .46f)))
                    }
                    val outerSide = if (compactThumb) 28.dp else 48.dp
                    val innerSide = if (compactThumb) 20.dp else 34.dp
                    Box(Modifier.size(outerSide), contentAlignment = Alignment.Center) {
                        Canvas(Modifier.fillMaxSize()) {
                            val orbitR = size.minDimension * .45f
                            drawCircle(
                                Brush.radialGradient(
                                    listOf(c.glow.copy(alpha = .24f), Color.Transparent),
                                    center = center,
                                    radius = orbitR * 1.35f,
                                ),
                                radius = orbitR * 1.35f,
                                center = center,
                            )
                            drawCircle(
                                c.accent.copy(alpha = .32f),
                                radius = orbitR,
                                center = center,
                                style = Stroke(0.8.dp.toPx()),
                            )
                        }
                        val miniShape = RoundedCornerShape(if (compactThumb) 5.dp else 7.dp)
                        Box(
                            Modifier.size(innerSide)
                                .clip(miniShape)
                                .background(c.panel.copy(alpha = .65f))
                                .border(1.dp, c.accent.copy(alpha = .36f), miniShape)
                                .padding(2.dp),
                        ) {
                            Box(
                                Modifier.fillMaxSize().clip(RoundedCornerShape(if (compactThumb) 3.5.dp else 5.dp)).background(
                                    Brush.linearGradient(
                                        listOf(
                                            lerp(c.panel, c.glow, .30f),
                                            lerp(c.glow, c.accent, .58f),
                                        ),
                                    ),
                                ),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun AuraGalleryStyleCard(
    styleId: String,
    label: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    horizontalCompact: Boolean = false,
) {
    val c = LocalPrismColors.current
    val shape = RoundedCornerShape(10.dp)
    val baseMod = modifier.keepFocusVisible()
        .auraFocus(shape, 1f)
        .clip(shape)
        .background(if (selected) c.accent.copy(alpha = .09f) else c.lift)
        .border(1.dp, if (selected) c.accent.copy(alpha = .65f) else c.line, shape)
        .semantics { this.selected = selected }
        .tvClickable(onClick = onClick, role = Role.Button)
    if (horizontalCompact) {
        Row(
            baseMod.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val thumbShape = RoundedCornerShape(7.dp)
            GalleryStylePreviewStage(
                styleId = styleId,
                compactThumb = true,
                modifier = Modifier.size(72.dp, 48.dp).clip(thumbShape).border(1.dp, c.line, thumbShape),
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(label, color = c.foreground, fontSize = 15.sp, lineHeight = 20.sp,
                    fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(subtitle, color = c.muted, fontSize = 12.sp, lineHeight = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (selected) {
                Box(Modifier.size(18.dp).clip(CircleShape).background(c.accent), contentAlignment = Alignment.Center) {
                    Glyph("check", Modifier.size(11.dp), c.onAccent)
                }
            }
        }
        return
    }
    Column(baseMod) {
        Box(Modifier.fillMaxWidth().height(86.dp)) {
            GalleryStylePreviewStage(styleId = styleId, compactThumb = false, modifier = Modifier.fillMaxSize())
            if (selected) {
                Box(
                    Modifier.align(Alignment.TopEnd).padding(7.dp).size(14.dp).clip(CircleShape).background(c.accent),
                    contentAlignment = Alignment.Center,
                ) {
                    Glyph("check", Modifier.size(9.dp), c.onAccent)
                }
            }
        }
        Column(Modifier.padding(horizontal = 12.dp, vertical = 9.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, color = c.foreground, fontSize = 15.sp, lineHeight = 20.sp,
                fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, color = c.muted, fontSize = 12.sp, lineHeight = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
internal fun PrismConfigChoice(
    title: String,
    subtitle: String,
    icon: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalPrismColors.current
    val shape = RoundedCornerShape(12.dp)
    Row(
        modifier.heightIn(min = 64.dp)
            .keepFocusVisible()
            .auraFocus(shape, scale = 1f)
            .clip(shape)
            .background(c.lift)
            .border(1.dp, c.line, shape)
            .tvClickable(onClick = onClick, role = Role.Button)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Glyph(icon, Modifier.size(24.dp), c.accent)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, color = c.foreground, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            Text(subtitle, color = c.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Glyph("chevR", Modifier.size(16.dp), c.accent)
    }
}
