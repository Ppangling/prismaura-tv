package tv.prism.ui

import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.view.InputDevice
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

val VALID_UI_SCALES = setOf("auto", "100", "125", "150", "175", "200")
val VALID_EDGE_PADDINGS = setOf(0, 16, 32, 48)
val VALID_CONTROL_MODES = setOf("auto", "remote", "touch")

data class DeviceProfile(
    val isTv: Boolean = true,
    val touchFirst: Boolean = false,
)

val LocalDeviceProfile = compositionLocalOf { DeviceProfile() }
val LocalPrismDensity = compositionLocalOf<Density?> { null }
val LocalPrismEdgePadding = compositionLocalOf { 0.dp }

fun hasPhysicalTouchscreen(
    context: Context,
    config: Configuration = context.resources.configuration,
): Boolean {
    if (!context.packageManager.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)) return false
    if (config.touchscreen != Configuration.TOUCHSCREEN_FINGER) return false
    return InputDevice.getDeviceIds().any { id ->
        val dev = InputDevice.getDevice(id)
        dev != null && !dev.isVirtual &&
            (dev.sources and InputDevice.SOURCE_TOUCHSCREEN) == InputDevice.SOURCE_TOUCHSCREEN
    }
}

fun isTelevisionDevice(
    context: Context,
    config: Configuration = context.resources.configuration,
): Boolean {
    val uiType = config.uiMode and Configuration.UI_MODE_TYPE_MASK
    return uiType == Configuration.UI_MODE_TYPE_TELEVISION ||
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK) ||
        (uiType != Configuration.UI_MODE_TYPE_CAR && !hasPhysicalTouchscreen(context, config))
}

fun resolveDeviceProfile(
    context: Context,
    controlMode: String,
    config: Configuration = context.resources.configuration,
): DeviceProfile {
    val isTv = isTelevisionDevice(context, config)
    val touchFirst = when (controlMode) {
        "touch" -> true
        "remote" -> false
        else -> !isTv && hasPhysicalTouchscreen(context, config)
    }
    return DeviceProfile(
        isTv = isTv,
        touchFirst = touchFirst,
    )
}

fun describeDetectedDevice(profile: DeviceProfile, effectiveScale: Float): String {
    val detected = when {
        profile.isTv -> "电视/大屏"
        profile.touchFirst -> "触控设备"
        else -> "指针/键鼠"
    }
    return "当前生效：${(effectiveScale * 100).roundToInt()}% · 自动识别：$detected"
}

fun resolveUiScale(
    pref: String,
    context: Context,
    config: Configuration = context.resources.configuration,
): Float = when (pref) {
    "100", "125", "150", "175", "200" -> pref.toFloat() / 100f
    else -> {
        if (isTelevisionDevice(context, config) || !hasPhysicalTouchscreen(context, config)) {
            1.0f
        } else {
            val longEdge = maxOf(config.screenWidthDp, config.screenHeightDp)
            when {
                longEdge >= 1200 -> 1.5f
                longEdge >= 1020 -> 1.25f
                else -> 1.0f
            }
        }
    }
}

fun adaptiveSheetGridColumns(containerMaxWidth: Dp): Int =
    (((containerMaxWidth - 10.dp) / 142.dp).toInt()).coerceIn(2, 6)
