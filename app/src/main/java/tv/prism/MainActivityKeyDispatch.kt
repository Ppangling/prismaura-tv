package tv.prism

import android.content.Context
import android.util.Log
import android.view.KeyEvent
import android.view.inputmethod.InputMethodManager
import tv.prism.ui.widgets.ActiveInputSession
import tv.prism.ui.widgets.PointerHoverGate

internal fun MainActivity.onActivityWindowFocusChanged(hasFocus: Boolean) {
    if (!hasFocus) {
        repeatedDirection = KeyEvent.KEYCODE_UNKNOWN
        observedBackDown = false
        swallowedBackDown = false
    }
}

internal fun MainActivity.handleActivityKeyEvent(
    event: KeyEvent,
    callSuper: (KeyEvent) -> Boolean,
): Boolean {
    if (event.action == KeyEvent.ACTION_DOWN) PointerHoverGate.recordKeyDown()
    if (!isPluginsInitialized) return callSuper(event)
    // Consume the whole wake press; a fresh down also recovers from a missing key-up.
    if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
        wakeKeys.remove(event.keyCode)
        if (event.keyCode == KeyEvent.KEYCODE_BACK) {
            swallowedBackDown = false
            observedBackDown = false
        }
    }
    if (event.keyCode in wakeKeys) {
        if (event.action == KeyEvent.ACTION_UP) {
            wakeKeys.remove(event.keyCode)
            if (event.keyCode == KeyEvent.KEYCODE_BACK) {
                swallowedBackDown = false
                observedBackDown = false
            }
        }
        return true
    }
    val wakeKey = when (event.keyCode) {
        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER,
        KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE, KeyEvent.KEYCODE_DPAD_UP,
        KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
        KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_SEARCH,
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE,
        KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_PREVIOUS,
        KeyEvent.KEYCODE_MEDIA_STOP, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MEDIA_REWIND,
        KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BUTTON_SELECT -> true
        else -> false
    }
    if (playerScreenOff && playerOpen && wakeKey) {
        if (event.action == KeyEvent.ACTION_DOWN) {
            wakeKeys.add(event.keyCode)
            playerScreenOff = false
        }
        return true
    }
    when (event.keyCode) {
        KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
        KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
            if (event.action == KeyEvent.ACTION_UP && event.keyCode == repeatedDirection) {
                repeatedDirection = KeyEvent.KEYCODE_UNKNOWN
            } else if (event.action == KeyEvent.ACTION_DOWN) {
                if (event.repeatCount == 0) {
                    repeatedDirection = KeyEvent.KEYCODE_UNKNOWN
                    lastDirectionRepeatAt = 0
                } else {
                    repeatedDirection = event.keyCode
                    if (event.eventTime - lastDirectionRepeatAt < 42L) return true
                    lastDirectionRepeatAt = event.eventTime
                }
            }
        }
    }
    if (activeMv != null && event.keyCode in setOf(
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE,
            KeyEvent.KEYCODE_MEDIA_STOP, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MEDIA_REWIND,
            KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_PREVIOUS,
        )) {
        recoverDispatchWithFocus(event, callSuper)
        return true
    }
    if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
        when (event.keyCode) {
            KeyEvent.KEYCODE_MEDIA_NEXT -> { step(1); return true }
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> { step(-1); return true }
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> { togglePlayback(); return true }
            KeyEvent.KEYCODE_MEDIA_PAUSE -> { pausePlayback(); return true }
            KeyEvent.KEYCODE_MEDIA_PLAY -> { resumePlayback(); return true }
            KeyEvent.KEYCODE_SEARCH -> { page = "search"; return true }
        }
    }
    /* Remotes have a MENU key that long-press does not cover. Keep DOWN/UP cleanly consumed
       when Compose (Player/Queue/menus) handles it, and only fall back to opening Queue on
       non-player shell pages when no overlay or drawer is already open. */
    if (event.keyCode == KeyEvent.KEYCODE_MENU) {
        if (event.action == KeyEvent.ACTION_DOWN) {
            recoverDispatchWithFocus(event, callSuper)
            return true
        }
        if (event.action == KeyEvent.ACTION_UP) {
            if (recoverDispatchWithFocus(event, callSuper)) return true
            val anyOverlayOpen = queueOpen || radioMenuOpen || updateDialogOpen ||
                phoneSessions.dialogVisible || pluginReplacements.isNotEmpty() || remoteConfirmation != null
            if (!event.isCanceled && !playerOpen && !anyOverlayOpen && activeMv == null && queue.isNotEmpty()) {
                queueOpen = true
            }
            return true
        }
    }
    if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_DOWN) {
        observedBackDown = true
        /* A read-only focused text field (not actively editing) on TV can still hold an IME
           target that swallows the first BACK; clear only that idle connection so BACK leaves
           the page in one press, while active editing lets Input's BackHandler dismiss the IME
           first without leaving the current page. */
        if (activeDeviceProfile.isTv && !ActiveInputSession.isEditing) {
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            if (imm?.isAcceptingText == true) imm.hideSoftInputFromWindow(window.decorView.windowToken, 0)
        }
    }
    val dispatched = recoverDispatchWithFocus(event, callSuper)
    // Some TV keyboards leave BACK's release unhandled by the platform back bridge.
    // Child players/dialogs keep their handled events; only an unhandled release whose
    // matching DOWN was seen by this window falls back.
    if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
        val matchedDown = observedBackDown
        observedBackDown = false
        if (!dispatched && matchedDown && !event.isCanceled) {
            onBackPressedDispatcher.onBackPressed()
            return true
        }
    }
    return dispatched
}

internal fun MainActivity.recoverDispatchWithFocus(
    event: KeyEvent,
    callSuper: (KeyEvent) -> Boolean,
): Boolean {
    return try {
        callSuper(event)
    } catch (e: IllegalStateException) {
        val noActiveFocus = e.message == "Event can't be processed because we do not have an active focus target."
        val detachedTarget = e.message?.contains("FocusRequester is not initialized") == true
        if (!noActiveFocus && !detachedTarget) throw e
        if (event.action == KeyEvent.ACTION_DOWN) wakeKeys.add(event.keyCode)
        if (noActiveFocus) {
            // Android can still consider the Compose view focused after its internal
            // target disappears. Reacquire view focus after the current dispatch finishes.
            val owner = currentFocus ?: window.decorView
            owner.post {
                if (!isFinishing && !isDestroyed && owner.isAttachedToWindow && owner.hasWindowFocus()) {
                    owner.clearFocus()
                    owner.requestFocus()
                }
            }
            focusRecovery++
            /* BACK／菜单不重放：换了上下文再做一次就串味了。 */
            if (event.action == KeyEvent.ACTION_DOWN && !replaying && event.keyCode in replayableKeys) replayKey = KeyEvent(event)
        }
        /* BACK is the one key that must never be dropped: a detail whose focused node
           was just replaced would otherwise need a second press to go back at all. */
        if (event.keyCode == KeyEvent.KEYCODE_BACK) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                if (!swallowedBackDown) {
                    swallowedBackDown = true
                    onBackPressedDispatcher.onBackPressed()
                }
            } else if (event.action == KeyEvent.ACTION_UP) {
                val matchedDown = swallowedBackDown
                swallowedBackDown = false
                if (!matchedDown && !event.isCanceled) {
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        }
        Log.w("PrismFocus", "焦点暂不可用，忽略本次按键 ${event.keyCode}；恢复焦点=$noActiveFocus")
        true
    }
}
