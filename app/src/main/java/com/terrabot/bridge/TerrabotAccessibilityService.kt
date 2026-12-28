package com.terrabot.bridge

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.view.accessibility.AccessibilityEvent

class TerrabotAccessibilityService : AccessibilityService() {
    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit

    override fun onServiceConnected() { instance = this }

    private var overlay: OverlayController? = null

    override fun onDestroy() {
        overlay?.hide(); overlay = null
        if (instance === this) instance = null
        super.onDestroy()
    }

    companion object {
        @Volatile private var instance: TerrabotAccessibilityService? = null

        fun isRunning(): Boolean = instance != null

        fun showOverlay(): Boolean {
            val s = instance ?: return false
            val o = s.overlay ?: OverlayController(s).also { s.overlay = it }
            o.show()
            return true
        }

        fun tapAt(x: Float, y: Float): Boolean {
            val service = instance ?: return false
            val path = Path().apply { moveTo(x, y) }
            val gesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0, 80))
                .build()
            return service.dispatchGesture(gesture, null, null)
        }

        fun tapCenter(): Boolean {
            val service = instance ?: return false
            val m = service.resources.displayMetrics
            return tapAt(m.widthPixels / 2f, m.heightPixels / 2f)
        }
    }
}
