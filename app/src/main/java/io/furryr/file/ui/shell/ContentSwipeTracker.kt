package io.furryr.file.ui.shell

import android.graphics.RectF
import android.view.MotionEvent

/**
 * Observes activity touches without consuming them and reports vertical drags
 * that begin inside the content area. Native children (WebView, terminals) and
 * Compose lists both pass through Activity.dispatchTouchEvent, so one observer
 * covers every renderer.
 */
object ContentSwipeTracker {
    @Volatile
    var contentBounds: RectF? = null

    @Volatile
    var listener: ((Float) -> Unit)? = null

    private var tracking = false
    private var lastY = 0f

    fun onTouch(event: MotionEvent) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val bounds = contentBounds
                tracking = bounds?.contains(event.x, event.y) ?: true
                lastY = event.y
            }
            MotionEvent.ACTION_MOVE -> {
                if (!tracking) return
                val y = event.y
                val dy = y - lastY
                lastY = y
                if (dy != 0f) listener?.invoke(dy)
            }
            MotionEvent.ACTION_UP,
            MotionEvent.ACTION_CANCEL,
            MotionEvent.ACTION_POINTER_DOWN,
            MotionEvent.ACTION_POINTER_UP -> {
                tracking = false
            }
        }
    }
}
