package tv.prism.remote

import java.io.Reader
import tv.prism.library.LibraryDocument
import android.content.Context
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

internal data class RemoteSessionHandlers(
    val snapshot: (clientId: String) -> String,
    val snapshotEncoder: ((clientId: String) -> (() -> String))? = null,
    val command: suspend (clientId: String, String) -> String,
    val exportBackup: (suspend (String) -> LibraryDocument)? = null,
    val importMusicFree: (suspend (clientId: String, String) -> PhoneHttpResponse)? = null,
    val restoreBackup: (suspend (clientId: String, Reader) -> PhoneHttpResponse)? = null,
    val diagnostics: (suspend () -> String?)? = null,
    val isPartyMode: () -> Boolean = { false },
)

internal class PhoneSessions(
    private val context: Context,
    private val themeProvider: () -> String = { "gold" },
    private val onStatus: (String) -> Unit,
) {
    internal var remoteSession by mutableStateOf<PhoneInput?>(null)
        private set
    internal var remoteSessionPartyMode by mutableStateOf(false)
        private set
    private var remoteSessionFactory: ((Boolean) -> RemoteSessionHandlers)? = null
    private var remoteAllowLoopbackWhenNonParty: Boolean = false
    private var formSession by mutableStateOf<PhoneInput?>(null)
    internal val activeSession: PhoneInput? get() = if (remoteMode) remoteSession else formSession
    /* The QR dialog is only the way in. Hiding it must not stop the server: the whole point
       of the remote is to use the phone while the TV stays unobstructed. */
    internal var dialogVisible by mutableStateOf(false)
    internal var remoteMode by mutableStateOf(false)
    internal var remoteEntry by mutableStateOf("play")
    internal var remoteConnectedCount by mutableIntStateOf(0)
        private set
    internal var remotePulseToken by mutableIntStateOf(0)
        private set
    internal var remoteAutoDismissArmed by mutableStateOf(false)
        private set
    internal var formOpened by mutableStateOf(false)
        private set
    internal var formSubmitted by mutableStateOf(false)
        private set
    internal var keepAliveForLocalBrowser: Boolean = false

    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val remoteClients = mutableMapOf<String, Long>()
    private var lastRemoteRenewAt = 0L
    private var remoteSessionStartedAt = 0L
    private var remoteTimeout: Runnable? = null
    private var remoteMaxTimeout: Runnable? = null
    private var remotePrune: Runnable? = null
    private var formTimeout: Runnable? = null
    internal var formTitle by mutableStateOf("手机代填")
    private var formReturn: (() -> Unit)? = null

    internal fun dismissActive() {
        val wasRemote = remoteMode
        val returnToForm = if (wasRemote) null else formReturn
        closeSession(wasRemote, graceful = wasRemote)
        if (wasRemote) onStatus("已结束手机遥控")
        returnToForm?.invoke()
    }

    internal fun hideRemoteDialog() {
        remoteAutoDismissArmed = false
        dialogVisible = false
    }

    private fun scheduleRemoteTimeout() {
        remoteTimeout?.let { handler.removeCallbacks(it) }
        val now = SystemClock.elapsedRealtime()
        lastRemoteRenewAt = now
        val remainingMax = (remoteSessionStartedAt + REMOTE_MAX_LIFETIME_MS - now).coerceAtLeast(0L)
        val delay = minOf(REMOTE_IDLE_MS, remainingMax)
        remoteTimeout = Runnable {
            closeSession(true)
            onStatus("手机遥控已过期，请重新打开")
        }.also { handler.postDelayed(it, delay) }
    }

    private fun pruneRemoteClients() {
        val cutoff = SystemClock.elapsedRealtime() - CLIENT_ACTIVE_MS
        val changed = remoteClients.entries.removeAll { it.value < cutoff }
        if (changed) remoteConnectedCount = remoteClients.size
        if (remoteSession != null) {
            remotePrune?.let { handler.removeCallbacks(it) }
            remotePrune = Runnable { pruneRemoteClients() }.also { handler.postDelayed(it, 5_000L) }
        }
    }

    private fun onRemoteActivity(session: PhoneInput, clientId: String) {
        if (remoteSession !== session) return
        val now = SystemClock.elapsedRealtime()
        val isNew = clientId !in remoteClients
        remoteClients[clientId] = now
        remoteConnectedCount = remoteClients.size
        if (isNew) {
            remotePulseToken++
            if (!dialogVisible) onStatus("已有手机连入遥控（共 ${remoteConnectedCount} 台）")
        }
        if (now - lastRemoteRenewAt >= 60_000L) scheduleRemoteTimeout()
    }

    private fun closeSession(remote: Boolean, graceful: Boolean = false) {
        val session = if (remote) remoteSession else formSession
        if (activeSession === session) {
            dialogVisible = false
            keepAliveForLocalBrowser = false
        }
        val timeout = if (remote) remoteTimeout else formTimeout
        timeout?.let { handler.removeCallbacks(it) }
        if (graceful) session?.revoke() else session?.close()
        if (remote) {
            remoteMaxTimeout?.let { handler.removeCallbacks(it) }
            remoteMaxTimeout = null
            remotePrune?.let { handler.removeCallbacks(it) }
            remotePrune = null
            remoteSession = null
            remoteTimeout = null
            remoteSessionStartedAt = 0L
            remoteClients.clear()
            remoteConnectedCount = 0
            remoteAutoDismissArmed = false
        } else {
            formSession = null
            formTimeout = null
            formReturn = null
            formOpened = false
            formSubmitted = false
        }
    }

    internal fun openForm(
        fields: List<Pair<String, String>>, initialValues: Map<String, String> = emptyMap(),
        title: String = "填写音源配置", message: String = "留空的配置项不修改。填写后回到电视确认并保存。",
        onReturn: () -> Unit = {}, onSubmit: (Map<String, String>) -> Unit,
    ) {
        closeSession(false)
        try {
            lateinit var form: PhoneInput
            form = PhoneInput(
                context = context,
                fields = fields,
                initialValues = initialValues,
                formTitle = title,
                formMessage = message,
                theme = themeProvider(),
                onClientActivity = { _, kind ->
                    if (formSession === form && kind == "page") formOpened = true
                },
            ) { values ->
                if (formSession === form) {
                    formSubmitted = true
                    onSubmit(values)
                    // Allow the QR confirmation pulse/checkmark to finish gracefully before closing.
                    handler.postDelayed({
                        if (formSession === form) {
                            val ret = formReturn
                            closeSession(false)
                            ret?.invoke()
                        }
                    }, 950L)
                }
            }
            formSession = form
            formTitle = title
            formReturn = onReturn
            formOpened = false
            formSubmitted = false
            remoteMode = false
            dialogVisible = true
            formTimeout = Runnable {
                val returnToField = formReturn.takeIf { activeSession === form && dialogVisible }
                closeSession(false)
                returnToField?.invoke()
                onStatus("扫码输入已过期，请重新打开")
            }.also { handler.postDelayed(it, 300_000) }
        } catch (e: Exception) { onStatus("无法启动手机输入：${e.message}") }
    }

    /* The remote panel is meant to stay open while someone browses the TV. It lives half an
       hour from the last phone heartbeat; hiding the QR only hides the dialog. */
    internal fun openRemote(
        partyOnly: Boolean = false,
        allowLoopbackFallback: Boolean = false,
        factory: (partyOnly: Boolean) -> RemoteSessionHandlers,
    ) {
        remoteSessionFactory = factory
        if (!partyOnly) remoteAllowLoopbackWhenNonParty = allowLoopbackFallback
        val handlers = factory(partyOnly)
        openRemote(
            snapshot = handlers.snapshot,
            snapshotEncoder = handlers.snapshotEncoder,
            command = handlers.command,
            partyOnly = partyOnly,
            exportBackup = handlers.exportBackup,
            importMusicFree = handlers.importMusicFree,
            restoreBackup = handlers.restoreBackup,
            diagnostics = handlers.diagnostics,
            isPartyMode = handlers.isPartyMode,
            allowLoopbackFallback = allowLoopbackFallback && !partyOnly,
        )
    }

    internal fun openRemote(
        snapshot: (clientId: String) -> String,
        command: suspend (clientId: String, String) -> String,
        partyOnly: Boolean = false,
        exportBackup: (suspend (String) -> LibraryDocument)? = null,
        importMusicFree: (suspend (clientId: String, String) -> PhoneHttpResponse)? = null,
        restoreBackup: (suspend (clientId: String, Reader) -> PhoneHttpResponse)? = null,
        diagnostics: (suspend () -> String?)? = null,
        isPartyMode: () -> Boolean = { partyOnly },
        snapshotEncoder: ((clientId: String) -> (() -> String))? = null,
        allowLoopbackFallback: Boolean = false,
    ) {
        closeSession(true)
        try {
            lateinit var session: PhoneInput
            session = PhoneInput(
                context = context,
                snapshot = snapshot,
                snapshotEncoder = snapshotEncoder,
                command = command,
                theme = themeProvider(),
                diagnostics = diagnostics,
                isPartyMode = isPartyMode,
                allowLoopbackFallback = allowLoopbackFallback && !partyOnly,
                /* Only count active /state and /action heartbeats carrying the tab's cid: the
                   initial HTML GET has no cid and would otherwise register a second IP|UA entry
                   for the same phone (and let scanner prefetches dismiss the QR prematurely). */
                onClientActivity = { clientId, kind ->
                    if (kind != "page") onRemoteActivity(session, clientId)
                },
                exportBackup = exportBackup,
                importMusicFree = importMusicFree,
                restoreBackup = restoreBackup,
            )
            remoteSession = session
            remoteSessionPartyMode = partyOnly
            remoteMode = true
            remoteAutoDismissArmed = true
            dialogVisible = true
            remoteSessionStartedAt = SystemClock.elapsedRealtime()
            remoteMaxTimeout = Runnable {
                if (remoteSession === session) {
                    closeSession(remote = true, graceful = true)
                    onStatus("手机遥控已达到最长有效期，请重新打开")
                }
            }.also { handler.postDelayed(it, REMOTE_MAX_LIFETIME_MS) }
            scheduleRemoteTimeout()
            pruneRemoteClients()
        } catch (e: Exception) { onStatus("无法启动手机遥控：${e.message}") }
    }

    /**
     * Revoke any active remote session whenever party mode toggles so guest credentials issued
     * during party mode can never escalate into full remote control after leaving party mode.
     * When the QR dialog is currently open, immediately mint a fresh token/QR for the new mode.
     */
    internal fun onPartyModeChanged(partyMode: Boolean) {
        if (remoteSession == null || remoteSessionPartyMode == partyMode) return
        val reopenDialog = dialogVisible && remoteMode
        val factory = remoteSessionFactory
        closeSession(remote = true, graceful = true)
        val reopened = reopenDialog && factory != null
        if (reopened) {
            openRemote(
                partyOnly = partyMode,
                allowLoopbackFallback = !partyMode && remoteAllowLoopbackWhenNonParty,
                factory = factory!!,
            )
        }
        onStatus(
            when {
                partyMode && reopened -> "已开启聚会点歌模式，旧连接已失效，请用新二维码扫码"
                partyMode -> "已开启聚会点歌模式，旧手机连接已断开，请重新打开遥控扫码"
                reopened -> "已退出聚会点歌模式，旧访客连接已失效，请用新二维码扫码"
                else -> "已退出聚会点歌模式，旧访客连接已断开，请重新打开遥控扫码"
            },
        )
    }

    fun showRemoteQr(): Boolean {
        if (remoteSession == null) return false
        remoteMode = true
        // Only auto-dismiss when no phone is connected yet; reopening while connected lets
        // another phone scan without closing in their face.
        remoteAutoDismissArmed = remoteConnectedCount == 0
        dialogVisible = true
        return true
    }

    fun closeForm() = closeSession(false)

    fun close() {
        keepAliveForLocalBrowser = false
        closeSession(false)
        closeSession(true)
    }

    private companion object {
        const val REMOTE_IDLE_MS = 1_800_000L
        const val REMOTE_MAX_LIFETIME_MS = 8L * 60L * 60L * 1000L
        const val CLIENT_ACTIVE_MS = 20_000L
    }
}
