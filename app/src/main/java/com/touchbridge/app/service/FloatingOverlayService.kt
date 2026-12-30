package com.touchbridge.app.service

import android.annotation.SuppressLint
import android.app.Service
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.touchbridge.app.MainActivity
import com.touchbridge.app.TouchBridgeApp
import com.touchbridge.app.model.PlayMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Lightweight, draggable WindowManager overlay providing quick in-game access to
 * Attack/Defence switching, mapping pause/resume, overlay visibility, and Studio shortcut.
 */
class FloatingOverlayService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var stateJob: Job? = null
    private lateinit var windowManager: WindowManager
    private var rootView: LinearLayout? = null
    private var params: WindowManager.LayoutParams? = null
    private var panelExpanded = false

    private var bubbleText: TextView? = null
    private var panelContainer: LinearLayout? = null
    private var statusText: TextView? = null
    private var modeButton: Button? = null
    private var pauseButton: Button? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_HIDE) {
            removeOverlay()
            stopSelf()
            return START_NOT_STICKY
        }

        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return START_NOT_STICKY
        }

        if (rootView == null) {
            createOverlayView()
            observeAppState()
        }
        return START_STICKY
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun createOverlayView() {
        val density = resources.displayMetrics.density
        val pad = (8 * density).toInt()

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            alpha = 0.9f
        }

        val bubbleBg = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor("#E60B0F14"))
            setStroke((2 * density).toInt(), Color.parseColor("#FF00E5A0"))
        }

        val bubble = TextView(this).apply {
            text = "TB"
            setTextColor(Color.parseColor("#FF00E5A0"))
            textSize = 13f
            gravity = Gravity.CENTER
            background = bubbleBg
            val size = (44 * density).toInt()
            layoutParams = LinearLayout.LayoutParams(size, size)
        }

        val panelBg = GradientDrawable().apply {
            cornerRadius = 14 * density
            setColor(Color.parseColor("#E6121821"))
            setStroke((1 * density).toInt(), Color.parseColor("#6638BDF8"))
        }

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = panelBg
            setPadding(pad, pad, pad, pad)
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { leftMargin = (6 * density).toInt() }
        }

        val status = TextView(this).apply {
            text = "TouchBridge Ready"
            setTextColor(Color.WHITE)
            textSize = 11f
        }

        val btnMode = Button(this).apply {
            text = "Mode: ATTACK"
            textSize = 11f
            setOnClickListener {
                val app = application as? TouchBridgeApp ?: return@setOnClickListener
                app.togglePlayMode()
            }
        }

        val btnPause = Button(this).apply {
            text = "Pause Mapping"
            textSize = 11f
            setOnClickListener {
                val app = application as? TouchBridgeApp ?: return@setOnClickListener
                app.toggleMappingPaused()
            }
        }

        val btnStudio = Button(this).apply {
            text = "Open App"
            textSize = 11f
            setOnClickListener {
                val open = Intent(this@FloatingOverlayService, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                startActivity(open)
            }
        }

        val btnHide = Button(this).apply {
            text = "Hide"
            textSize = 11f
            setOnClickListener {
                removeOverlay()
                stopSelf()
            }
        }

        panel.addView(status)
        panel.addView(btnMode)
        panel.addView(btnPause)
        panel.addView(btnStudio)
        panel.addView(btnHide)

        container.addView(bubble)
        container.addView(panel)

        val layoutParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (16 * density).toInt()
            y = (140 * density).toInt()
        }

        var initialX = 0
        var initialY = 0
        var touchX = 0f
        var touchY = 0f
        var moved = false

        bubble.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = layoutParams.x
                    initialY = layoutParams.y
                    touchX = event.rawX
                    touchY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - touchX).toInt()
                    val dy = (event.rawY - touchY).toInt()
                    if (kotlin.math.abs(dx) > 8 || kotlin.math.abs(dy) > 8) moved = true
                    layoutParams.x = initialX + dx
                    layoutParams.y = initialY + dy
                    runCatching { windowManager.updateViewLayout(container, layoutParams) }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        panelExpanded = !panelExpanded
                        panel.visibility = if (panelExpanded) View.VISIBLE else View.GONE
                    }
                    true
                }
                else -> false
            }
        }

        rootView = container
        params = layoutParams
        bubbleText = bubble
        panelContainer = panel
        statusText = status
        modeButton = btnMode
        pauseButton = btnPause

        windowManager.addView(container, layoutParams)
    }

    private fun observeAppState() {
        val app = application as? TouchBridgeApp ?: return
        stateJob = scope.launch {
            launch {
                app.activePlayMode.collect { mode ->
                    modeButton?.text = if (mode == PlayMode.ATTACK) "Mode: ATTACK" else "Mode: DEFENCE"
                    bubbleText?.text = if (mode == PlayMode.ATTACK) "ATK" else "DEF"
                }
            }
            launch {
                app.isMappingPaused.collect { paused ->
                    pauseButton?.text = if (paused) "Resume Mapping" else "Pause Mapping"
                    val connected = app.controllerEngine.state.value.activeDevice != null
                    statusText?.text = when {
                        !connected -> "Controller disconnected!"
                        paused -> "Mapping Paused"
                        else -> "Mapping Active"
                    }
                }
            }
            launch {
                app.controllerEngine.state.collect { ctrl ->
                    statusText?.text = if (ctrl.activeDevice != null) {
                        "${ctrl.activeDevice.name.take(18)}"
                    } else {
                        "No controller"
                    }
                }
            }
            launch {
                app.preferencesManager.preferencesFlow.collect { prefs ->
                    rootView?.alpha = prefs.overlayAlpha.coerceIn(0.25f, 1.0f)
                }
            }
        }
    }

    private fun removeOverlay() {
        stateJob?.cancel()
        rootView?.let { runCatching { windowManager.removeView(it) } }
        rootView = null
        params = null
    }

    override fun onDestroy() {
        super.onDestroy()
        removeOverlay()
        scope.cancel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_SHOW = "com.touchbridge.app.action.SHOW_OVERLAY"
        const val ACTION_HIDE = "com.touchbridge.app.action.HIDE_OVERLAY"
    }
}
