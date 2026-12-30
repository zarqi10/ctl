package com.touchbridge.app.service

import android.annotation.SuppressLint
import android.hardware.input.InputManager
import android.view.InputDevice
import android.view.InputEvent
import android.view.MotionEvent
import com.touchbridge.app.IPrivilegedInput
import java.lang.reflect.Method

/**
 * Executed inside Shizuku's privileged shell-UID process (no root required).
 * Injects MotionEvents through Android's InputManager API for continuous multi-touch.
 */
class PrivilegedInputService : IPrivilegedInput.Stub() {

    private val inputManagerInstance: Any? by lazy {
        runCatching {
            val clazz = Class.forName("android.hardware.input.InputManagerGlobal")
            clazz.getMethod("getInstance").invoke(null)
        }.getOrElse {
            runCatching {
                InputManager::class.java.getMethod("getInstance").invoke(null)
            }.getOrNull()
        }
    }

    private val injectMethod: Method? by lazy {
        inputManagerInstance?.javaClass?.getMethod(
            "injectInputEvent",
            InputEvent::class.java,
            Int::class.javaPrimitiveType
        )
    }

    override fun ping(): Boolean = inputManagerInstance != null && injectMethod != null

    override fun injectMotionDown(
        pointerId: Int,
        x: Float,
        y: Float,
        downTime: Long,
        eventTime: Long
    ): Boolean = injectMultiTouch(
        action = MotionEvent.ACTION_DOWN,
        actionIndex = 0,
        pointerIds = intArrayOf(pointerId),
        xs = floatArrayOf(x),
        ys = floatArrayOf(y),
        downTime = downTime,
        eventTime = eventTime
    )

    override fun injectMotionMove(
        pointerId: Int,
        x: Float,
        y: Float,
        downTime: Long,
        eventTime: Long
    ): Boolean = injectMultiTouch(
        action = MotionEvent.ACTION_MOVE,
        actionIndex = 0,
        pointerIds = intArrayOf(pointerId),
        xs = floatArrayOf(x),
        ys = floatArrayOf(y),
        downTime = downTime,
        eventTime = eventTime
    )

    override fun injectMotionUp(
        pointerId: Int,
        x: Float,
        y: Float,
        downTime: Long,
        eventTime: Long
    ): Boolean = injectMultiTouch(
        action = MotionEvent.ACTION_UP,
        actionIndex = 0,
        pointerIds = intArrayOf(pointerId),
        xs = floatArrayOf(x),
        ys = floatArrayOf(y),
        downTime = downTime,
        eventTime = eventTime
    )

    @SuppressLint("Recycle")
    override fun injectMultiTouch(
        action: Int,
        actionIndex: Int,
        pointerIds: IntArray,
        xs: FloatArray,
        ys: FloatArray,
        downTime: Long,
        eventTime: Long
    ): Boolean {
        val manager = inputManagerInstance ?: return false
        val method = injectMethod ?: return false
        if (pointerIds.isEmpty() || pointerIds.size != xs.size || xs.size != ys.size) return false

        val count = pointerIds.size
        val properties = Array(count) { i ->
            MotionEvent.PointerProperties().apply {
                id = pointerIds[i]
                toolType = MotionEvent.TOOL_TYPE_FINGER
            }
        }
        val coords = Array(count) { i ->
            MotionEvent.PointerCoords().apply {
                x = xs[i]
                y = ys[i]
                pressure = 1.0f
                size = 1.0f
            }
        }

        val maskedAction = if (count > 1 && (action == MotionEvent.ACTION_POINTER_DOWN || action == MotionEvent.ACTION_POINTER_UP)) {
            action or (actionIndex shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
        } else {
            action
        }

        val event = MotionEvent.obtain(
            downTime,
            eventTime,
            maskedAction,
            count,
            properties,
            coords,
            0,
            0,
            1.0f,
            1.0f,
            0,
            0,
            InputDevice.SOURCE_TOUCHSCREEN,
            0
        )

        return try {
            (method.invoke(manager, event, 0) as? Boolean) ?: false
        } catch (_: Throwable) {
            false
        } finally {
            event.recycle()
        }
    }

    override fun executeShellCommand(command: String): Boolean {
        return try {
            val process = Runtime.getRuntime().exec(arrayOf("sh", "-c", command))
            process.waitFor() == 0
        } catch (_: Throwable) {
            false
        }
    }
}
