package tv.prism.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import tv.prism.playback.loudnessTargetLufsOptions
import tv.prism.ui.widgets.PrismSwitchRow
import tv.prism.ui.widgets.SettingsDivider
import tv.prism.ui.widgets.rememberFocus

/**
 * Playback loudness normalization switch + conditional target LUFS selector.
 * Extracted into its own file so playback settings stay modular and merge cleanly across UI branches.
 */
@Composable
internal fun LoudnessSettingsRows(
    enabled: Boolean,
    targetLufs: Int,
    edgeToRail: Modifier,
    bodyFocusMemory: MutableState<FocusRequester?>,
    updatePreference: (String, String) -> Unit,
) {
    val switchFocus = remember { FocusRequester() }
    var subFocused by remember { mutableStateOf(false) }
    LaunchedEffect(enabled) {
        if (!enabled && subFocused) {
            subFocused = false
            withFrameNanos {}
            runCatching { switchFocus.requestFocus() }
        }
    }
    PrismSwitchRow(
        "音量均衡",
        enabled,
        { updatePreference("loudnessNormalization", it.toString()) },
        edgeToRail.focusRequester(switchFocus).rememberFocus(bodyFocusMemory),
        description = "按音源与音频响度元数据拉平切歌音量落差，并自动防削波",
    )
    if (enabled) {
        Column(Modifier.onFocusChanged { subFocused = it.hasFocus }) {
            SettingsDivider()
            SettingsChoiceRow(
                "目标响度",
                loudnessTargetLufsOptions,
                targetLufs,
                { updatePreference("loudnessTargetLufs", it.toString()) },
                edgeToRail.rememberFocus(bodyFocusMemory),
                description = "控制均衡后的基准音量，数值越高整体越响亮",
            )
        }
    }
}
