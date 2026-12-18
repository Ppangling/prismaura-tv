package tv.prism.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import tv.prism.ui.widgets.PrismSwitchRow
import tv.prism.ui.widgets.rememberFocus

/**
 * Ordinary playback settings row for loudness normalization.
 * Technical target-LUFS override lives in DeveloperDiagnosticsSettings to keep ordinary settings minimal.
 */
@Composable
internal fun LoudnessSettingsRows(
    enabled: Boolean,
    edgeToRail: Modifier,
    bodyFocusMemory: MutableState<FocusRequester?>,
    updatePreference: (String, String) -> Unit,
) {
    PrismSwitchRow(
        "音量均衡",
        enabled,
        { updatePreference("loudnessNormalization", it.toString()) },
        edgeToRail.rememberFocus(bodyFocusMemory),
        description = "减少切歌时的音量落差，效果因音源而异",
    )
}
