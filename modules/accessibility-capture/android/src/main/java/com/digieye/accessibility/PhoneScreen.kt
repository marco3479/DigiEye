package com.digieye.accessibility

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONArray
import org.json.JSONObject

/** References belong to one user-visible observation and are checked again immediately before use. */
internal class PhoneScreen(private val service: AccessibilityService) {
    private data class Target(val node: AccessibilityNodeInfo, val label: String)
    private val targets = mutableMapOf<String, Target>()
    private var generation = 0L
    private var observedWindow = -1
    private var observedPackage = ""

    fun clear() {
        targets.clear()
        observedWindow = -1
        observedPackage = ""
    }

    private fun privateNode(node: AccessibilityNodeInfo) =
        node.isPassword || (Build.VERSION.SDK_INT >= 34 && node.isAccessibilityDataSensitive)

    private fun label(node: AccessibilityNodeInfo): String {
        val own = listOf(node.contentDescription, node.text, node.hintText, if (Build.VERSION.SDK_INT >= 30) node.stateDescription else null)
            .firstOrNull { !it.isNullOrBlank() }?.toString()
        if (own != null) return own.take(220)
        // Android Settings and many list views nest titles below an icon and a
        // layout container. Associate those titles with the actual clickable row.
        if (!node.isClickable) return ""
        val names = mutableListOf<String>()
        fun collect(parent: AccessibilityNodeInfo, depth: Int) {
            if (depth == 0) return
            for (i in 0 until minOf(parent.childCount, 8)) {
                if (names.size >= 3) return
                val child = parent.getChild(i) ?: continue
                if (!child.isVisibleToUser || privateNode(child) || child.isClickable) continue
                val name = child.contentDescription ?: child.text
                if (!name.isNullOrBlank()) names.add(name.toString().take(100))
                else collect(child, depth - 1)
            }
        }
        collect(node, 3)
        return names.joinToString(", ").take(220)
    }

    fun perform(op: String, args: JSONObject): String {
        val keyguard = service.getSystemService(KeyguardManager::class.java)
        check(!keyguard.isKeyguardLocked) {
            if (keyguard.isDeviceLocked) "Unlock the phone to use screen assistance."
            else "Swipe away the lock screen so I can use the app on screen."
        }
        val root = checkNotNull(service.rootInActiveWindow) { "No readable app window. Try again when the screen settles." }
        val pkg = root.packageName?.toString().orEmpty()
        check(pkg.isNotBlank() && pkg != service.packageName && !pkg.endsWith(".permissioncontroller") &&
            !pkg.endsWith(".packageinstaller")) { "Use the phone's own controls on this screen." }
        if (op == "read") {
            generation++
            targets.clear()
            observedWindow = root.windowId
            observedPackage = pkg
            val rows = JSONArray()
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.add(root)
            var visited = 0
            while (queue.isNotEmpty() && rows.length() < 70 && visited++ < 450) {
                val node = queue.removeFirst()
                if (privateNode(node)) continue
                if (node.isVisibleToUser) {
                    val name = label(node)
                    if (name.isNotBlank() || node.rangeInfo != null || node.isScrollable || node.isEditable) {
                        val id = "$generation-${rows.length() + 1}"
                        val actions = listOfNotNull(
                            "activate".takeIf { node.isClickable && node.isEnabled },
                            "type".takeIf { node.isEditable && node.isEnabled },
                            "scroll".takeIf { node.isScrollable })
                        rows.put(JSONObject().put("id", id).put("label", name)
                            .put("actions", JSONArray(actions)).apply {
                                if (node.isCheckable) put("checked", node.isChecked)
                                if (node.isSelected) put("selected", true)
                                if (Build.VERSION.SDK_INT >= 30) node.stateDescription?.let { put("state", it.toString().take(180)) }
                                node.rangeInfo?.let { put("value",it.current.toDouble()) }
                            })
                        targets[id] = Target(node, name)
                    }
                }
                for (i in 0 until node.childCount) node.getChild(i)?.let(queue::addLast)
            }
            return JSONObject().put("app", pkg).put("screen", generation.toString())
                .put("items", rows).put("more", queue.isNotEmpty()).toString()
        }
        check(args.optString("screen") == generation.toString() && pkg == observedPackage && root.windowId == observedWindow) {
            "The screen changed. Read it again."
        }
        if (op == "back") {
            check(service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)) { "Android could not go back." }
        } else {
            val target = checkNotNull(targets[args.optString("id")]) { "Read the screen again and use a current item." }
            val node = target.node
            check(node.refresh() && node.windowId == root.windowId && node.isVisibleToUser && node.isEnabled &&
                !privateNode(node) && label(node) == target.label) { "That control changed. Read the screen again." }
            if (op == "describe") return if (args.optBoolean("reviewMetadata")) JSONObject()
                .put("label",target.label).put("soundPicker",pkg == "com.android.soundpicker")
                .put("preview",pkg == "com.android.soundpicker" && (node.isCheckable || node.className?.toString()?.endsWith("CheckedTextView") == true)).toString()
                else target.label
            val ok = when (op) {
                "activate" -> node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                "type" -> node.isEditable && node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, args.getString("text"))
                })
                "scroll" -> node.isScrollable && node.performAction(if (args.optString("direction") == "backward")
                    AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD else AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                "focus" -> node.performAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS)
                else -> error("Unknown screen action.")
            }
            check(ok) { "The app did not accept that action. Read the screen to find another way." }
        }
        clear()
        return "Android accepted the action. Read the resulting screen to check the outcome."
    }
}
