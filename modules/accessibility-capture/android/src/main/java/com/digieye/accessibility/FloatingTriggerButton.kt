package com.digieye.accessibility

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import com.digieye.core.PipelineState

class FloatingTriggerButton(
    private val context: Context,
    private val onTap: () -> Unit
) {

    companion object {
        private const val TAG = "FloatingTrigger"
        private const val BUTTON_SIZE_DP = 56
        private const val DRAG_THRESHOLD_DP = 10
        private const val COLOR_IDLE = 0xFF4A6CF7.toInt()
        private const val COLOR_LISTENING = 0xFF4CAF50.toInt()
        private const val COLOR_PROCESSING = 0xFFFF9800.toInt()
        private const val COLOR_PRESENTING = 0xFF2196F3.toInt()
    }

    private var windowManager: WindowManager? = null
    private var buttonView: View? = null
    private var isShown = false

    fun show() {
        if (isShown) return

        try {
            windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager

            val density = context.resources.displayMetrics.density
            val sizePx = (BUTTON_SIZE_DP * density).toInt()

            val background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(COLOR_IDLE)
                setStroke((2 * density).toInt(), Color.WHITE)
            }

            buttonView = View(context).apply {
                this.background = background
                contentDescription = "DigiEye: tap to speak"
                alpha = 0.85f
            }

            val params = WindowManager.LayoutParams().apply {
                type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                } else {
                    @Suppress("DEPRECATION")
                    WindowManager.LayoutParams.TYPE_SYSTEM_ALERT
                }
                format = PixelFormat.TRANSLUCENT
                flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                width = sizePx
                height = sizePx
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
                x = (16 * density).toInt()
                y = 0
            }

            setupTouchListener(params, density)

            windowManager?.addView(buttonView, params)
            isShown = true
            Log.i(TAG, "Floating button shown")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to show floating button", e)
        }
    }

    private fun setupTouchListener(params: WindowManager.LayoutParams, density: Float) {
        val dragThresholdPx = DRAG_THRESHOLD_DP * density
        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var isDragging = false

        buttonView?.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    isDragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - initialTouchX
                    val dy = event.rawY - initialTouchY
                    if (!isDragging && (dx * dx + dy * dy > dragThresholdPx * dragThresholdPx)) {
                        isDragging = true
                    }
                    if (isDragging) {
                        params.x = initialX - dx.toInt()
                        params.y = initialY + dy.toInt()
                        try {
                            windowManager?.updateViewLayout(buttonView, params)
                        } catch (_: Exception) {}
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!isDragging) {
                        onTap()
                    }
                    true
                }
                else -> false
            }
        }
    }

    fun updateState(state: PipelineState) {
        val color = when (state) {
            PipelineState.IDLE -> COLOR_IDLE
            PipelineState.LISTENING -> COLOR_LISTENING
            PipelineState.PROCESSING -> COLOR_PROCESSING
            PipelineState.PRESENTING -> COLOR_PRESENTING
            PipelineState.CONFIRMING -> COLOR_PROCESSING
        }
        buttonView?.post {
            (buttonView?.background as? GradientDrawable)?.setColor(color)
        }
    }

    fun hide() {
        if (!isShown) return
        try {
            windowManager?.removeView(buttonView)
        } catch (e: Exception) {
            Log.w(TAG, "Error removing floating button", e)
        }
        buttonView = null
        isShown = false
    }
}
