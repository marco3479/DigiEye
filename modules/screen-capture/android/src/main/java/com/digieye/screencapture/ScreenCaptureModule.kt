package com.digieye.screencapture

import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.content.Context
import expo.modules.kotlin.modules.Module
import expo.modules.kotlin.modules.ModuleDefinition
import expo.modules.kotlin.Promise
import expo.modules.kotlin.exception.CodedException

class ScreenCaptureModule : Module() {

    companion object {
        const val REQUEST_CODE = 9001
        private var pendingPromise: Promise? = null
    }

    override fun definition() = ModuleDefinition {
        Name("ScreenCapture")

        AsyncFunction("requestPermission") { promise: Promise ->
            val activity = appContext.currentActivity
                ?: throw CodedException("NO_ACTIVITY", "No activity available", null)

            pendingPromise = promise

            val projectionManager =
                activity.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val intent = projectionManager.createScreenCaptureIntent()
            activity.startActivityForResult(intent, REQUEST_CODE)
        }

        AsyncFunction("captureScreen") {
            val service = ScreenCaptureService.instance
                ?: throw CodedException("NOT_CAPTURING", "Screen capture is not active. Request permission first.", null)
            service.captureScreenshot()
                ?: throw CodedException("CAPTURE_FAILED", "Failed to capture screenshot", null)
        }

        AsyncFunction("isCapturing") {
            ScreenCaptureService.instance != null
        }

        OnActivityResult { _, payload ->
            val (requestCode, resultCode, data) = payload
            if (requestCode == REQUEST_CODE) {
                if (resultCode == Activity.RESULT_OK && data != null) {
                    val context = appContext.reactContext ?: return@OnActivityResult
                    val serviceIntent = Intent(context, ScreenCaptureService::class.java).apply {
                        action = ScreenCaptureService.ACTION_START
                        putExtra(ScreenCaptureService.EXTRA_RESULT_CODE, resultCode)
                        putExtra(ScreenCaptureService.EXTRA_RESULT_DATA, data)
                    }
                    context.startForegroundService(serviceIntent)
                    pendingPromise?.resolve(true)
                } else {
                    pendingPromise?.resolve(false)
                }
                pendingPromise = null
            }
        }
    }
}
