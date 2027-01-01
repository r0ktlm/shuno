package app.shuno.voice.typing

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.graphics.Region
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import app.shuno.voice.bubble.IntBox
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class WindowEnvironment(
    val imeBox: IntBox? = null,
    val focusedBox: IntBox? = null,
    val isPasswordFocused: Boolean = false,
    val activePackage: String? = null,
)

/**
 * Accessibility service for keyboard avoidance and voice-typing insertion (Section 9.7).
 * Never saves, logs, or transmits anything read from other apps.
 */
class ShunoAccessibilityService : AccessibilityService() {

    private val handler = Handler(Looper.getMainLooper())
    private val recheckRunnables = mutableListOf<Runnable>()

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        _connected.value = true
        refreshEnvironment()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOWS_CHANGED,
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            AccessibilityEvent.TYPE_VIEW_FOCUSED,
            -> {
                refreshEnvironment()
                // Keyboards slide in asynchronously; recheck at 100, 250, and 500 ms (Section 9.5)
                scheduleRechecks()
            }
        }
    }

    override fun onInterrupt() {
        // Nothing to interrupt
    }

    override fun onDestroy() {
        cancelRechecks()
        if (instance === this) {
            instance = null
        }
        _connected.value = false
        _environment.value = WindowEnvironment()
        super.onDestroy()
    }

    private fun scheduleRechecks() {
        cancelRechecks()
        for (delayMs in longArrayOf(100L, 250L, 500L)) {
            val r = Runnable { refreshEnvironment() }
            recheckRunnables.add(r)
            handler.postDelayed(r, delayMs)
        }
    }

    private fun cancelRechecks() {
        recheckRunnables.forEach { handler.removeCallbacks(it) }
        recheckRunnables.clear()
    }

    fun refreshEnvironment() {
        val ime = findImeBounds()
        val focused = findFocusedEditableNode()
        val focusedBox = focused?.let { node ->
            val r = Rect()
            node.getBoundsInScreen(r)
            if (!r.isEmpty) IntBox(r.left, r.top, r.right, r.bottom) else null
        }
        val isPassword = focused?.isPassword == true
        val pkg = currentActivePackage()

        _environment.value = WindowEnvironment(
            imeBox = ime,
            focusedBox = focusedBox,
            isPasswordFocused = isPassword,
            activePackage = pkg,
        )
    }

    fun currentActivePackage(): String? {
        return try {
            rootInActiveWindow?.packageName?.toString()
        } catch (_: Throwable) {
            null
        }
    }

    fun findFocusedEditableNode(): AccessibilityNodeInfo? {
        return try {
            val focus = findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            if (focus != null && (focus.isEditable || focus.isPassword)) {
                focus
            } else {
                null
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun findImeBounds(): IntBox? {
        val winList = try {
            windows
        } catch (_: Throwable) {
            return null
        } ?: return null

        for (w in winList) {
            if (w.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD) {
                val rect = Rect()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    val region = Region()
                    w.getRegionInScreen(region)
                    if (!region.isEmpty) {
                        region.getBounds(rect)
                    } else {
                        w.getBoundsInScreen(rect)
                    }
                } else {
                    w.getBoundsInScreen(rect)
                }
                if (!rect.isEmpty && rect.height() > 60) {
                    return IntBox(rect.left, rect.top, rect.right, rect.bottom)
                }
            }
        }
        return null
    }

    companion object {
        @Volatile
        var instance: ShunoAccessibilityService? = null
            private set

        private val _connected = MutableStateFlow(false)
        val connected: StateFlow<Boolean> = _connected.asStateFlow()

        private val _environment = MutableStateFlow(WindowEnvironment())
        val environment: StateFlow<WindowEnvironment> = _environment.asStateFlow()
    }
}
