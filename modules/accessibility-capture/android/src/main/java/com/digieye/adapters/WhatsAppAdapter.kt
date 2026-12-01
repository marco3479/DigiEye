package com.digieye.adapters

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject

class WhatsAppAdapter(private val context: Context) {

    companion object {
        private const val TAG = "WhatsAppAdapter"
        private const val WHATSAPP_PACKAGE = "com.whatsapp"
        private const val WHATSAPP_BUSINESS_PACKAGE = "com.whatsapp.w4b"
        private const val MESSAGES_PER_PAGE = 10
        private const val NAV_DELAY_MS = 1500L
    }

    data class Conversation(
        val contactName: String,
        val lastMessage: String,
        val timestamp: String,
        val isUnread: Boolean
    )

    data class ChatMessage(
        val sender: String,
        val text: String,
        val time: String,
        val isMedia: Boolean,
        val mediaType: String
    )

    // State
    private var cachedConversations: List<Conversation> = emptyList()
    private var cachedMessages: List<ChatMessage> = emptyList()
    private var messageIndex: Int = 0
    private var currentChatContact: String? = null
    private var pendingSendText: String? = null
    private var pendingSendContact: String? = null

    fun launchWhatsApp(): Boolean {
        val intent = context.packageManager.getLaunchIntentForPackage(WHATSAPP_PACKAGE)
            ?: context.packageManager.getLaunchIntentForPackage(WHATSAPP_BUSINESS_PACKAGE)
            ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        return true
    }

    fun isWhatsAppVisible(nodeTreeJson: String): Boolean {
        return try {
            nodeTreeJson.contains(WHATSAPP_PACKAGE) || nodeTreeJson.contains(WHATSAPP_BUSINESS_PACKAGE)
        } catch (e: Exception) {
            false
        }
    }

    fun checkConversations(nodeTreeJson: String): String {
        val conversations = parseConversations(nodeTreeJson)
        cachedConversations = conversations

        if (conversations.isEmpty()) {
            return "I opened WhatsApp but couldn't find any conversations yet. It might still be loading. Try again in a moment."
        }

        val sorted = conversations.sortedByDescending { it.isUnread }
        val top5 = sorted.take(5)

        val sb = StringBuilder()
        val unreadCount = conversations.count { it.isUnread }
        if (unreadCount > 0) {
            sb.append("You have $unreadCount unread conversation${if (unreadCount > 1) "s" else ""}. ")
        } else {
            sb.append("No unread messages. ")
        }

        top5.forEachIndexed { index, conv ->
            sb.append("${index + 1}: ${conv.contactName}")
            if (conv.isUnread) sb.append(" (unread)")
            sb.append(" — ${conv.lastMessage.take(60)}")
            if (conv.timestamp.isNotEmpty()) sb.append(", ${conv.timestamp}")
            sb.append(". ")
        }

        if (conversations.size > 5) {
            sb.append("There are more conversations. Say 'open chat with' a contact name to read messages.")
        }
        return sb.toString()
    }

    fun getCachedConversations(): List<Conversation> = cachedConversations

    // --- Chat navigation and reading ---

    suspend fun openChat(contact: String, accessibilityService: AccessibilityService): String {
        return withContext(Dispatchers.Main) {
            try {
                // First check cached conversations for a match
                val match = cachedConversations.firstOrNull {
                    it.contactName.contains(contact, ignoreCase = true)
                }

                val root = accessibilityService.rootInActiveWindow
                    ?: return@withContext "I can't interact with the screen right now."

                // Try to find and tap the conversation item matching the contact name
                val chatNode = findNodeByText(root, match?.contactName ?: contact)
                if (chatNode != null) {
                    chatNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    // Try clicking the parent if the node itself isn't clickable
                    if (!chatNode.isClickable) {
                        findClickableParent(chatNode)?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    }
                    root.recycle()
                    currentChatContact = match?.contactName ?: contact
                    delay(NAV_DELAY_MS)
                    return@withContext "Opened chat with ${currentChatContact}. Say 'read chat' to hear the messages."
                }

                root.recycle()
                // Fallback: try sending via intent to open a specific chat
                "I couldn't find $contact in the visible conversations. Make sure WhatsApp is showing the chat list, or say 'send WhatsApp to $contact' to start a new message."
            } catch (e: Exception) {
                Log.e(TAG, "Error opening chat", e)
                "Something went wrong trying to open the chat with $contact."
            }
        }
    }

    fun readChat(nodeTreeJson: String): String {
        val messages = parseChatMessages(nodeTreeJson)
        cachedMessages = messages
        messageIndex = 0

        if (messages.isEmpty()) {
            return "I can see the chat but couldn't read any messages yet. It might still be loading."
        }

        // Show last N messages in chronological order
        val lastMessages = messages.takeLast(MESSAGES_PER_PAGE)
        messageIndex = (messages.size - MESSAGES_PER_PAGE).coerceAtLeast(0)

        val sb = StringBuilder()
        val contact = currentChatContact ?: "this chat"
        sb.append("Chat with $contact. ${messages.size} messages visible. ")

        lastMessages.forEachIndexed { index, msg ->
            if (msg.isMedia) {
                sb.append("${msg.sender}: ${msg.mediaType}")
            } else {
                sb.append("${msg.sender}: ${msg.text}")
            }
            if (msg.time.isNotEmpty()) sb.append(" (${msg.time})")
            sb.append(". ")
        }

        if (messages.size > MESSAGES_PER_PAGE) {
            sb.append("Say 'read more' to hear older messages.")
        }
        return sb.toString()
    }

    fun readMore(): String {
        if (cachedMessages.isEmpty()) {
            return "No messages loaded. Open a chat first and say 'read chat'."
        }

        if (messageIndex <= 0) {
            return "That's all the messages I can see. Scroll up in the chat for older messages."
        }

        val end = messageIndex
        val start = (end - MESSAGES_PER_PAGE).coerceAtLeast(0)
        val olderMessages = cachedMessages.subList(start, end)
        messageIndex = start

        val sb = StringBuilder("Older messages: ")
        olderMessages.forEachIndexed { index, msg ->
            if (msg.isMedia) {
                sb.append("${msg.sender}: ${msg.mediaType}")
            } else {
                sb.append("${msg.sender}: ${msg.text}")
            }
            if (msg.time.isNotEmpty()) sb.append(" (${msg.time})")
            sb.append(". ")
        }

        if (start > 0) {
            sb.append("Say 'read more' for even older messages.")
        } else {
            sb.append("That's all the messages I can see.")
        }
        return sb.toString()
    }

    // --- Sending messages ---

    fun prepareSend(contact: String, message: String): String {
        pendingSendContact = contact
        pendingSendText = message
        return "Ready to send to $contact: '$message'. Say 'confirm' to send, or 'cancel' to discard."
    }

    suspend fun sendMessage(text: String, accessibilityService: AccessibilityService): String {
        return withContext(Dispatchers.Main) {
            try {
                val root = accessibilityService.rootInActiveWindow
                    ?: return@withContext "I can't interact with the screen right now."

                // Find the compose/message input field
                val editField = findEditableField(root)
                if (editField != null) {
                    val args = Bundle().apply {
                        putCharSequence(
                            AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                            text
                        )
                    }
                    editField.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                    delay(500)

                    // Find and tap the send button
                    val sendButton = findSendButton(root)
                    if (sendButton != null) {
                        sendButton.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                        root.recycle()
                        pendingSendText = null
                        pendingSendContact = null
                        return@withContext "Message sent."
                    }

                    root.recycle()
                    return@withContext "I typed the message but couldn't find the send button. You may need to tap send manually."
                }

                root.recycle()
                "I couldn't find the message input field. Make sure a chat is open."
            } catch (e: Exception) {
                Log.e(TAG, "Error sending message via accessibility", e)
                "Something went wrong trying to send the message."
            }
        }
    }

    fun sendViaIntent(contact: String, message: String): String {
        return try {
            // Try using WhatsApp's direct share intent
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                setPackage(WHATSAPP_PACKAGE)
                putExtra(Intent.EXTRA_TEXT, message)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }

            // Check if WhatsApp can handle this intent
            if (intent.resolveActivity(context.packageManager) != null) {
                context.startActivity(intent)
                "I opened WhatsApp to send a message to $contact. You may need to select the contact and tap send."
            } else {
                // Try WhatsApp Business
                intent.setPackage(WHATSAPP_BUSINESS_PACKAGE)
                if (intent.resolveActivity(context.packageManager) != null) {
                    context.startActivity(intent)
                    "I opened WhatsApp Business to send a message. You may need to select the contact and tap send."
                } else {
                    "WhatsApp doesn't seem to be installed."
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error sending via intent", e)
            "I couldn't open WhatsApp to send the message."
        }
    }

    suspend fun playVoiceMessage(accessibilityService: AccessibilityService): String {
        return withContext(Dispatchers.Main) {
            try {
                val root = accessibilityService.rootInActiveWindow
                    ?: return@withContext "I can't interact with the screen right now."

                // Look for voice message play button in the chat
                val playButton = findVoiceMessagePlayButton(root)
                if (playButton != null) {
                    playButton.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    root.recycle()
                    return@withContext "Playing voice message."
                }

                root.recycle()
                "I couldn't find a voice message to play in this chat."
            } catch (e: Exception) {
                Log.e(TAG, "Error playing voice message", e)
                "Something went wrong trying to play the voice message."
            }
        }
    }

    fun getPendingSendText(): String? = pendingSendText
    fun getPendingSendContact(): String? = pendingSendContact
    fun clearPending() {
        pendingSendText = null
        pendingSendContact = null
    }

    // --- Chat message parsing ---

    private fun parseChatMessages(nodeTreeJson: String): List<ChatMessage> {
        return try {
            val root = JSONObject(nodeTreeJson)
            val messages = mutableListOf<ChatMessage>()
            extractChatMessages(root, messages)
            Log.i(TAG, "Parsed ${messages.size} chat messages from node tree")
            messages
        } catch (e: Exception) {
            Log.e(TAG, "Error parsing chat messages", e)
            emptyList()
        }
    }

    private fun extractChatMessages(node: JSONObject, messages: MutableList<ChatMessage>) {
        val contentDesc = node.optString("contentDescription", "")
        val className = node.optString("className", "")
        val text = node.optString("text", "")

        // WhatsApp message bubbles typically have content descriptions like:
        // "ContactName, message text, 10:30 AM" or
        // "You, message text, 10:31 AM"
        if (contentDesc.isNotEmpty() && isMessageBubble(contentDesc, className)) {
            val msg = parseMessageFromContentDescription(contentDesc)
            if (msg != null) {
                messages.add(msg)
            }
        }

        // Recurse into children
        val children = node.optJSONArray("children")
        if (children != null) {
            for (i in 0 until children.length()) {
                extractChatMessages(children.getJSONObject(i), messages)
            }
        }
    }

    private fun isMessageBubble(contentDesc: String, className: String): Boolean {
        // Message bubbles typically have multiple parts separated by commas or periods
        // and contain time indicators
        val parts = contentDesc.split(",", ".").map { it.trim() }
        if (parts.size < 2) return false

        // Filter out navigation/UI elements
        val lowerDesc = contentDesc.lowercase()
        val uiKeywords = listOf("tab ", "button", "navigation", "new chat", "menu",
            "search", "camera", "back", "voice call", "video call", "attach")
        if (uiKeywords.any { lowerDesc.startsWith(it) }) return false

        // Messages typically contain a time pattern
        val hasTime = Regex("\\d{1,2}:\\d{2}\\s*(AM|PM|am|pm)?").containsMatchIn(contentDesc)
        return hasTime
    }

    private fun parseMessageFromContentDescription(desc: String): ChatMessage? {
        try {
            val lowerDesc = desc.lowercase()

            // Detect media messages
            val mediaKeywords = mapOf(
                "photo" to "a photo",
                "image" to "an image",
                "voice message" to "a voice message",
                "audio" to "an audio message",
                "video" to "a video",
                "sticker" to "a sticker",
                "gif" to "a GIF",
                "document" to "a document",
                "contact card" to "a contact card",
                "location" to "a location"
            )

            var mediaType = ""
            var isMedia = false
            for ((keyword, description) in mediaKeywords) {
                if (lowerDesc.contains(keyword)) {
                    mediaType = description
                    isMedia = true
                    break
                }
            }

            // Try comma-separated format: "Sender, message, time"
            val parts = desc.split(",").map { it.trim() }.filter { it.isNotEmpty() }
            if (parts.size >= 2) {
                val sender = parts[0]

                // Find the time part (usually last, short, contains colon)
                val timePart = parts.lastOrNull {
                    it.length <= 15 && Regex("\\d{1,2}:\\d{2}").containsMatchIn(it)
                } ?: ""

                val messageParts = parts.drop(1).filter { it != timePart }
                val messageText = messageParts.joinToString(", ").trim()

                if (sender.isNotEmpty()) {
                    return ChatMessage(
                        sender = sender,
                        text = if (isMedia && messageText.isEmpty()) mediaType else messageText,
                        time = timePart.trim(),
                        isMedia = isMedia,
                        mediaType = mediaType
                    )
                }
            }

            // Try period-separated format
            val periodParts = desc.split(".").map { it.trim() }.filter { it.isNotEmpty() }
            if (periodParts.size >= 2) {
                val sender = periodParts[0]
                val timePart = periodParts.lastOrNull {
                    it.length <= 15 && Regex("\\d{1,2}:\\d{2}").containsMatchIn(it)
                } ?: ""

                val messageParts = periodParts.drop(1).filter { it != timePart }
                val messageText = messageParts.joinToString(". ").trim()

                if (sender.isNotEmpty()) {
                    return ChatMessage(
                        sender = sender,
                        text = if (isMedia && messageText.isEmpty()) mediaType else messageText,
                        time = timePart.trim(),
                        isMedia = isMedia,
                        mediaType = mediaType
                    )
                }
            }

            return null
        } catch (e: Exception) {
            Log.w(TAG, "Failed to parse message from: ${desc.take(100)}", e)
            return null
        }
    }

    // --- Accessibility node helpers ---

    private fun findNodeByText(node: AccessibilityNodeInfo, text: String): AccessibilityNodeInfo? {
        val nodeText = node.text?.toString() ?: ""
        val nodeDesc = node.contentDescription?.toString() ?: ""

        if (nodeText.contains(text, ignoreCase = true) || nodeDesc.contains(text, ignoreCase = true)) {
            return node
        }

        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val result = findNodeByText(child, text)
            if (result != null) return result
            child.recycle()
        }
        return null
    }

    private fun findClickableParent(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var current = node.parent ?: return null
        repeat(5) {
            if (current.isClickable) return current
            val parent = current.parent ?: return null
            current = parent
        }
        return null
    }

    private fun findEditableField(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isEditable) return node

        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val result = findEditableField(child)
            if (result != null) return result
            child.recycle()
        }
        return null
    }

    private fun findSendButton(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val text = node.text?.toString()?.lowercase() ?: ""
        val desc = node.contentDescription?.toString()?.lowercase() ?: ""

        if (node.isClickable && (
                text == "send" || desc.contains("send")
            )) {
            return node
        }

        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val result = findSendButton(child)
            if (result != null) return result
            child.recycle()
        }
        return null
    }

    private fun findVoiceMessagePlayButton(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val desc = node.contentDescription?.toString()?.lowercase() ?: ""

        // Voice message play buttons typically have content descriptions like "Play" or "play voice message"
        if (node.isClickable && (
                desc.contains("play") && (desc.contains("voice") || desc.contains("audio") || desc.length <= 10)
            )) {
            return node
        }

        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val result = findVoiceMessagePlayButton(child)
            if (result != null) return result
            child.recycle()
        }
        return null
    }

    // --- Conversation parsing (existing) ---

    private fun parseConversations(nodeTreeJson: String): List<Conversation> {
        return try {
            val root = JSONObject(nodeTreeJson)
            val conversations = mutableListOf<Conversation>()
            extractConversations(root, conversations)
            Log.i(TAG, "Parsed ${conversations.size} conversations from node tree")
            conversations
        } catch (e: Exception) {
            Log.e(TAG, "Error parsing WhatsApp conversations", e)
            emptyList()
        }
    }

    private fun extractConversations(node: JSONObject, conversations: MutableList<Conversation>) {
        // WhatsApp conversation list items typically have content descriptions
        // that follow patterns like:
        // "ContactName, last message preview, timestamp"
        // or individual text nodes within a conversation row container.
        //
        // We look for content descriptions on conversation row containers,
        // or reconstruct from child text nodes.

        val contentDesc = node.optString("contentDescription", "")
        val className = node.optString("className", "")
        val text = node.optString("text", "")

        // WhatsApp uses content descriptions on conversation items that contain
        // contact name, message preview, and timestamp info
        if (contentDesc.isNotEmpty() && isConversationItem(contentDesc, className)) {
            val conv = parseConversationFromContentDescription(contentDesc)
            if (conv != null) {
                conversations.add(conv)
            }
        }

        // Recurse into children
        val children = node.optJSONArray("children")
        if (children != null) {
            for (i in 0 until children.length()) {
                extractConversations(children.getJSONObject(i), conversations)
            }
        }
    }

    private fun isConversationItem(contentDesc: String, className: String): Boolean {
        // WhatsApp conversation items are typically in ViewGroup/FrameLayout containers
        // with content descriptions that have multiple comma-separated parts
        // and don't look like button labels or navigation elements
        val parts = contentDesc.split(",")
        if (parts.size < 2) return false

        // Filter out navigation elements and buttons
        val lowerDesc = contentDesc.lowercase()
        val navKeywords = listOf("tab ", "button", "navigation", "new chat", "menu", "search", "camera")
        if (navKeywords.any { lowerDesc.startsWith(it) }) return false

        return true
    }

    private fun parseConversationFromContentDescription(desc: String): Conversation? {
        // WhatsApp content descriptions for conversation items commonly follow:
        // "ContactName. timestamp. last message text"
        // or "ContactName, last message, timestamp"
        // Unread conversations may include markers like "unread" or a count
        try {
            val lowerDesc = desc.lowercase()
            val isUnread = lowerDesc.contains("unread") ||
                lowerDesc.contains("new message") ||
                lowerDesc.contains("ungelesene")  // German locale support

            // Try period-separated format first (common WhatsApp format)
            val periodParts = desc.split(".").map { it.trim() }.filter { it.isNotEmpty() }
            if (periodParts.size >= 2) {
                val contactName = periodParts[0]
                    .replace(Regex("\\d+\\s*(unread|new)\\s*(message)?s?", RegexOption.IGNORE_CASE), "")
                    .trim()

                // Timestamp is usually short (e.g., "10:30 AM", "Yesterday", "3/28/26")
                val timestamp = if (periodParts.size >= 3) {
                    findTimestamp(periodParts)
                } else {
                    ""
                }

                val lastMessage = if (periodParts.size >= 3) {
                    periodParts.drop(1)
                        .filter { it != timestamp }
                        .joinToString(". ")
                        .trim()
                } else {
                    periodParts.getOrElse(1) { "" }.trim()
                }

                if (contactName.isNotEmpty()) {
                    return Conversation(
                        contactName = contactName,
                        lastMessage = lastMessage,
                        timestamp = timestamp,
                        isUnread = isUnread
                    )
                }
            }

            // Fall back to comma-separated format
            val commaParts = desc.split(",").map { it.trim() }.filter { it.isNotEmpty() }
            if (commaParts.size >= 2) {
                val contactName = commaParts[0]
                    .replace(Regex("\\d+\\s*(unread|new)\\s*(message)?s?", RegexOption.IGNORE_CASE), "")
                    .trim()
                val lastMessage = commaParts.drop(1).dropLast(if (commaParts.size > 2) 1 else 0).joinToString(", ").trim()
                val timestamp = if (commaParts.size > 2) commaParts.last().trim() else ""

                if (contactName.isNotEmpty()) {
                    return Conversation(
                        contactName = contactName,
                        lastMessage = lastMessage,
                        timestamp = timestamp,
                        isUnread = isUnread
                    )
                }
            }

            return null
        } catch (e: Exception) {
            Log.w(TAG, "Failed to parse conversation from: ${desc.take(100)}", e)
            return null
        }
    }

    private fun findTimestamp(parts: List<String>): String {
        // Timestamps are typically short strings like "10:30 AM", "Yesterday", "Monday", "3/28/26"
        val timestampPatterns = listOf(
            Regex("\\d{1,2}:\\d{2}\\s*(AM|PM|am|pm)?"),  // Time
            Regex("\\d{1,2}/\\d{1,2}/\\d{2,4}"),          // Date
            Regex("(?i)(yesterday|today|monday|tuesday|wednesday|thursday|friday|saturday|sunday)")
        )

        for (part in parts) {
            val trimmed = part.trim()
            if (trimmed.length <= 20 && timestampPatterns.any { it.containsMatchIn(trimmed) }) {
                return trimmed
            }
        }
        return ""
    }
}
