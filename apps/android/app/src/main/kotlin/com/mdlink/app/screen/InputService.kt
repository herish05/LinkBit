package com.mdlink.app.screen

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Point
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.mdlink.app.App
import com.mdlink.core.Msg

/** Optional remote control, enabled by the user in Android's accessibility settings. Reads nothing by itself. */
class InputService : AccessibilityService() {
    override fun onServiceConnected() { active = this; on.value = true; App.self.scope.launchStatus() }
    override fun onUnbind(i: android.content.Intent?): Boolean { active = null; on.value = false; App.self.scope.launchStatus(); return false }
    override fun onAccessibilityEvent(e: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    fun perform(m: Msg.RemoteInput) {
        val size = Point()
        @Suppress("DEPRECATION") getSystemService(WindowManager::class.java).defaultDisplay.getRealSize(size)
        fun px(f: Float) = (f.coerceIn(0f, 1f) * (size.x - 1))
        fun py(f: Float) = (f.coerceIn(0f, 1f) * (size.y - 1))
        when (m.action) {
            "tap" -> gesture(Path().apply { moveTo(px(m.x), py(m.y)) }, 40)
            "long" -> gesture(Path().apply { moveTo(px(m.x), py(m.y)) }, 700)
            "swipe" -> gesture(Path().apply { moveTo(px(m.x), py(m.y)); lineTo(px(m.x2), py(m.y2)) }, m.ms.coerceIn(50, 3000).toLong())
            "back" -> performGlobalAction(GLOBAL_ACTION_BACK)
            "home" -> performGlobalAction(GLOBAL_ACTION_HOME)
            "recents" -> performGlobalAction(GLOBAL_ACTION_RECENTS)
            "text" -> edit { old, a, b -> old.replaceRange(a, b, m.text) to a + m.text.length }
            "backspace" -> edit { old, a, b ->
                val from = if (a == b) (a - 1).coerceAtLeast(0) else a
                old.removeRange(from, b) to from
            }
            "enter" -> if (Build.VERSION.SDK_INT >= 30) field()?.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        }
    }

    /** Takes a picture of the screen, when the user's hand asks for it. Private windows cannot be read. */
    @androidx.annotation.RequiresApi(30)
    fun shot(done: (android.graphics.Bitmap?, String) -> Unit) = takeScreenshot(android.view.Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
        override fun onSuccess(r: ScreenshotResult) {
            // Copied out of graphics memory, so it can be saved and drawn.
            val b = r.hardwareBuffer.use { h -> android.graphics.Bitmap.wrapHardwareBuffer(h, r.colorSpace)?.copy(android.graphics.Bitmap.Config.ARGB_8888, false) }
            done(b, "The screen could not be read.")
        }
        override fun onFailure(code: Int) = done(null, if (code == 6) "This app does not allow pictures of its screen." else "The screen could not be read. Try again.")
    })

    private fun gesture(p: Path, ms: Long) {
        dispatchGesture(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(p, 0, ms)).build(), null, null)
    }

    private fun field() = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable }

    private fun edit(f: (String, Int, Int) -> Pair<String, Int>) {
        val n = field() ?: return
        // A hint is reported as text; password fields hide theirs, so they can only be appended to blindly.
        val old = if (n.isShowingHintText) "" else n.text?.toString().orEmpty()
        val a = n.textSelectionStart.takeIf { it in 0..old.length } ?: old.length
        val b = n.textSelectionEnd.takeIf { it in a..old.length } ?: a
        val (text, cursor) = f(old, a, b)
        n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) })
        n.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, cursor); putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, cursor)
        })
    }

    private fun kotlinx.coroutines.CoroutineScope.launchStatus() = App.self.act { it.broadcastStatus() }

    companion object {
        @Volatile var active: InputService? = null; private set
        val on = kotlinx.coroutines.flow.MutableStateFlow(false)
    }
}
