package com.digieye.accessibility

import android.accessibilityservice.AccessibilityButtonController
import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.provider.Settings
import android.util.Log
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.digieye.core.DigiEyeOrchestrator
import com.digieye.core.PipelineState
import com.digieye.voice.WakeWordDetector
import org.json.JSONArray
import org.json.JSONObject

class DigiEyeAccessibilityService : AccessibilityService() {

    companion object {
        var instance: DigiEyeAccessibilityService? = null
            private set

        var onTriggerCapture: (() -> Unit)? = null

        // Pre-captured node tree (still used by JS bridge as fallback)
        var cachedNodeTree: String? = null

        private const val TAG = "DigiEyeA11y"
        private const val TRIPLE_PRESS_WINDOW_MS = 800L
        private const val REQUIRED_PRESSES = 3
    }

    internal val screen by lazy { PhoneScreen(this) }
    private var volumeDownPresses = 0
    private var lastVolumeDownTime = 0L
    var orchestrator: DigiEyeOrchestrator? = null
        private set
    private var floatingButton: FloatingTriggerButton? = null
    private var wakeWordDetector: WakeWordDetector? = null

    private var voiceWidget: VoiceWidget? = null
    private val shortcutButton by lazy {
        object : AccessibilityButtonController.AccessibilityButtonCallback() {
            override fun onClicked(controller: AccessibilityButtonController) {
                val prefs = getSharedPreferences("live_workspace", MODE_PRIVATE)
                if (!prefs.getBoolean("primary", true)) { triggerCapture(); return }
                if (voiceWidget != null) {
                    voiceWidget?.toggleExpanded()
                } else {
                    prefs.edit().putBoolean("voiceWidget", true).putBoolean("widgetExpanded", true).apply()
                    syncVoiceWidget()
                }
            }
        }
    }

    fun syncVoiceWidget() {
        val prefs = getSharedPreferences("live_workspace", MODE_PRIVATE)
        if (!prefs.getBoolean("primary", true) || !prefs.getBoolean("voiceWidget", true)) {
            voiceWidget?.hide()
            voiceWidget = null
            return
        }
        if (voiceWidget == null) voiceWidget = VoiceWidget(this, ::performVoiceAction)
        voiceWidget?.show()
    }

    fun refreshVoiceWidget() { voiceWidget?.refresh() }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        voiceWidget?.refresh()
    }

    private fun performVoiceAction(action: String) {
        val receiver = HandsFreeService.event
        if (HandsFreeService.instance?.mode == "call") return
        if (action == "start" && (HandsFreeService.instance?.mode != "wake" || receiver == null)) {
            val launch = packageManager.getLaunchIntentForPackage(packageName) ?: return
            QuickVoiceControls.requestStart()
            launch.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP)
            startActivity(launch)
            onTriggerCapture?.invoke()
        } else receiver?.invoke(if (action == "saveMemo") action else "quickAction", action)
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        if (android.os.Build.VERSION.SDK_INT >= 26) accessibilityButtonController.registerAccessibilityButtonCallback(shortcutButton)
        orchestrator = DigiEyeOrchestrator(applicationContext).also { orchestratorInstance ->
            orchestratorInstance.nodeTreeProvider = { getNodeTree() }
            orchestratorInstance.xAdapter.accessibilityService = this
            orchestratorInstance.xAdapter.context = applicationContext
            orchestratorInstance.xAdapter.nodeTreeProvider = { getNodeTree() }
            orchestratorInstance.phoneAdapter.onIncomingCallWillAnnounce = {
                stopWakeWordDetector()
                orchestratorInstance.pauseForIncomingCall()
            }
            orchestratorInstance.phoneAdapter.onIncomingCallAnnouncementComplete = {
                orchestratorInstance.listenForIncomingCallCommand()
            }
            orchestratorInstance.phoneAdapter.onCallEnded = {
                orchestratorInstance.resumeAfterIncomingCallIfNeeded()
            }
            orchestratorInstance.onWakeWordSettingChanged = { enabled ->
                if (enabled) startWakeWordDetector() else stopWakeWordDetector()
            }
            orchestratorInstance.onBecameIdle = {
                // Resume wake word detection if enabled
                val p = getSharedPreferences("digieye_config", android.content.Context.MODE_PRIVATE)
                if (p.getBoolean("wake_word_enabled", false)) {
                    startWakeWordDetector()
                }
            }
        }
        Log.i(TAG, "Accessibility service connected, orchestrator ready")

        // Start wake word detector if enabled in settings
        val prefs = getSharedPreferences("digieye_config", android.content.Context.MODE_PRIVATE)
        if (prefs.getBoolean("wake_word_enabled", false)) {
            startWakeWordDetector()
        }

        primaryChanged(getSharedPreferences("live_workspace", MODE_PRIVATE).getBoolean("primary", true))
    }

    override fun onDestroy() {
        if (android.os.Build.VERSION.SDK_INT >= 26) accessibilityButtonController.unregisterAccessibilityButtonCallback(shortcutButton)
        voiceWidget?.hide()
        voiceWidget = null
        super.onDestroy()
        stopWakeWordDetector()
        floatingButton?.hide()
        floatingButton = null
        orchestrator?.destroy()
        orchestrator = null
        instance = null
    }

    fun primaryChanged(live: Boolean) {
        syncVoiceWidget()
        if (live) {
            floatingButton?.hide()
            floatingButton = null
        } else if (floatingButton == null && Settings.canDrawOverlays(this)) {
            floatingButton = FloatingTriggerButton(this, ::triggerCapture).also { it.show() }
        }
        if (live) stopWakeWordDetector()
        else if (getSharedPreferences("digieye_config", MODE_PRIVATE).getBoolean("wake_word_enabled", false)) startWakeWordDetector()
    }

    private fun startWakeWordDetector() {
        if (getSharedPreferences("live_workspace", MODE_PRIVATE).getBoolean("primary", true)) return
        if (wakeWordDetector?.isRunning == true) return
        wakeWordDetector = WakeWordDetector(applicationContext) { command ->
            Log.i(TAG, "Wake word detected! Command: $command")
            // Only activate if currently idle
            val orch = orchestrator ?: return@WakeWordDetector
            if (orch.conversationState.pipelineState != PipelineState.IDLE) return@WakeWordDetector

            // Stop wake word detector synchronously (releases SpeechRecognizer)
            stopWakeWordDetector()

            if (orch.useRealtimeApi) {
                // Realtime API doesn't use SpeechRecognizer, so no delay needed
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    orch.onTriplePressTriggered()
                }
            } else {
                // Legacy path: delay to let Android fully release the recognizer
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                    if (command != null && command.length > 3) {
                        orch.onTriplePressTriggered()
                        orch.onResult(command)
                    } else {
                        orch.onTriplePressTriggered()
                    }
                }, 350)
            }
        }
        wakeWordDetector?.start()
        Log.i(TAG, "Wake word detector started")
    }

    private fun stopWakeWordDetector() {
        wakeWordDetector?.stop()
        wakeWordDetector = null
    }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN && event.action == KeyEvent.ACTION_DOWN) {
            val now = System.currentTimeMillis()
            if (now - lastVolumeDownTime > TRIPLE_PRESS_WINDOW_MS) {
                volumeDownPresses = 0
            }
            volumeDownPresses++
            lastVolumeDownTime = now

            if (volumeDownPresses >= REQUIRED_PRESSES) {
                volumeDownPresses = 0
                triggerCapture()
                return true
            }
        }
        return false
    }

    private fun triggerCapture() {
        // Stop wake word detector to avoid SpeechRecognizer conflicts
        stopWakeWordDetector()

        val live = getSharedPreferences("live_workspace", MODE_PRIVATE)
        if (live.getBoolean("primary", true) && java.io.File(filesDir, "live-device").isFile) {
            live.edit().putBoolean("shortcut", true).apply()
            if (HandsFreeService.instance?.recordingMemo == true) {
                onTriggerCapture?.invoke()
                return
            }
            val launch = packageManager.getLaunchIntentForPackage(packageName)
            launch?.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP)
            if (launch != null) startActivity(launch)
            onTriggerCapture?.invoke()
            return
        }

        // Triple-press now starts voice input flow
        orchestrator?.onTriplePressTriggered()

        // Also cache node tree in case JS side or fallback needs it
        cachedNodeTree = getNodeTree()

        // Still notify JS if it's listening (for UI updates)
        onTriggerCapture?.invoke()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {}

    fun getNodeTree(): String {
        val root = rootInActiveWindow ?: return JSONObject().apply {
            put("error", "No active window")
        }.toString()

        return try {
            val tree = serializeNode(root, 0)
            tree.toString()
        } finally {
            root.recycle()
        }
    }

    private fun serializeNode(node: AccessibilityNodeInfo, depth: Int): JSONObject {
        val obj = JSONObject()
        val bounds = Rect()
        node.getBoundsInScreen(bounds)

        obj.put("className", node.className?.toString() ?: "")
        obj.put("text", node.text?.toString() ?: "")
        obj.put("contentDescription", node.contentDescription?.toString() ?: "")
        obj.put("viewId", node.viewIdResourceName ?: "")
        obj.put("isClickable", node.isClickable)
        obj.put("isScrollable", node.isScrollable)
        obj.put("isEditable", node.isEditable)
        obj.put("isChecked", node.isChecked)
        obj.put("isEnabled", node.isEnabled)
        obj.put("isFocused", node.isFocused)
        obj.put("bounds", JSONObject().apply {
            put("left", bounds.left)
            put("top", bounds.top)
            put("right", bounds.right)
            put("bottom", bounds.bottom)
        })

        if (node.childCount > 0 && depth < 15) {
            val children = JSONArray()
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                children.put(serializeNode(child, depth + 1))
                child.recycle()
            }
            obj.put("children", children)
        }

        return obj
    }
}
