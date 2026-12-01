package com.digieye.adapters

import android.accessibilityservice.AccessibilityService
import android.os.Bundle
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo

class NavigationAdapter {

    companion object {
        private const val TAG = "NavigationAdapter"
        private const val MAX_INTERACTIVE_ELEMENTS = 10
    }

    fun tapByLabel(label: String, accessibilityService: AccessibilityService): String {
        val root = accessibilityService.rootInActiveWindow
            ?: return "I can't see the screen right now."

        try {
            val target = findNodeByLabel(root, label)
            if (target != null) {
                // Find the nearest clickable ancestor if the node itself isn't clickable
                val clickable = findClickableAncestorOrSelf(target)
                if (clickable != null) {
                    clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    Log.i(TAG, "Tapped element: $label")
                    val description = describeScreen(accessibilityService)
                    return "Tapped '$label'. $description"
                }
                return "I found '$label' but it's not tappable. ${listInteractiveElements(root)}"
            }

            return "I couldn't find '$label' on the screen. ${listInteractiveElements(root)}"
        } catch (e: Exception) {
            Log.e(TAG, "Error tapping by label", e)
            return "Something went wrong trying to tap '$label'."
        } finally {
            root.recycle()
        }
    }

    fun scroll(direction: String, accessibilityService: AccessibilityService): String {
        val root = accessibilityService.rootInActiveWindow
            ?: return "I can't see the screen right now."

        try {
            val scrollable = findScrollableNode(root)
            if (scrollable != null) {
                val action = when (direction.lowercase()) {
                    "up", "left" -> AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                    "down", "right" -> AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                    else -> AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                }
                scrollable.performAction(action)
                Log.i(TAG, "Scrolled $direction")
                val description = describeScreen(accessibilityService)
                return "Scrolled $direction. $description"
            }

            return "I couldn't find anything scrollable on the screen."
        } catch (e: Exception) {
            Log.e(TAG, "Error scrolling", e)
            return "Something went wrong trying to scroll."
        } finally {
            root.recycle()
        }
    }

    fun typeText(text: String, accessibilityService: AccessibilityService): String {
        val root = accessibilityService.rootInActiveWindow
            ?: return "I can't see the screen right now."

        try {
            val editField = findFocusedEditField(root) ?: findFirstEditField(root)
            if (editField != null) {
                val args = Bundle().apply {
                    putCharSequence(
                        AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                        text
                    )
                }
                editField.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                Log.i(TAG, "Typed text into field")
                return "Typed '$text' into the text field."
            }

            return "I couldn't find a text field to type into. ${listInteractiveElements(root)}"
        } catch (e: Exception) {
            Log.e(TAG, "Error typing text", e)
            return "Something went wrong trying to type."
        } finally {
            root.recycle()
        }
    }

    fun selectItem(item: String, accessibilityService: AccessibilityService): String {
        val root = accessibilityService.rootInActiveWindow
            ?: return "I can't see the screen right now."

        try {
            val target = findNodeByLabel(root, item)
            if (target != null) {
                val clickable = findClickableAncestorOrSelf(target)
                if (clickable != null) {
                    clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    Log.i(TAG, "Selected item: $item")
                    val description = describeScreen(accessibilityService)
                    return "Selected '$item'. $description"
                }
                // Try clicking the node directly even if not marked clickable
                target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                val description = describeScreen(accessibilityService)
                return "Selected '$item'. $description"
            }

            return "I couldn't find '$item' on the screen. ${listInteractiveElements(root)}"
        } catch (e: Exception) {
            Log.e(TAG, "Error selecting item", e)
            return "Something went wrong trying to select '$item'."
        } finally {
            root.recycle()
        }
    }

    fun goBack(accessibilityService: AccessibilityService): String {
        accessibilityService.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
        Log.i(TAG, "Performed back action")
        val description = describeScreen(accessibilityService)
        return "Went back. $description"
    }

    // --- Private helpers ---

    private fun findNodeByLabel(node: AccessibilityNodeInfo, label: String): AccessibilityNodeInfo? {
        val text = node.text?.toString() ?: ""
        val desc = node.contentDescription?.toString() ?: ""

        // Exact match (case-insensitive)
        if (text.equals(label, ignoreCase = true) || desc.equals(label, ignoreCase = true)) {
            return node
        }

        // Contains match (case-insensitive)
        if (text.contains(label, ignoreCase = true) || desc.contains(label, ignoreCase = true)) {
            return node
        }

        // Recurse into children
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val result = findNodeByLabel(child, label)
            if (result != null) return result
            child.recycle()
        }
        return null
    }

    private fun findClickableAncestorOrSelf(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isClickable) return node
        val parent = node.parent ?: return null
        val result = findClickableAncestorOrSelf(parent)
        if (result == null) parent.recycle()
        return result
    }

    private fun findScrollableNode(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isScrollable) return node

        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val result = findScrollableNode(child)
            if (result != null) return result
            child.recycle()
        }
        return null
    }

    private fun findFocusedEditField(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isEditable && node.isFocused) return node

        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val result = findFocusedEditField(child)
            if (result != null) return result
            child.recycle()
        }
        return null
    }

    private fun findFirstEditField(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isEditable) return node

        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val result = findFirstEditField(child)
            if (result != null) return result
            child.recycle()
        }
        return null
    }

    private fun describeScreen(accessibilityService: AccessibilityService): String {
        val root = accessibilityService.rootInActiveWindow ?: return ""

        try {
            val elements = mutableListOf<String>()
            collectVisibleText(root, elements, maxItems = 5)

            if (elements.isEmpty()) return "The screen appears empty."
            return "I can see: ${elements.joinToString(", ")}."
        } catch (e: Exception) {
            Log.e(TAG, "Error describing screen", e)
            return ""
        } finally {
            root.recycle()
        }
    }

    private fun collectVisibleText(node: AccessibilityNodeInfo, elements: MutableList<String>, maxItems: Int) {
        if (elements.size >= maxItems) return

        val text = node.text?.toString()?.trim() ?: ""
        val desc = node.contentDescription?.toString()?.trim() ?: ""

        val label = when {
            text.isNotEmpty() && text.length <= 80 -> text
            desc.isNotEmpty() && desc.length <= 80 -> desc
            else -> null
        }

        if (label != null && label !in elements) {
            elements.add(label)
        }

        for (i in 0 until node.childCount) {
            if (elements.size >= maxItems) return
            val child = node.getChild(i) ?: continue
            collectVisibleText(child, elements, maxItems)
            child.recycle()
        }
    }

    private fun listInteractiveElements(root: AccessibilityNodeInfo): String {
        val elements = mutableListOf<String>()
        collectInteractiveElements(root, elements)

        if (elements.isEmpty()) return "I don't see any tappable elements on the screen."
        return "Here's what I can see on the screen: ${elements.joinToString(", ")}."
    }

    private fun collectInteractiveElements(node: AccessibilityNodeInfo, elements: MutableList<String>) {
        if (elements.size >= MAX_INTERACTIVE_ELEMENTS) return

        if (node.isClickable || node.isEditable || node.isCheckable) {
            val text = node.text?.toString()?.trim() ?: ""
            val desc = node.contentDescription?.toString()?.trim() ?: ""
            val label = when {
                text.isNotEmpty() && text.length <= 60 -> text
                desc.isNotEmpty() && desc.length <= 60 -> desc
                else -> null
            }
            if (label != null && label !in elements) {
                elements.add(label)
            }
        }

        for (i in 0 until node.childCount) {
            if (elements.size >= MAX_INTERACTIVE_ELEMENTS) return
            val child = node.getChild(i) ?: continue
            collectInteractiveElements(child, elements)
            child.recycle()
        }
    }
}
