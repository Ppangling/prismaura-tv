package tv.prism.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import tv.prism.sources.AccountEntitlement
import tv.prism.sources.AccountEntitlementStatus
import tv.prism.sources.AccountStatus
import tv.prism.sources.PluginAccountInfo
import tv.prism.sources.formatAccountId
import tv.prism.sources.formatCheckedAt
import tv.prism.ui.widgets.Glyph
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.MusicArtwork
import tv.prism.ui.widgets.PrismColors

internal fun accountStatusColor(status: AccountStatus, c: PrismColors): Color {
    val light = c.panel.luminance() > .5f
    return when (status) {
        AccountStatus.AUTHENTICATED -> if (light) Color(0xFF2A7A44) else Color(0xFF6DD486)
        AccountStatus.EXPIRED -> c.danger
        AccountStatus.UNAUTHENTICATED -> c.muted
        AccountStatus.UNKNOWN -> if (light) Color(0xFF9A6B1C) else c.accent
    }
}

/** Compact non-focusable status pill for Settings -> 音源 provider rows. */
@Composable
internal fun PluginAccountStatusPill(info: PluginAccountInfo, modifier: Modifier = Modifier) {
    val c = LocalPrismColors.current
    val tint = accountStatusColor(info.status, c)
    val label = info.compactSummary()
    Row(
        modifier
            .widthIn(max = 148.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(tint.copy(alpha = .12f))
            .border(1.dp, tint.copy(alpha = .32f), RoundedCornerShape(999.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp)
            .semantics { contentDescription = "账号状态：$label" },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(Modifier.size(5.dp).clip(CircleShape).background(tint))
        Text(
            label,
            color = tint,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Display-only Account Profile card shown inside `PluginConfig` when a plugin declares `accountInfo`.
 * Shows optional avatar, nickname, account ID, color-coded login status pill, separate user level
 * tag, membership entitlements chips/rows, host-recorded check time, and focusable refresh trigger.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PluginAccountCard(
    info: PluginAccountInfo?,
    loading: Boolean,
    nowMs: Long,
    refreshAction: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalPrismColors.current
    val statusColor =
        when {
            info != null -> accountStatusColor(info.status, c)
            loading -> c.accent
            else -> c.muted
        }
    val nickname = info?.profile?.nickname.orEmpty()
    val accountId = formatAccountId(info?.profile?.id.orEmpty())
    val avatarUrl = info?.profile?.avatar.orEmpty()
    val level = info?.level.orEmpty()
    val message = info?.message.orEmpty()
    val entitlements = info?.entitlements.orEmpty()
    val checkedLabel = info?.checkedAt?.let { formatCheckedAt(it, nowMs) }.orEmpty()
    val primaryTitle =
        when {
            nickname.isNotBlank() -> nickname
            info != null -> info.status.label
            loading -> "正在检查账号状态…"
            else -> "账号状态尚未检查"
        }
    val subtitleParts = buildList {
        if (accountId.isNotBlank()) add("ID $accountId")
        if (loading && info != null) add("正在刷新…")
        else if (checkedLabel.isNotBlank()) add(checkedLabel)
        else if (info == null && !loading) add("点击右侧按钮检查当前账号状态")
    }
    Column(
        modifier.fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(c.foreground.copy(alpha = .04f))
            .border(1.dp, c.line.copy(alpha = .55f), RoundedCornerShape(14.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (avatarUrl.isNotBlank()) {
                MusicArtwork(
                    title = nickname.ifBlank { primaryTitle },
                    artwork = avatarUrl,
                    modifier =
                        Modifier.size(46.dp)
                            .clip(CircleShape)
                            .border(1.dp, c.line.copy(alpha = .6f), CircleShape),
                    sampleSize = 128,
                )
            } else {
                Box(
                    Modifier.size(46.dp)
                        .clip(CircleShape)
                        .background(c.foreground.copy(alpha = .06f))
                        .border(1.dp, c.line.copy(alpha = .5f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    if (nickname.isNotBlank()) {
                        val initial =
                            String(Character.toChars(nickname.trim().codePointAt(0)))
                                .uppercase(java.util.Locale.ROOT)
                        Text(
                            initial,
                            color = c.foreground.copy(alpha = .84f),
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    } else {
                        Glyph("artist", Modifier.size(20.dp), c.muted)
                    }
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        primaryTitle,
                        color = c.foreground,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                        lineHeight = 20.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (info != null) {
                        Row(
                            Modifier.clip(RoundedCornerShape(999.dp))
                                .background(statusColor.copy(alpha = .14f))
                                .border(1.dp, statusColor.copy(alpha = .36f), RoundedCornerShape(999.dp))
                                .padding(horizontal = 8.dp, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Box(Modifier.size(6.dp).clip(CircleShape).background(statusColor))
                            Text(
                                info.status.label,
                                color = statusColor,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                            )
                        }
                    }
                    // User level badge is rendered independently from membership entitlements below.
                    if (level.isNotBlank()) {
                        Text(
                            level,
                            color = c.foreground.copy(alpha = .86f),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            modifier =
                                Modifier.clip(RoundedCornerShape(6.dp))
                                    .background(c.foreground.copy(alpha = .07f))
                                    .border(1.dp, c.line.copy(alpha = .55f), RoundedCornerShape(6.dp))
                                    .padding(horizontal = 7.dp, vertical = 3.dp),
                        )
                    }
                }
                if (subtitleParts.isNotEmpty()) {
                    Text(
                        subtitleParts.joinToString(" · "),
                        color = c.muted,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (message.isNotBlank()) {
                    val messageColor =
                        when (info?.status) {
                            AccountStatus.EXPIRED -> c.danger
                            AccountStatus.UNKNOWN -> statusColor
                            else -> c.muted
                        }
                    Text(
                        message,
                        color = messageColor,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            refreshAction()
        }
        if (entitlements.isNotEmpty()) {
            Box(Modifier.fillMaxWidth().height(1.dp).background(c.foreground.copy(alpha = .06f)))
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    "会员权益",
                    color = c.muted,
                    fontSize = 11.sp,
                    letterSpacing = 1.sp,
                    fontWeight = FontWeight.Medium,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    entitlements.forEach { entitlement ->
                        AccountEntitlementChip(entitlement)
                    }
                }
            }
        }
    }
}

@Composable
private fun AccountEntitlementChip(entitlement: AccountEntitlement) {
    val c = LocalPrismColors.current
    val active = entitlement.status == AccountEntitlementStatus.ACTIVE
    val expired = entitlement.status == AccountEntitlementStatus.EXPIRED
    val bg =
        when {
            active -> c.accent.copy(alpha = .11f)
            expired -> c.danger.copy(alpha = .10f)
            else -> c.foreground.copy(alpha = .04f)
        }
    val border =
        when {
            active -> c.accent.copy(alpha = .30f)
            expired -> c.danger.copy(alpha = .28f)
            else -> c.line.copy(alpha = .5f)
        }
    val statusTint =
        when {
            active -> c.accent
            expired -> c.danger
            else -> c.muted
        }
    val expiry = entitlement.expiryDisplay()
    Row(
        Modifier.clip(RoundedCornerShape(8.dp))
            .background(bg)
            .border(1.dp, border, RoundedCornerShape(8.dp))
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            entitlement.name,
            color = if (active || expired) c.foreground else c.muted,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
        Text(
            entitlement.status.label,
            color = statusTint,
            fontSize = 11.sp,
            maxLines = 1,
        )
        if (expiry.isNotBlank()) {
            Text(
                "· $expiry",
                color = c.muted,
                fontSize = 11.sp,
                maxLines = 1,
            )
        }
    }
}
