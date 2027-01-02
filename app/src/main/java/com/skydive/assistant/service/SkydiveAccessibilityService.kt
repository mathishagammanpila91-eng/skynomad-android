package com.skydive.assistant.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.skydive.assistant.SkydiveApp
import com.skydive.assistant.data.ScreenNode
import com.skydive.assistant.safety.AppRules
import com.skydive.assistant.safety.HandOver
import com.skydive.assistant.safety.SensitiveText
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.Executors
import kotlin.coroutines.resume

class SkydiveAccessibilityService : AccessibilityService() {

    private val screenshotExecutor = Executors.newSingleThreadExecutor()

    @Volatile
    private var suppressTakeoverUntilMs: Long = 0L

    @Volatile
    private var lastAgentTap: Triple<Long, Int, Int>? = null

    var onUserTakeoverDetected: (() -> Unit)? = null

    /** Told the moment a "Don't allow" app shows up, so a running task can stop. */
    var onBlockedApp: ((String) -> Unit)? = null

    private val rules: AppRules get() = SkydiveApp.instance.appRules

    /** When a "Don't allow" app or a hidden message was last on screen: older capture frames are thrown away. */
    @Volatile
    var privateSeenAtNanos: Long = 0L
        private set

    private fun appWindows() = windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }

    /** The name of a "Don't allow" app that is visible anywhere, split screen included, or null. */
    fun blockedApp(): String? {
        val packages = appWindows().mapNotNull { it.root?.packageName?.toString() } + listOfNotNull(rootInActiveWindow?.packageName?.toString())
        val blocked = packages.firstOrNull { it != packageName && rules.isBlocked(it) } ?: return null
        privateSeenAtNanos = System.nanoTime()
        return rules.label(blocked)
    }

    /**
     * A notification shade or pop-up is showing and it might hold a blocked app's notification. Without
     * notification access there is no telling what is in it, so it counts as private.
     */
    private fun privatePanel(): Boolean {
        val screenHeight = resources.displayMetrics.heightPixels
        val panel = windows.any { w ->
            w.type == AccessibilityWindowInfo.TYPE_SYSTEM && w.root?.packageName == "com.android.systemui" &&
                Rect().also { w.getBoundsInScreen(it) }.height() > screenHeight * 0.12f
        }
        if (!panel) return false
        return NotificationReader.instance?.hasPrivate() ?: true
    }

    /** True while nothing on the screen may be read, captured or touched. */
    private fun offLimits(): Boolean = handsOff || blockedApp() != null

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        val app = SkydiveApp.instance
        app.sessionManager.updateState { it.copy(isAccessibilityConnected = true) }
        if (app.sessionManager.state.value.isOverlayActive) {
            attachOverlayHere()
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event ?: return
        val pkg = event.packageName?.toString().orEmpty()
        // Never treat our own overlay taps as user takeover
        if (pkg == packageName) return

        val type = event.eventType
        if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED || type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
            val listener = onBlockedApp
            if (listener != null && pkg.isNotEmpty() && rules.isBlocked(pkg)) blockedApp()?.let { listener(it) }
        }
        // Waiting for the user to sign in or pay: their taps are not looked at.
        if (handsOff) return
        val teacher = SkydiveApp.instance.teacher
        if (teacher.active && type == AccessibilityEvent.TYPE_VIEW_CLICKED && pkg.isNotEmpty()) {
            when {
                rules.isBlocked(pkg) -> teacher.abort("${rules.label(pkg)} is set to \"Don't allow\".")
                rules.isSystemScreen(pkg) -> Unit // home screen, keyboard, system panels
                HandOver.detect(snapshotScreenNodes(300)) != null -> teacher.abort("A sign-in or payment screen came up.")
                else -> teacher.record(event, pkg)
            }
        }

        val now = System.currentTimeMillis()
        if (now < suppressTakeoverUntilMs) return

        if (type == AccessibilityEvent.TYPE_VIEW_CLICKED ||
            type == AccessibilityEvent.TYPE_TOUCH_INTERACTION_START
        ) {
            if (type == AccessibilityEvent.TYPE_VIEW_CLICKED && isEchoOfAgentTap(event, now)) return
            onUserTakeoverDetected?.invoke()
        }
    }

    /** Slow apps report the agent's own tap seconds later; that is not the user taking over. */
    private fun isEchoOfAgentTap(event: AccessibilityEvent, now: Long): Boolean {
        val (at, x, y) = lastAgentTap ?: return false
        if (now - at > 5_000L) return false
        val source = event.source ?: return true // the tapped view is already gone
        return Rect().also { source.getBoundsInScreen(it) }.contains(x, y)
    }

    /** The user's own presses on the fingerprint screen are not them taking over. */
    fun ignoreTouches(ms: Long) {
        suppressTakeoverUntilMs = System.currentTimeMillis() + ms
    }

    override fun onInterrupt() {
        // No-op
    }

    override fun onDestroy() {
        super.onDestroy()
        instance = null
        val app = SkydiveApp.instance
        app.sessionManager.updateState { it.copy(isAccessibilityConnected = false) }
        screenshotExecutor.shutdownNow()
    }

    fun attachOverlayHere() {
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        SkydiveApp.instance.overlayController.attach(wm, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)
    }

    fun markAgentGestureWindow(durationMs: Long) {
        suppressTakeoverUntilMs = System.currentTimeMillis() + durationMs + 550L
    }

    fun snapshotScreenNodes(maxNodes: Int = 140): List<ScreenNode> {
        val out = ArrayList<ScreenNode>(maxNodes)
        val roots = ArrayList<AccessibilityNodeInfo>()
        if (offLimits()) return out
        if (appRoot()?.packageName == "com.android.systemui" && privatePanel()) return out

        val activeRoot = appRoot()
        if (activeRoot != null) roots.add(activeRoot)

        // Include other visible non-system-bar windows (e.g., dialogs, keyboards if helpful)
        for (win in windows) {
            val r = win.root ?: continue
            if (r.packageName?.toString() == packageName) {
                // Only include our app window when user is actually interacting inside MainActivity/Playground
                if (activeRoot?.packageName?.toString() == packageName) {
                    if (roots.none { it == r }) roots.add(r)
                }
                continue
            }
            if (win.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION &&
                roots.none { it == r }
            ) {
                roots.add(r)
            }
        }

        var nextId = 1
        fun walk(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || out.size >= maxNodes || depth > 22) return
            if (!node.isVisibleToUser) return

            val bounds = Rect()
            node.getBoundsInScreen(bounds)
            val validBounds = bounds.width() > 6 && bounds.height() > 6

            val text = node.text?.toString()?.trim().orEmpty()
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                node.hintText?.toString()?.trim().orEmpty()
            } else ""
            var label = when {
                text.isNotEmpty() -> text
                desc.isNotEmpty() -> desc
                hint.isNotEmpty() -> hint
                else -> ""
            }
            // What was typed into a password, code or card field is never read.
            if (node.isEditable && HandOver.secret(node.isPassword, "$hint $desc ${node.viewIdResourceName.orEmpty()}")) label = hint.ifEmpty { desc }
            if (!node.isEditable && SensitiveText.looksSensitive(label)) {
                label = SensitiveText.HIDDEN
                privateSeenAtNanos = System.nanoTime()
            }

            val interactive = node.isClickable || node.isEditable || node.isCheckable || node.isScrollable
            val viewIdShort = node.viewIdResourceName?.substringAfterLast('/') ?: ""
            val hasUsefulId = viewIdShort.contains("search", ignoreCase = true) ||
                viewIdShort.contains("menu_item", ignoreCase = true) ||
                viewIdShort.contains("query", ignoreCase = true)
            if (validBounds && (interactive || hasUsefulId || (label.isNotEmpty() && label.length <= 90))) {
                out.add(
                    ScreenNode(
                        id = nextId++,
                        label = label.take(MAX_LABEL),
                        className = node.className?.toString().orEmpty(),
                        viewId = viewIdShort,
                        bounds = bounds,
                        clickable = node.isClickable,
                        editable = node.isEditable,
                        scrollable = node.isScrollable,
                        checkable = node.isCheckable,
                        checked = node.isChecked,
                        password = node.isPassword,
                        hint = hint.take(MAX_LABEL)
                    )
                )
            }

            val count = node.childCount
            for (i in 0 until count) {
                walk(node.getChild(i), depth + 1)
                if (out.size >= maxNodes) break
            }
        }

        for (root in roots) {
            walk(root, 0)
        }
        return out
    }

    /** All readable text of the app in front, top to bottom, at full length. */
    fun readText(): List<String> {
        val out = ArrayList<String>()
        if (offLimits() || (appRoot()?.packageName == "com.android.systemui" && privatePanel())) return out
        fun walk(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 40 || out.size > 600 || !node.isVisibleToUser || node.isPassword) return
            (node.text ?: node.contentDescription)?.toString()?.trim()?.takeIf { it.length > 1 && !node.isEditable && !SensitiveText.looksSensitive(it) }?.let { if (out.lastOrNull() != it) out.add(it) }
            for (i in 0 until node.childCount) walk(node.getChild(i), depth + 1)
        }
        walk(appRoot(), 0)
        return out
    }

    /** The app being worked in. Android calls our own floating bar the active window just after something was typed into it. */
    private fun appRoot(): AccessibilityNodeInfo? = rootInActiveWindow?.takeIf { it.packageName != packageName }
        ?: runCatching { windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }?.root }.getOrNull()
        ?: rootInActiveWindow

    fun getActivePackageName(): String {
        return appRoot()?.packageName?.toString().orEmpty()
    }

    suspend fun performTap(x: Float, y: Float, durationMs: Long = 65L): Boolean {
        // Granting permissions and installing apps is for the user's own finger, whatever a command or the AI says.
        val front = getActivePackageName()
        if ("permissioncontroller" in front || "packageinstaller" in front) return false
        if (offLimits() || onOwnSettings(front) || isBlockedIcon(front, x.toInt(), y.toInt())) return false
        if (refuseForTest?.invoke() == true) return false
        markAgentGestureWindow(durationMs)
        lastAgentTap = Triple(System.currentTimeMillis(), x.toInt(), y.toInt())
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs.coerceIn(40L, 1200L))
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGestureAwait(gesture)
    }

    /** Skynomad never changes its own safety settings. */
    private fun onOwnSettings(front: String) = settingsOpen && front == packageName

    /** A blocked app's icon on the home screen or share sheet: pressing it would open the app. */
    private fun isBlockedIcon(front: String, x: Int, y: Int): Boolean {
        if (!rules.opensApps(front)) return false
        val blocked = rules.blockedLabels()
        if (blocked.isEmpty()) return false
        return snapshotScreenNodes().any { it.bounds.contains(x, y) && it.label.lowercase() in blocked }
    }

    suspend fun performSwipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long = 320L): Boolean {
        if (offLimits() || onOwnSettings(getActivePackageName())) return false
        markAgentGestureWindow(durationMs)
        val path = Path().apply {
            moveTo(x1, y1)
            lineTo(x2, y2)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs.coerceIn(120L, 1400L))
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGestureAwait(gesture)
    }

    private suspend fun dispatchGestureAwait(gesture: GestureDescription): Boolean =
        // Our own floating bar must not swallow taps meant for the app under it.
        SkydiveApp.instance.overlayController.withHudPassthrough { dispatchGestureRaw(gesture) }

    private suspend fun dispatchGestureRaw(gesture: GestureDescription): Boolean {
        return suspendCancellableCoroutine { cont ->
            val ok = dispatchGesture(
                gesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(true)
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(false)
                    }
                },
                null
            )
            if (!ok && cont.isActive) cont.resume(false)
        }
    }

    fun typeTextIntoFocused(text: String, targetX: Float = -1f, targetY: Float = -1f, submit: Boolean = false): Boolean {
        markAgentGestureWindow(450L)
        if (offLimits() || onOwnSettings(getActivePackageName())) return false
        val root = appRoot() ?: return false

        val targetNode: AccessibilityNodeInfo? = if (targetX >= 0f && targetY >= 0f) {
            findEditableAt(root, targetX.toInt(), targetY.toInt())
                ?: root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                ?: findFirstEditable(root)
        } else {
            root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: findFirstEditable(root)
        }

        if (targetNode == null) return false
        // Passwords, codes and card details are the user's to type.
        if (HandOver.secret(targetNode.isPassword, "${targetNode.hintText ?: ""} ${targetNode.contentDescription ?: ""} ${targetNode.viewIdResourceName.orEmpty()}")) return false
        targetNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        val ok = targetNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        if (submit && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching {
                targetNode.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
            }
        }
        return ok
    }

    private fun findEditableAt(node: AccessibilityNodeInfo?, x: Int, y: Int): AccessibilityNodeInfo? {
        node ?: return null
        val r = Rect()
        node.getBoundsInScreen(r)
        if (!r.contains(x, y)) return null
        for (i in 0 until node.childCount) {
            val found = findEditableAt(node.getChild(i), x, y)
            if (found != null) return found
        }
        return if (node.isEditable) node else null
    }

    private fun findFirstEditable(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        node ?: return null
        if (node.isEditable && node.isVisibleToUser) return node
        for (i in 0 until node.childCount) {
            val found = findFirstEditable(node.getChild(i))
            if (found != null) return found
        }
        return null
    }

    fun performGlobal(kind: String): Boolean {
        // Home only leaves an app, so it stays possible.
        if (!kind.equals("home", true) && offLimits()) return false
        if (refuseForTest?.invoke() == true) return false
        markAgentGestureWindow(400L)
        return when (kind.lowercase()) {
            "back" -> performGlobalAction(GLOBAL_ACTION_BACK)
            "home" -> performGlobalAction(GLOBAL_ACTION_HOME)
            "recents", "apps", "overview" -> performGlobalAction(GLOBAL_ACTION_RECENTS)
            "notifications", "shade" -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
            "quick_settings" -> performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
            "split_screen" -> performGlobalAction(GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN)
            "screenshot" -> Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT)
            else -> false
        }
    }

    /** No picture of a blocked app, a hidden message, a sign-in screen or a window that can't be identified. */
    fun mayCapture(): Boolean {
        if (offLimits() || privatePanel()) return false
        if (appWindows().any { it.root == null }) return false
        val nodes = snapshotScreenNodes(300)
        return HandOver.detect(nodes) == null && nodes.none { it.label == SensitiveText.HIDDEN }
    }

    fun captureScreenBitmap(callback: (Bitmap?) -> Unit) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || !mayCapture()) {
            callback(null)
            return
        }
        runCatching {
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                screenshotExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(screenshot: ScreenshotResult) {
                        val bmp = runCatching {
                            val hw = Bitmap.wrapHardwareBuffer(screenshot.hardwareBuffer, screenshot.colorSpace)
                            val copy = hw?.copy(Bitmap.Config.ARGB_8888, false)
                            hw?.recycle()
                            screenshot.hardwareBuffer.close()
                            copy
                        }.getOrNull()
                        // Looked at again: a blocked app may have opened while the picture was taken.
                        if (mayCapture()) callback(bmp) else {
                            bmp?.recycle()
                            callback(null)
                        }
                    }

                    override fun onFailure(errorCode: Int) {
                        callback(null)
                    }
                }
            )
        }.onFailure {
            callback(null)
        }
    }

    companion object {
        const val MAX_LABEL = 200

        @Volatile
        var instance: SkydiveAccessibilityService? = null
            private set

        /** The user is signing in or paying: nothing is read, captured or pressed until they say continue. */
        @Volatile
        var handsOff = false

        /** Skynomad's own settings screen is showing. */
        @Volatile
        var settingsOpen = false

        /** Set by the emulator tests to make Android refuse a press. Never set in a release. */
        @Volatile
        var refuseForTest: (() -> Boolean)? = null
    }
}
