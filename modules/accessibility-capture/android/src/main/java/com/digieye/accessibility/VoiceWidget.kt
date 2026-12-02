package com.digieye.accessibility

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.hypot
import kotlin.math.roundToInt

/** One touchable window, bounded to the size of its controls. The foreground app keeps input focus. */
internal class VoiceWidget(private val service: DigiEyeAccessibilityService, val onAction: (String) -> Unit) {
    private val prefs = service.getSharedPreferences("live_workspace", Context.MODE_PRIVATE)
    private val windows = service.getSystemService(WindowManager::class.java)
    private val row = LinearLayout(service)
    private val handle = ImageButton(service)
    private val primary = Button(service)
    private val end = Button(service)
    private val callStatus = TextView(service)
    private val params = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT
    ).apply { gravity = Gravity.TOP or Gravity.LEFT; title = "DigiEye voice controls" }
    private var attached = false
    private var expanded = prefs.getBoolean("widgetExpanded", true)
    private var xFraction = prefs.getFloat("widgetX", 1f)
    private var yFraction = prefs.getFloat("widgetY", .62f)
    private var primaryAction = "start"
    private val ink = Color.rgb(17, 60, 51)
    private fun dp(value: Int) = (value * service.resources.displayMetrics.density).roundToInt()
    private fun pill(color: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(28).toFloat() }

    init {
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(dp(3), dp(3), dp(3), dp(3))
        row.background = pill(ink).apply { setStroke(dp(1), Color.rgb(183, 213, 203)) }
        handle.setImageDrawable(service.packageManager.getApplicationIcon(service.packageName))
        handle.scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
        handle.setPadding(dp(7), dp(7), dp(7), dp(7))
        handle.background = RippleDrawable(ColorStateList.valueOf(0x4488AA99), null, pill(Color.WHITE))
        row.addView(handle, dp(48), dp(48))
        handle.setOnClickListener { toggleExpanded() }
        enableDrag()
        for (button in listOf(primary, end)) {
            button.isAllCaps = false
            button.textSize = 15f
            button.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            button.minWidth = 0
            button.minimumWidth = dp(48)
            button.minHeight = dp(48)
            button.setPadding(dp(11), dp(2), dp(11), dp(2))
            val fill = if (button === primary) Color.rgb(221, 242, 232) else ink
            button.background = RippleDrawable(ColorStateList.valueOf(0x44777777), pill(fill), null)
            button.setTextColor(if (button === primary) ink else Color.WHITE)
            row.addView(button)
        }
        primary.setOnClickListener { onAction(primaryAction) }
        end.setText(R.string.widget_end)
        end.contentDescription = service.getString(R.string.quick_end)
        end.setOnClickListener { onAction("end") }
        callStatus.setText(R.string.widget_call)
        callStatus.contentDescription = service.getString(R.string.quick_in_call)
        callStatus.setTextColor(Color.WHITE)
        callStatus.setPadding(dp(4), 0, dp(12), 0)
        row.addView(callStatus)
        handle.accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                for (id in moves) info.addAction(AccessibilityNodeInfo.AccessibilityAction(id, service.getString(id)))
            }
            override fun performAccessibilityAction(host: View, action: Int, args: Bundle?): Boolean {
                if (action !in moves) return super.performAccessibilityAction(host, action, args)
                when (action) {
                    R.string.widget_left -> xFraction = 0f
                    R.string.widget_right -> xFraction = 1f
                    R.string.widget_up -> yFraction = (yFraction - .2f).coerceAtLeast(0f)
                    R.string.widget_down -> yFraction = (yFraction + .2f).coerceAtMost(1f)
                }
                position()
                savePosition()
                return true
            }
        }
    }

    private val moves = listOf(R.string.widget_left, R.string.widget_right, R.string.widget_up, R.string.widget_down)

    fun toggleExpanded() {
        expanded = !expanded
        prefs.edit().putBoolean("widgetExpanded", expanded).apply()
        refresh()
    }

    fun show() {
        refresh()
        if (!attached) {
            windows.addView(row, params)
            attached = true
        }
    }

    fun hide() {
        if (attached) windows.removeViewImmediate(row)
        attached = false
    }

    fun refresh() {
        val state = QuickVoiceControls.state
        val mode = HandsFreeService.instance?.mode
        val inCall = mode == "call"
        primaryAction = when {
            mode == "memo" || state == "memo" -> "saveMemo"
            state == "muted" -> "unmute"
            state == "live" -> "mute"
            else -> "start"
        }
        val (short, full) = when (primaryAction) {
            "saveMemo" -> R.string.widget_save to R.string.quick_save
            "mute" -> R.string.widget_mute to R.string.quick_mute
            "unmute" -> R.string.widget_unmute to R.string.quick_unmute
            else -> R.string.widget_talk to R.string.quick_start
        }
        primary.setText(short)
        primary.contentDescription = service.getString(full)
        primary.visibility = visible(expanded && !inCall)
        end.visibility = visible(expanded && !inCall && primaryAction in listOf("mute", "unmute"))
        callStatus.visibility = visible(expanded && inCall)
        handle.contentDescription = service.getString(if (expanded) R.string.widget_collapse else R.string.widget_expand, OfflineWake.name(service))
        position()
    }

    private fun visible(show: Boolean) = if (show) View.VISIBLE else View.GONE

    @Suppress("DEPRECATION")
    private fun travel(): Point {
        val size = Point()
        windows.defaultDisplay.getSize(size)
        row.measure(View.MeasureSpec.makeMeasureSpec(size.x, View.MeasureSpec.AT_MOST), View.MeasureSpec.UNSPECIFIED)
        return Point((size.x - row.measuredWidth - dp(8)).coerceAtLeast(0),
            (size.y - row.measuredHeight - dp(8)).coerceAtLeast(0))
    }

    private fun position() {
        val range = travel()
        params.x = dp(4) + (range.x * xFraction).roundToInt()
        params.y = dp(4) + (range.y * yFraction).roundToInt()
        if (attached) windows.updateViewLayout(row, params)
    }

    private fun savePosition() {
        prefs.edit().putFloat("widgetX", xFraction).putFloat("widgetY", yFraction).apply()
    }

    private fun enableDrag() {
        var downX = 0f
        var downY = 0f
        var startX = 0f
        var startY = 0f
        var dragging = false
        val slop = ViewConfiguration.get(service).scaledTouchSlop
        handle.setOnTouchListener { view, event ->
            val dx = event.rawX - downX
            val dy = event.rawY - downY
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX; downY = event.rawY
                    startX = xFraction; startY = yFraction; dragging = false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (hypot(dx, dy) > slop) dragging = true
                    if (dragging) {
                        val range = travel()
                        xFraction = (startX + dx / range.x.coerceAtLeast(1)).coerceIn(0f, 1f)
                        yFraction = (startY + dy / range.y.coerceAtLeast(1)).coerceIn(0f, 1f)
                        position()
                    }
                }
                MotionEvent.ACTION_UP -> if (dragging) savePosition() else view.performClick()
                MotionEvent.ACTION_CANCEL -> if (dragging) savePosition()
            }
            true
        }
    }
}
