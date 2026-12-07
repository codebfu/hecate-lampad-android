// Copyright (C) 2026 Gaultier HUBERT
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.codebfu.hecate.lampad

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.util.Log
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Accessibility service providing screen capture, gestures, global actions and
 * the UI tree. It only acts on behalf of signed Hecate commands routed through
 * [HostBridge]; it does not react to accessibility events.
 */
class LampadAccessibilityService : AccessibilityService() {
    companion object {
        private const val TAG = "HecateLampad"

        @Volatile
        var instance: LampadAccessibilityService? = null
            private set

        fun connected(): Boolean = instance != null

        fun require(): LampadAccessibilityService = instance
            ?: throw BridgeException(
                "no_active_gui_session",
                "enable the Hecate Lampad accessibility service (Settings → Accessibility)",
            )
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        Log.i(TAG, "accessibility service connected")
        NativeAgent.invalidateCapabilities()
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        instance = null
        NativeAgent.invalidateCapabilities()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    /** Software ARGB_8888 bitmap of the given display. */
    fun screenshot(displayId: Int = Display.DEFAULT_DISPLAY): Bitmap {
        repeat(5) {
            val latch = CountDownLatch(1)
            val success = AtomicReference<ScreenshotResult?>()
            val failure = AtomicReference<Int?>()
            takeScreenshot(displayId, mainExecutor, object : TakeScreenshotCallback {
                override fun onSuccess(result: ScreenshotResult) {
                    success.set(result)
                    latch.countDown()
                }

                override fun onFailure(errorCode: Int) {
                    failure.set(errorCode)
                    latch.countDown()
                }
            })
            if (!latch.await(10, TimeUnit.SECONDS)) {
                throw BridgeException("timeout", "screenshot timed out")
            }
            success.get()?.let { result ->
                val buffer = result.hardwareBuffer
                try {
                    val hardware = Bitmap.wrapHardwareBuffer(buffer, result.colorSpace)
                        ?: throw BridgeException("remote", "cannot wrap screenshot buffer")
                    return hardware.copy(Bitmap.Config.ARGB_8888, false)
                } finally {
                    buffer.close()
                }
            }
            when (failure.get()) {
                // Android rate-limits takeScreenshot (~3/s): wait and retry.
                ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT -> Thread.sleep(350)
                ERROR_TAKE_SCREENSHOT_SECURE_WINDOW ->
                    throw BridgeException("permission_denied", "a secure window (FLAG_SECURE) is on screen")
                ERROR_TAKE_SCREENSHOT_INVALID_DISPLAY ->
                    throw BridgeException("not_found", "invalid display $displayId")
                else -> throw BridgeException("remote", "takeScreenshot failed with code ${failure.get()}")
            }
        }
        throw BridgeException("timeout", "screenshot rate limited")
    }

    /** Dispatch a single-stroke gesture and wait for completion. */
    fun stroke(points: List<Pair<Float, Float>>, durationMs: Long, displayId: Int = Display.DEFAULT_DISPLAY) =
        gesture(listOf(Stroke(points, 0, durationMs.coerceIn(1, 60_000))), displayId)

    /** Dispatch strokes together (one per finger, multi-touch) and wait for completion. */
    fun gesture(strokes: List<Stroke>, displayId: Int = Display.DEFAULT_DISPLAY) {
        require(strokes.isNotEmpty() && strokes.all { it.points.isNotEmpty() })
        if (strokes.size > GestureDescription.getMaxStrokeCount()) {
            throw BridgeException("display_unsupported", "at most ${GestureDescription.getMaxStrokeCount()} fingers per gesture")
        }
        val builder = GestureDescription.Builder().setDisplayId(displayId)
        for (stroke in strokes) {
            val path = Path().apply {
                moveTo(stroke.points[0].first.coerceAtLeast(0f), stroke.points[0].second.coerceAtLeast(0f))
                for ((x, y) in stroke.points.drop(1)) lineTo(x.coerceAtLeast(0f), y.coerceAtLeast(0f))
            }
            builder.addStroke(GestureDescription.StrokeDescription(path, stroke.startMs, stroke.durationMs))
        }
        val gesture = builder.build()
        val durationMs = strokes.maxOf { it.startMs + it.durationMs }
        val latch = CountDownLatch(1)
        val completed = AtomicReference(false)
        val dispatched = dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(description: GestureDescription?) {
                completed.set(true)
                latch.countDown()
            }

            override fun onCancelled(description: GestureDescription?) {
                latch.countDown()
            }
        }, null)
        if (!dispatched) throw BridgeException("remote", "gesture dispatch rejected")
        if (!latch.await(durationMs + 5_000, TimeUnit.MILLISECONDS)) {
            throw BridgeException("timeout", "gesture did not complete")
        }
        if (!completed.get()) throw BridgeException("remote", "gesture cancelled")
    }

    fun tap(x: Float, y: Float, durationMs: Long = 60) = stroke(listOf(x to y), durationMs)

    fun global(action: Int) {
        if (!performGlobalAction(action)) {
            throw BridgeException("remote", "global action $action failed")
        }
    }

    fun focusedInput(): AccessibilityNodeInfo? =
        findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)

    fun interactiveWindows(): List<AccessibilityWindowInfo> = windows ?: emptyList()

    fun activeRoot(): AccessibilityNodeInfo? = rootInActiveWindow
}
