package com.fanzx.floatai

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.Executors
import kotlin.math.abs

class OverlayService : Service() {

    private lateinit var wm: WindowManager
    private lateinit var params: WindowManager.LayoutParams
    private lateinit var root: FrameLayout
    private lateinit var bubble: TextView
    private lateinit var panel: LinearLayout
    private lateinit var badge: TextView
    private lateinit var log: TextView
    private lateinit var scroll: ScrollView
    private lateinit var input: EditText
    private lateinit var engine: AiEngine

    private val worker = Executors.newSingleThreadExecutor()
    private val ui = Handler(Looper.getMainLooper())
    private var busy = false
    private var savedX = 0
    private var savedY = 0

    private val collapsedFlags =
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
    private val expandedFlags = WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    companion object {
        const val ACTION_SHOW = "com.fanzx.floatai.SHOW"
        const val ACTION_STOP = "com.fanzx.floatai.STOP"
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
        } else if (::root.isInitialized) {
            root.visibility = View.VISIBLE
        }
        return START_NOT_STICKY
    }

    override fun onCreate() {
        super.onCreate()
        startForeground(1, notification())
        engine = AiEngine(this)
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        buildViews()
        wm.addView(root, params)
    }

    override fun onDestroy() {
        if (::root.isInitialized) wm.removeView(root)
        worker.execute { engine.close() }
        worker.shutdown()
        super.onDestroy()
    }

    private fun notification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel("overlay", "Overlay", NotificationManager.IMPORTANCE_MIN)
        )
        fun pending(action: String) = PendingIntent.getService(
            this,
            action.hashCode(),
            Intent(this, OverlayService::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val show = pending(ACTION_SHOW)
        return Notification.Builder(this, "overlay")
            .setContentTitle("FloatAI is running")
            .setContentText("Tap to show the bubble")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentIntent(show)
            .addAction(android.R.drawable.ic_menu_view, "Show", show)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", pending(ACTION_STOP))
            .build()
    }

    private fun label(text: String, onClick: () -> Unit) = TextView(this).apply {
        this.text = text
        textSize = 18f
        setTextColor(Color.WHITE)
        setPadding(dp(10), dp(4), dp(10), dp(4))
        setOnClickListener { onClick() }
    }

    private fun buildViews() {
        params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            collapsedFlags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(16)
            y = dp(200)
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        }

        bubble = TextView(this).apply {
            text = "AI"
            textSize = 16f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xE61A73E8.toInt())
            }
            layoutParams = FrameLayout.LayoutParams(dp(52), dp(52))
        }

        badge = TextView(this).apply {
            text = "ready"
            textSize = 12f
            setTextColor(0xFFB0B0B0.toInt())
        }
        val header = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(badge, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(label("\u2013") { setExpanded(false) })
            addView(label("hide") { hideBubble() })
            addView(label("\u2715") { stopSelf() })
        }

        log = TextView(this).apply {
            textSize = 14f
            setTextColor(Color.WHITE)
        }
        scroll = ScrollView(this).apply { addView(log) }

        input = EditText(this).apply {
            hint = "Ask something"
            textSize = 14f
            maxLines = 3
            setHintTextColor(0xFF888888.toInt())
            setTextColor(Color.WHITE)
        }
        val send = Button(this).apply {
            text = "Send"
            setOnClickListener { submit() }
        }
        val row = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(input, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(send)
        }

        panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(0xF2202124.toInt())
            }
            layoutParams = FrameLayout.LayoutParams(dp(300), dp(340))
            addView(header)
            addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(row)
        }

        root = FrameLayout(this).apply {
            addView(bubble)
            addView(panel)
        }

        attachDrag(bubble, { setExpanded(true) }, { hideBubble() })
        attachDrag(header, null)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachDrag(view: View, onTap: (() -> Unit)?, onLong: (() -> Unit)? = null) {
        var startX = 0
        var startY = 0
        var touchX = 0f
        var touchY = 0f
        var moved = false
        var longFired = false
        val longPress = Runnable {
            if (!moved) {
                longFired = true
                onLong?.invoke()
            }
        }
        view.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x
                    startY = params.y
                    touchX = e.rawX
                    touchY = e.rawY
                    moved = false
                    longFired = false
                    if (onLong != null) ui.postDelayed(longPress, 600)
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (e.rawX - touchX).toInt()
                    val dy = (e.rawY - touchY).toInt()
                    if (abs(dx) > dp(6) || abs(dy) > dp(6)) {
                        moved = true
                        ui.removeCallbacks(longPress)
                    }
                    if (moved) {
                        params.x = startX + dx
                        params.y = startY + dy
                        wm.updateViewLayout(root, params)
                    }
                }
                MotionEvent.ACTION_UP -> {
                    ui.removeCallbacks(longPress)
                    if (!moved && !longFired) onTap?.invoke()
                }
                MotionEvent.ACTION_CANCEL -> ui.removeCallbacks(longPress)
            }
            true
        }
    }

    private fun hideBubble() {
        if (panel.visibility == View.VISIBLE) setExpanded(false)
        root.visibility = View.GONE
        Toast.makeText(this, "Bubble hidden. Restore it from the notification.", Toast.LENGTH_LONG).show()
    }

    private fun setExpanded(on: Boolean) {
        if (on) {
            savedX = params.x
            savedY = params.y
            val maxX = (resources.displayMetrics.widthPixels - dp(300)).coerceAtLeast(0)
            params.x = params.x.coerceIn(0, maxX)
            params.y = dp(48)
        } else {
            params.x = savedX
            params.y = savedY
            val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
            imm.hideSoftInputFromWindow(root.windowToken, 0)
        }
        bubble.visibility = if (on) View.GONE else View.VISIBLE
        panel.visibility = if (on) View.VISIBLE else View.GONE
        params.flags = if (on) expandedFlags else collapsedFlags
        wm.updateViewLayout(root, params)
    }

    private fun submit() {
        val q = input.text.toString().trim()
        if (q.isEmpty() || busy) return
        busy = true
        input.setText("")
        append("You: $q")
        badge.text = "thinking..."
        worker.execute {
            val r = engine.ask(q)
            ui.post {
                busy = false
                badge.text = if (r.offline) "OFFLINE - local model" else "online"
                append("AI: ${r.text}")
            }
        }
    }

    private fun append(s: String) {
        log.append("$s\n\n")
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }
}
