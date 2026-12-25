package com.zimujun.app.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.zimujun.app.model.CaptureSource
import com.zimujun.app.model.LanguageMode
import com.zimujun.app.model.SubtitleDisplay
import kotlin.math.abs

/**
 * 悬浮层与后台服务的回调契约。
 */
interface OverlayCallbacks {
    fun onToggleLock(locked: Boolean)
    fun onSwitchSource(next: CaptureSource)
    fun onCycleLanguage(next: LanguageMode)
    fun onStyleChanged(fontSp: Float, bgAlpha: Float)
    fun onCloseRequested()
}

/**
 * 全局轻量级原生 View 悬浮字幕层（WindowManager + TYPE_APPLICATION_OVERLAY）。
 *
 * 包含三个协同窗口：
 * 1. 纯中文字幕条（最多 2 行；锁定穿透态设置 FLAG_NOT_TOUCHABLE | FLAG_NOT_FOCUSABLE）
 * 2. 悬浮小胶囊控制栏（收起为贴边半透明圆点，4s 无操作降透明；展开提供核心快捷按钮）
 * 3. DRM 静音轻提示气泡（内录连续 5 秒静音时出现，可一键切麦克风拾音）
 */
class SubtitleOverlay(
    private val context: Context,
    private val prefs: OverlayPrefs,
    private val callbacks: OverlayCallbacks,
) {
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var shown = false
    private var locked = false
    private var capsuleExpanded = false
    private var fontSp = prefs.fontSizeSp
    private var bgAlpha = prefs.backgroundAlpha
    private var currentSource = prefs.captureSource
    private var currentLanguage = prefs.languageMode

    private var subtitleView: TextView? = null
    private var subtitleParams: WindowManager.LayoutParams? = null

    private var capsuleRoot: LinearLayout? = null
    private var capsuleDot: TextView? = null
    private var capsulePanel: LinearLayout? = null
    private var capsuleParams: WindowManager.LayoutParams? = null
    private var sourceBtn: TextView? = null
    private var langBtn: TextView? = null

    private var drmBannerView: LinearLayout? = null
    private var drmBannerParams: WindowManager.LayoutParams? = null

    private val dimCapsuleRunnable = Runnable {
        if (!capsuleExpanded) {
            capsuleDot?.animate()?.alpha(0.3f)?.setDuration(250L)?.start()
        }
    }

    fun show() {
        mainHandler.post {
            if (shown) return@post
            shown = true
            createSubtitleWindow()
            createCapsuleWindow()
            createDrmBannerWindow()
            scheduleCapsuleDim()
        }
    }

    fun hide() {
        mainHandler.post {
            mainHandler.removeCallbacks(dimCapsuleRunnable)
            removeSafely(subtitleView)
            removeSafely(capsuleRoot)
            removeSafely(drmBannerView)
            subtitleView = null
            capsuleRoot = null
            capsuleDot = null
            capsulePanel = null
            drmBannerView = null
            shown = false
        }
    }

    fun updateSubtitle(display: SubtitleDisplay) {
        mainHandler.post {
            val tv = subtitleView ?: return@post
            if (!display.isVisible || display.text.isBlank()) {
                tv.animate().alpha(0f).setDuration(400L).start()
            } else {
                tv.text = display.text
                if (tv.alpha < 1f) {
                    tv.animate().alpha(1f).setDuration(150L).start()
                }
            }
        }
    }

    fun setLoadingMessage(message: String?) {
        mainHandler.post {
            val tv = subtitleView ?: return@post
            if (!message.isNullOrBlank()) {
                tv.text = message
                tv.alpha = 1f
            }
        }
    }

    fun setLocked(isLocked: Boolean) {
        mainHandler.post {
            locked = isLocked
            capsuleExpanded = false
            updateSubtitleTouchFlags()
            updateCapsuleVisual()
            scheduleCapsuleDim()
        }
    }

    fun setDrmWarning(visible: Boolean) {
        mainHandler.post {
            drmBannerView?.visibility = if (visible) View.VISIBLE else View.GONE
        }
    }

    fun applyStyle(newFontSp: Float, newBgAlpha: Float) {
        mainHandler.post {
            fontSp = newFontSp.coerceIn(14f, 28f)
            bgAlpha = newBgAlpha.coerceIn(0.2f, 0.95f)
            val tv = subtitleView ?: return@post
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, fontSp)
            tv.background = roundedBg(Color.BLACK, (bgAlpha * 255).toInt(), dp(12).toFloat())
        }
    }

    fun syncModeState(source: CaptureSource, language: LanguageMode) {
        mainHandler.post {
            currentSource = source
            currentLanguage = language
            sourceBtn?.text = if (source == CaptureSource.PLAYBACK_CAPTURE) "内录" else "麦克风"
            langBtn?.text = language.label
        }
    }

    fun onConfigurationChanged() {
        mainHandler.post {
            if (!shown) return@post
            repositionSubtitleFromPrefs()
            clampCapsuleToScreen()
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun createSubtitleWindow() {
        val bounds = currentScreenBounds()
        val maxSubWidth = (bounds.widthPx - bounds.insetLeft - bounds.insetRight - dp(32))
            .coerceAtLeast(dp(180))

        val tv = TextView(context).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, fontSp)
            gravity = Gravity.CENTER
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.START
            setPadding(dp(14), dp(8), dp(14), dp(8))
            setShadowLayer(4f, 0f, 1.5f, Color.BLACK)
            background = roundedBg(Color.BLACK, (bgAlpha * 255).toInt(), dp(12).toFloat())
            alpha = 0f
            text = ""
        }

        val params = WindowManager.LayoutParams(
            maxSubWidth,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            editableFlags(),
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            val rel = prefs.getRelativePos(isLandscape())
            val px = OverlayPositionCalculator.toPixelPos(rel, bounds, maxSubWidth, dp(64))
            x = px.x
            y = px.y
        }

        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        tv.setOnTouchListener { v, event ->
            if (locked) return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = params.x
                    startY = params.y
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val b = currentScreenBounds()
                    val clamped = OverlayPositionCalculator.clampAnchorPos(
                        x = (startX + event.rawX - downRawX).toInt(),
                        y = (startY + event.rawY - downRawY).toInt(),
                        bounds = b,
                        anchorW = v.width,
                        anchorH = v.height,
                    )
                    params.x = clamped.x
                    params.y = clamped.y
                    runCatching { windowManager.updateViewLayout(v, params) }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val b = currentScreenBounds()
                    val rel = OverlayPositionCalculator.toRelativePos(
                        x = params.x,
                        y = params.y,
                        bounds = b,
                        viewW = v.width,
                        viewH = v.height,
                    )
                    prefs.saveRelativePos(isLandscape(), rel)
                    true
                }
                else -> false
            }
        }

        subtitleView = tv
        subtitleParams = params
        runCatching { windowManager.addView(tv, params) }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun createCapsuleWindow() {
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val dot = TextView(context).apply {
            text = "字幕"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(7), dp(10), dp(7))
            background = roundedBg(Color.parseColor("#1E293B"), 210, dp(20).toFloat())
        }

        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setPadding(dp(6), dp(4), dp(6), dp(4))
            background = roundedBg(Color.parseColor("#0F172A"), 230, dp(20).toFloat())
        }

        panel.addView(actionButton("锁穿透") {
            callbacks.onToggleLock(true)
            setLocked(true)
        })
        panel.addView(actionButton("A-") {
            val next = (fontSp - 2f).coerceAtLeast(14f)
            applyStyle(next, bgAlpha)
            callbacks.onStyleChanged(next, bgAlpha)
            scheduleCapsuleDim()
        })
        panel.addView(actionButton("A+") {
            val next = (fontSp + 2f).coerceAtMost(28f)
            applyStyle(next, bgAlpha)
            callbacks.onStyleChanged(next, bgAlpha)
            scheduleCapsuleDim()
        })
        sourceBtn = actionButton(if (currentSource == CaptureSource.PLAYBACK_CAPTURE) "内录" else "麦克风") {
            val next = if (currentSource == CaptureSource.PLAYBACK_CAPTURE) {
                CaptureSource.MICROPHONE
            } else {
                CaptureSource.PLAYBACK_CAPTURE
            }
            callbacks.onSwitchSource(next)
            syncModeState(next, currentLanguage)
            scheduleCapsuleDim()
        }.also { panel.addView(it) }
        langBtn = actionButton(currentLanguage.label) {
            val values = LanguageMode.entries
            val next = values[(values.indexOf(currentLanguage) + 1) % values.size]
            callbacks.onCycleLanguage(next)
            syncModeState(currentSource, next)
            scheduleCapsuleDim()
        }.also { panel.addView(it) }
        panel.addView(actionButton("×") {
            callbacks.onCloseRequested()
        })

        root.addView(panel)
        root.addView(dot)

        val bounds = currentScreenBounds()
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (bounds.widthPx - bounds.insetRight - dp(72)).coerceAtLeast(bounds.insetLeft)
            y = (bounds.insetTop + bounds.heightPx / 3).coerceAtLeast(bounds.insetTop)
        }

        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        var moved = false
        dot.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    mainHandler.removeCallbacks(dimCapsuleRunnable)
                    dot.alpha = 1f
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = params.x
                    startY = params.y
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (abs(dx) > dp(4) || abs(dy) > dp(4)) moved = true
                    val b = currentScreenBounds()
                    val clamped = OverlayPositionCalculator.clampAnchorPos(
                        x = (startX + dx).toInt(),
                        y = (startY + dy).toInt(),
                        bounds = b,
                        anchorW = root.width,
                        anchorH = root.height,
                    )
                    params.x = clamped.x
                    params.y = clamped.y
                    runCatching { windowManager.updateViewLayout(root, params) }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (!moved) {
                        if (locked) {
                            callbacks.onToggleLock(false)
                            setLocked(false)
                        } else {
                            capsuleExpanded = !capsuleExpanded
                            updateCapsuleVisual()
                        }
                    }
                    scheduleCapsuleDim()
                    true
                }
                else -> false
            }
        }

        capsuleRoot = root
        capsuleDot = dot
        capsulePanel = panel
        capsuleParams = params
        runCatching { windowManager.addView(root, params) }
    }

    private fun createDrmBannerWindow() {
        val banner = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = roundedBg(Color.parseColor("#9A3412"), 230, dp(10).toFloat())
        }
        val tip = TextView(context).apply {
            text = "未检测到系统声音，可能受应用保护 "
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        }
        val switchBtn = TextView(context).apply {
            text = "切麦克风"
            setTextColor(Color.parseColor("#FDE047"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(dp(8), dp(4), dp(4), dp(4))
            setOnClickListener {
                callbacks.onSwitchSource(CaptureSource.MICROPHONE)
                syncModeState(CaptureSource.MICROPHONE, currentLanguage)
                setDrmWarning(false)
            }
        }
        banner.addView(tip)
        banner.addView(switchBtn)

        val bounds = currentScreenBounds()
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = bounds.insetTop + dp(20)
        }

        drmBannerView = banner
        drmBannerParams = params
        runCatching { windowManager.addView(banner, params) }
    }

    private fun updateSubtitleTouchFlags() {
        val tv = subtitleView ?: return
        val params = subtitleParams ?: return
        params.flags = if (locked) {
            editableFlags() or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        } else {
            editableFlags()
        }
        runCatching { windowManager.updateViewLayout(tv, params) }
    }

    private fun updateCapsuleVisual() {
        val dot = capsuleDot ?: return
        val panel = capsulePanel ?: return
        if (locked) {
            panel.visibility = View.GONE
            dot.text = "解锁"
            dot.alpha = 0.45f
        } else {
            dot.text = if (capsuleExpanded) "收起" else "字幕"
            panel.visibility = if (capsuleExpanded) View.VISIBLE else View.GONE
            dot.alpha = 1f
        }
        clampCapsuleToScreen()
    }

    private fun repositionSubtitleFromPrefs() {
        val tv = subtitleView ?: return
        val params = subtitleParams ?: return
        val bounds = currentScreenBounds()
        val targetWidth = (bounds.widthPx - bounds.insetLeft - bounds.insetRight - dp(32))
            .coerceAtLeast(dp(180))
        params.width = targetWidth
        val viewH = if (tv.height > 0) tv.height else dp(64)
        val px = OverlayPositionCalculator.toPixelPos(
            rel = prefs.getRelativePos(isLandscape()),
            bounds = bounds,
            viewW = targetWidth,
            viewH = viewH,
        )
        params.x = px.x
        params.y = px.y
        runCatching { windowManager.updateViewLayout(tv, params) }
    }

    private fun clampCapsuleToScreen() {
        val root = capsuleRoot ?: return
        val params = capsuleParams ?: return
        val bounds = currentScreenBounds()
        val w = if (root.width > 0) root.width else dp(80)
        val h = if (root.height > 0) root.height else dp(40)
        val clamped = OverlayPositionCalculator.clampAnchorPos(params.x, params.y, bounds, w, h)
        params.x = clamped.x
        params.y = clamped.y
        runCatching { windowManager.updateViewLayout(root, params) }
    }

    private fun scheduleCapsuleDim() {
        mainHandler.removeCallbacks(dimCapsuleRunnable)
        if (!capsuleExpanded) {
            mainHandler.postDelayed(dimCapsuleRunnable, 4_000L)
        }
    }

    private fun actionButton(label: String, onClick: () -> Unit): TextView =
        TextView(context).apply {
            text = label
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(dp(8), dp(6), dp(8), dp(6))
            setOnClickListener { onClick() }
        }

    private fun currentScreenBounds(): ScreenBounds {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val metrics = windowManager.currentWindowMetrics
            val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout(),
            )
            ScreenBounds(
                widthPx = metrics.bounds.width(),
                heightPx = metrics.bounds.height(),
                insetLeft = insets.left,
                insetTop = insets.top,
                insetRight = insets.right,
                insetBottom = insets.bottom,
            )
        } else {
            val dm = context.resources.displayMetrics
            ScreenBounds(widthPx = dm.widthPixels, heightPx = dm.heightPixels)
        }
    }

    private fun isLandscape(): Boolean =
        context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    private fun overlayWindowType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

    private fun editableFlags(): Int =
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN

    private fun roundedBg(rgb: Int, alphaByte: Int, radiusPx: Float): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(Color.argb(alphaByte.coerceIn(0, 255), Color.red(rgb), Color.green(rgb), Color.blue(rgb)))
        }

    private fun removeSafely(view: View?) {
        if (view != null) {
            runCatching { windowManager.removeView(view) }
        }
    }

    private fun dp(value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()
}
