package com.digieye.accessibility

import android.app.UiAutomation
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNotNull
import org.junit.Test

/** The shell uiautomator dump command suspends other accessibility services and closes their windows. */
class ShortcutMenuTest {
    @Test fun selectShortcutAction() {
        val label = InstrumentationRegistry.getArguments().getString("shortcutAction")
        assumeNotNull(label)
        val automation = InstrumentationRegistry.getInstrumentation()
            .getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        val options = automation.serviceInfo
        options.flags = options.flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        automation.serviceInfo = options
        val inspect = InstrumentationRegistry.getArguments().getString("inspectOnly") == "true"
        val deadline = android.os.SystemClock.uptimeMillis() + 7000
        var lastLabels = ""
        while (android.os.SystemClock.uptimeMillis() < deadline) {
            val overlays = automation.windows.filter {
                it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY
            }
            val found = overlays.flatMap { it.root?.findAccessibilityNodeInfosByText(label).orEmpty() }.firstOrNull {
                it.contentDescription?.toString() == label && it.packageName?.toString() == "com.digieye"
            }
            if (found != null) {
                val bounds = android.graphics.Rect()
                found.getBoundsInScreen(bounds)
                InstrumentationRegistry.getInstrumentation().sendStatus(0, android.os.Bundle().apply {
                    putString("widgetBounds", bounds.flattenToString())
                })
                if (inspect) return
                var target: AccessibilityNodeInfo? = found
                while (target != null && !target.isClickable) target = target.parent
                assertTrue("Shortcut item was not actionable", target?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true)
                return
            }
            lastLabels = overlays.joinToString { it.title.toString() }
            android.os.SystemClock.sleep(150)
        }
        throw AssertionError("Missing shortcut item '$label' in $lastLabels")
    }
}
