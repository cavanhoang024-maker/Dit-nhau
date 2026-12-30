package com.example.vpn

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.R
import com.example.model.DesyncButtonItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Manages separate, independent, draggable floating overlay bubbles—one per
 * DesyncButtonItem that has `showFloating == true`.
 *
 * - Tap bubble: toggle that button's desync config ON/OFF immediately.
 * - Drag bubble: move freely and persist coordinates in VpnRuntimeHub/DataStore.
 * - Long-press bubble: open compact floating configuration panel in place.
 */
class FloatingOverlayService : Service() {

    private lateinit var windowManager: WindowManager
    private var serviceScope: CoroutineScope? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    private class OverlayEntry(
        val view: View,
        val params: WindowManager.LayoutParams,
        val titleText: TextView,
        val statusText: TextView,
        val bg: GradientDrawable
    )

    private val overlays = LinkedHashMap<String, OverlayEntry>()
    private var activeEditorView: View? = null
    private var activeEditorButtonId: String? = null
    private var lastEditorX: Int? = null
    private var lastEditorY: Int? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP_ALL) {
            stopOverlayAndSelf()
            return START_NOT_STICKY
        }

        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return START_NOT_STICKY
        }

        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        if (serviceScope == null) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
            serviceScope = scope
            scope.launch {
                VpnRuntimeHub.buttons.collect { buttons ->
                    syncOverlays(buttons)
                }
            }
        } else {
            syncOverlays(VpnRuntimeHub.buttons.value)
        }

        return START_STICKY
    }

    private fun syncOverlays(buttons: List<DesyncButtonItem>) {
        if (!Settings.canDrawOverlays(this)) {
            stopOverlayAndSelf()
            return
        }

        val wanted = buttons.filter { it.showFloating }
        if (wanted.isEmpty()) {
            stopOverlayAndSelf()
            return
        }

        val wantedIds = wanted.map { it.id }.toSet()

        // Remove overlays no longer wanted
        val toRemove = overlays.keys.filterNot { it in wantedIds }
        toRemove.forEach { id ->
            overlays.remove(id)?.let { entry ->
                runCatching { windowManager.removeView(entry.view) }
            }
        }
        if (activeEditorButtonId != null && activeEditorButtonId !in wantedIds) {
            dismissFloatingEditor()
        }

        // Add or update each wanted floating button independently
        wanted.forEach { btn ->
            val existing = overlays[btn.id]
            if (existing == null) {
                createAndAttachOverlay(btn)
            } else {
                updateOverlayAppearance(existing, btn)
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun createAndAttachOverlay(btn: DesyncButtonItem) {
        val density = resources.displayMetrics.density
        val sizePx = (btn.floatSizeDp.coerceIn(42, 96) * density).toInt()

        val bg = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = bg
            elevation = 10f * density
            contentDescription = "Nút nổi ${btn.name}"
        }

        val titleText = TextView(this).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            maxLines = 1
            includeFontPadding = false
        }

        val statusText = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.5f)
            typeface = Typeface.MONOSPACE
            gravity = Gravity.CENTER
            maxLines = 1
            includeFontPadding = false
        }

        container.addView(titleText)
        container.addView(statusText)

        val windowType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            sizePx,
            sizePx,
            windowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            val maxX = (resources.displayMetrics.widthPixels - sizePx).coerceAtLeast(0)
            val maxY = (resources.displayMetrics.heightPixels - sizePx).coerceAtLeast(80)
            x = btn.floatX.coerceIn(0, maxX)
            y = btn.floatY.coerceIn(80, maxY)
        }

        val entry = OverlayEntry(container, params, titleText, statusText, bg)
        updateOverlayAppearance(entry, btn)

        val touchSlop = (10 * density)
        var initialX = 0
        var initialY = 0
        var touchX = 0f
        var touchY = 0f
        var moved = false
        var longPressed = false

        val longPressRunnable = Runnable {
            if (!moved) {
                longPressed = true
                container.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                val latest = VpnRuntimeHub.buttons.value.firstOrNull { it.id == btn.id } ?: btn
                showFloatingEditor(latest)
            }
        }

        container.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    moved = false
                    longPressed = false
                    mainHandler.postDelayed(longPressRunnable, 650L)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - touchX
                    val dy = event.rawY - touchY
                    if (!moved && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        moved = true
                        mainHandler.removeCallbacks(longPressRunnable)
                    }
                    if (moved) {
                        val maxX = (resources.displayMetrics.widthPixels - params.width).coerceAtLeast(0)
                        val maxY = (resources.displayMetrics.heightPixels - params.height).coerceAtLeast(48)
                        params.x = (initialX + dx.toInt()).coerceIn(0, maxX)
                        params.y = (initialY + dy.toInt()).coerceIn(48, maxY)
                        runCatching { windowManager.updateViewLayout(container, params) }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    mainHandler.removeCallbacks(longPressRunnable)
                    if (!moved && !longPressed) {
                        VpnRuntimeHub.toggleButtonFromOverlay(btn.id)
                    } else if (moved) {
                        VpnRuntimeHub.moveButtonFloating(btn.id, params.x, params.y)
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    mainHandler.removeCallbacks(longPressRunnable)
                    true
                }
                else -> false
            }
        }

        runCatching {
            windowManager.addView(container, params)
            overlays[btn.id] = entry
        }
    }

    private fun updateOverlayAppearance(entry: OverlayEntry, btn: DesyncButtonItem) {
        val density = resources.displayMetrics.density
        val sizePx = (btn.floatSizeDp.coerceIn(42, 96) * density).toInt()
        val accentColor = btn.accent.hex.toInt()
        val baseDark = Color.parseColor("#CC0E1624")

        entry.view.alpha = btn.floatAlpha.coerceIn(0.3f, 1.0f)
        val shortLabel = btn.name.take(6).ifBlank { btn.config.mode.shortTitle.take(5) }
        entry.titleText.text = shortLabel
        entry.statusText.text = if (btn.enabled) "ON" else "OFF"

        if (btn.enabled) {
            entry.bg.setColor(blendAlpha(accentColor, 0.88f))
            entry.bg.setStroke((2.5f * density).toInt(), Color.WHITE)
            entry.titleText.setTextColor(Color.parseColor("#070C14"))
            entry.statusText.setTextColor(Color.parseColor("#070C14"))
        } else {
            entry.bg.setColor(baseDark)
            entry.bg.setStroke((2f * density).toInt(), accentColor)
            entry.titleText.setTextColor(Color.WHITE)
            entry.statusText.setTextColor(accentColor)
        }

        if (entry.params.width != sizePx || entry.params.height != sizePx) {
            entry.params.width = sizePx
            entry.params.height = sizePx
            runCatching { windowManager.updateViewLayout(entry.view, entry.params) }
        }
    }

    private fun blendAlpha(color: Int, alphaFraction: Float): Int {
        val a = (255 * alphaFraction).toInt().coerceIn(0, 255)
        return Color.argb(a, Color.red(color), Color.green(color), Color.blue(color))
    }

    private fun showFloatingEditor(btn: DesyncButtonItem) {
        dismissFloatingEditor()
        val density = resources.displayMetrics.density
        val widthPx = (resources.displayMetrics.widthPixels * 0.82f)
            .toInt()
            .coerceIn((260 * density).toInt(), (360 * density).toInt())
        val maxEditorX = (resources.displayMetrics.widthPixels - widthPx).coerceAtLeast(0)
        val maxEditorY = (resources.displayMetrics.heightPixels - (220 * density).toInt()).coerceAtLeast(60)
        val startX = (lastEditorX ?: ((resources.displayMetrics.widthPixels - widthPx) / 2)).coerceIn(0, maxEditorX)
        val startY = (lastEditorY ?: (resources.displayMetrics.heightPixels * 0.16f).toInt()).coerceIn(60, maxEditorY)

        val windowType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            widthPx,
            WindowManager.LayoutParams.WRAP_CONTENT,
            windowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = startX
            y = startY
        }

        val editorView = FloatingEditorView.create(
            context = this,
            initial = btn,
            windowManager = windowManager,
            params = params,
            onUpdate = { updated -> VpnRuntimeHub.updateSingleButton(updated) },
            onFlushQueue = { VpnRuntimeHub.triggerFlushHeldPackets() },
            onHideBubble = {
                dismissFloatingEditor()
                VpnRuntimeHub.hideButtonFloating(btn.id)
            },
            onOpenFullApp = {
                dismissFloatingEditor()
                VpnRuntimeHub.requestEditButton(btn.id)
                val openEditor = Intent(this, MainActivity::class.java).apply {
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP
                    )
                    putExtra(EXTRA_EDIT_BUTTON_ID, btn.id)
                }
                runCatching { startActivity(openEditor) }
            },
            onPositionChanged = { nx, ny ->
                lastEditorX = nx
                lastEditorY = ny
            },
            onDismiss = { dismissFloatingEditor() }
        )

        runCatching {
            windowManager.addView(editorView, params)
            activeEditorView = editorView
            activeEditorButtonId = btn.id
        }
    }

    private fun dismissFloatingEditor() {
        activeEditorView?.let { v ->
            runCatching { windowManager.removeView(v) }
        }
        activeEditorView = null
        activeEditorButtonId = null
    }

    private fun stopOverlayAndSelf() {
        mainHandler.removeCallbacksAndMessages(null)
        dismissFloatingEditor()
        overlays.values.forEach { entry ->
            runCatching { windowManager.removeView(entry.view) }
        }
        overlays.clear()
        serviceScope?.cancel()
        serviceScope = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        dismissFloatingEditor()
        overlays.values.forEach { entry ->
            runCatching { windowManager.removeView(entry.view) }
        }
        overlays.clear()
        serviceScope?.cancel()
        serviceScope = null
        super.onDestroy()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)
            val channel = NotificationChannel(
                CHANNEL_ID,
                "DesyncVPN Nút nổi",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                setShowBadge(false)
            }
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, FloatingOverlayService::class.java).apply { action = ACTION_STOP_ALL },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_vpn_notification)
            .setContentTitle("Nút nổi DesyncVPN đang mở")
            .setContentText("Chạm bật/tắt • Kéo di chuyển • Ấn giữ chỉnh cấu hình")
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(0, "Ẩn hết", stopIntent)
            .build()
    }

    companion object {
        const val ACTION_STOP_ALL = "com.example.vpn.ACTION_STOP_OVERLAY_ALL"
        const val EXTRA_EDIT_BUTTON_ID = "com.example.vpn.EXTRA_EDIT_BUTTON_ID"
        private const val CHANNEL_ID = "desync_floating_channel"
        private const val NOTIFICATION_ID = 4202
    }
}
