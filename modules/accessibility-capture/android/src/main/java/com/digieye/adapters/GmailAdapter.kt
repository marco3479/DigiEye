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

class GmailAdapter(private val context: Context) {

    companion object {
        private const val TAG = "GmailAdapter"
        private const val GMAIL_PACKAGE = "com.google.android.gm"
        private const val PAGE_SIZE = 5
        private const val EMAIL_BODY_PAGE_SIZE = 4
        private const val NAV_DELAY_MS = 1500L

        private val UI_KEYWORDS = listOf(
            "navigate up",
            "open navigation drawer",
            "compose",
            "search",
            "refresh",
            "more options",
            "mail",
            "meet",
            "chat",
            "button",
            "tab",
            "account",
            "selected",
            "reply",
            "reply all",
            "forward",
            "archive",
            "delete",
            "mark unread",
            "move to",
            "label",
            "more options",
            "show details",
            "hide details",
            "back"
        )
    }

    data class EmailItem(
        val sender: String,
        val subject: String,
        val preview: String,
        val time: String,
        val isUnread: Boolean
    )

    data class OpenEmail(
        val sender: String,
        val subject: String,
        val date: String,
        val bodySegments: List<String>,
        val attachments: List<String>
    )

    private val contactsAdapter = ContactsAdapter(context)
    private var cachedEmails: List<EmailItem> = emptyList()
    private var currentIndex: Int = 0
    private var openEmail: OpenEmail? = null
    private var openEmailIndex: Int = 0

    fun launchGmail(): Boolean {
        val intent = context.packageManager.getLaunchIntentForPackage(GMAIL_PACKAGE) ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        return true
    }

    fun isGmailVisible(nodeTreeJson: String): Boolean {
        return try {
            nodeTreeJson.contains(GMAIL_PACKAGE)
        } catch (e: Exception) {
            false
        }
    }

    fun checkInbox(nodeTreeJson: String): String {
        val emails = parseInboxEmails(nodeTreeJson)
            .distinctBy { "${it.sender}|${it.subject}|${it.time}|${it.preview.take(40)}" }
        val sorted = emails.sortedWith(compareByDescending<EmailItem> { it.isUnread })

        cachedEmails = sorted
        currentIndex = 0
        clearOpenEmail()

        if (sorted.isEmpty()) {
            return "I opened Gmail but couldn't find any emails yet. It might still be loading. Try again in a moment."
        }

        val unreadCount = sorted.count { it.isUnread }
        val sb = StringBuilder()
        if (unreadCount > 0) {
            sb.append("You have $unreadCount unread email${if (unreadCount == 1) "" else "s"}. ")
        } else {
            sb.append("No unread email right now. ")
        }

        sb.append(formatPage(isFirstPage = true))
        return sb.toString()
    }

    fun readMore(): String {
        openEmail?.let {
            if (openEmailIndex >= it.bodySegments.size) {
                return "That's the end of the email."
            }
            return formatOpenEmailPage(isFirstPage = false)
        }

        if (cachedEmails.isEmpty()) {
            return "No emails loaded. Say 'check Gmail' first."
        }

        if (currentIndex >= cachedEmails.size) {
            return "No more emails."
        }

        return formatPage(isFirstPage = false)
    }

    fun getCachedEmails(): List<EmailItem> = cachedEmails

    suspend fun readEmail(index: Int, nodeTreeJson: String, accessibilityService: AccessibilityService): String {
        ensureInboxCache(nodeTreeJson)
        val email = cachedEmails.getOrNull(index - 1)
            ?: return "I couldn't find email number $index. Say 'check Gmail' first to refresh the inbox."

        return withContext(Dispatchers.Main) {
            try {
                val root = accessibilityService.rootInActiveWindow
                    ?: return@withContext "I can't see the Gmail screen right now."

                val emailNode = findEmailRowNode(root, email)
                if (emailNode == null) {
                    root.recycle()
                    return@withContext "I couldn't find email number $index on the visible Gmail screen. Try 'check Gmail' again."
                }

                emailNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                root.recycle()
                delay(NAV_DELAY_MS)

                val detailRoot = accessibilityService.rootInActiveWindow
                    ?: return@withContext "I opened the email, but I couldn't read it yet."

                val parsed = parseOpenEmail(detailRoot, email)
                detailRoot.recycle()

                openEmail = parsed
                openEmailIndex = 0
                formatOpenEmailPage(isFirstPage = true)
            } catch (e: Exception) {
                Log.e(TAG, "Error reading Gmail email", e)
                "Something went wrong trying to open that email."
            }
        }
    }

    suspend fun replyToEmail(message: String, accessibilityService: AccessibilityService): String {
        return withContext(Dispatchers.Main) {
            try {
                val root = accessibilityService.rootInActiveWindow
                    ?: return@withContext "I can't see the email screen right now."

                val replyButton = findActionButton(root, listOf("reply"))
                if (replyButton == null) {
                    root.recycle()
                    return@withContext "I couldn't find the reply button. Open an email first."
                }

                replyButton.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                root.recycle()
                delay(800)

                val composeRoot = accessibilityService.rootInActiveWindow
                    ?: return@withContext "I opened reply, but I can't type into it yet."

                val editField = findEditableField(composeRoot)
                if (editField == null) {
                    composeRoot.recycle()
                    return@withContext "I opened reply, but couldn't find the message field."
                }

                val args = Bundle().apply {
                    putCharSequence(
                        AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                        message
                    )
                }
                editField.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                composeRoot.recycle()

                val recipient = openEmail?.sender ?: "that email"
                "Reply drafted to $recipient: '$message'. Review it and say confirm when Gmail sending is wired through the orchestrator."
            } catch (e: Exception) {
                Log.e(TAG, "Error replying to email", e)
                "Something went wrong trying to draft the reply."
            }
        }
    }

    fun composeEmail(to: String, subject: String?, body: String?): String {
        val resolvedEmail = resolveRecipientEmail(to) ?: return "I couldn't find an email address for $to."

        return try {
            val mailUri = Uri.parse("mailto:$resolvedEmail").buildUpon().apply {
                if (!subject.isNullOrBlank()) appendQueryParameter("subject", subject)
                if (!body.isNullOrBlank()) appendQueryParameter("body", body)
            }.build()

            val intent = Intent(Intent.ACTION_SENDTO, mailUri).apply {
                setPackage(GMAIL_PACKAGE)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }

            if (intent.resolveActivity(context.packageManager) == null) {
                return "Gmail doesn't seem to be installed."
            }

            context.startActivity(intent)
            buildString {
                append("Opened a Gmail draft to $resolvedEmail")
                if (!subject.isNullOrBlank()) append(" with subject '$subject'")
                if (!body.isNullOrBlank()) append(". The body is prefilled.")
                else append(".")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error composing email", e)
            "I couldn't open Gmail compose right now."
        }
    }

    suspend fun deleteEmail(accessibilityService: AccessibilityService): String {
        return performMailboxAction(
            accessibilityService = accessibilityService,
            actionLabels = listOf("delete", "move to trash", "trash"),
            successMessage = "Email deleted."
        )
    }

    suspend fun archiveEmail(accessibilityService: AccessibilityService): String {
        return performMailboxAction(
            accessibilityService = accessibilityService,
            actionLabels = listOf("archive"),
            successMessage = "Email archived."
        )
    }

    private fun formatPage(isFirstPage: Boolean): String {
        val end = minOf(currentIndex + PAGE_SIZE, cachedEmails.size)
        val page = cachedEmails.subList(currentIndex, end)

        val sb = StringBuilder()
        if (!isFirstPage) {
            sb.append("More emails. ")
        }

        page.forEachIndexed { index, email ->
            sb.append("${currentIndex + index + 1}: ${email.sender}")
            if (email.isUnread) sb.append(" (unread)")
            if (email.subject.isNotBlank()) sb.append(", ${email.subject}")
            if (email.preview.isNotBlank()) sb.append(" — ${email.preview.take(80)}")
            if (email.time.isNotBlank()) sb.append(", ${email.time}")
            sb.append(". ")
        }

        currentIndex = end
        if (currentIndex < cachedEmails.size) {
            sb.append("Say 'read more' for older emails.")
        } else {
            sb.append("That's all the emails I can see.")
        }

        return sb.toString()
    }

    private fun formatOpenEmailPage(isFirstPage: Boolean): String {
        val email = openEmail ?: return "No email is open right now."
        val end = minOf(openEmailIndex + EMAIL_BODY_PAGE_SIZE, email.bodySegments.size)
        val page = email.bodySegments.subList(openEmailIndex, end)

        val sb = StringBuilder()
        if (isFirstPage) {
            sb.append("From: ${email.sender}. ")
            sb.append("Subject: ${email.subject.ifBlank { "No subject" }}. ")
            if (email.date.isNotBlank()) {
                sb.append("Date: ${email.date}. ")
            }
            if (email.attachments.isNotEmpty()) {
                sb.append("Attachments: ${email.attachments.joinToString(", ")}. ")
            }
        } else {
            sb.append("More of the email. ")
        }

        if (page.isNotEmpty()) {
            sb.append("Body: ${page.joinToString(" ")}. ")
        } else if (isFirstPage) {
            sb.append("I couldn't extract the body text clearly. ")
        }

        openEmailIndex = end
        if (openEmailIndex < email.bodySegments.size) {
            sb.append("Say 'read more' for the rest of this email.")
        } else {
            sb.append("That's the end of the email.")
        }
        return sb.toString()
    }

    private fun parseInboxEmails(nodeTreeJson: String): List<EmailItem> {
        return try {
            val root = JSONObject(nodeTreeJson)
            val emails = mutableListOf<EmailItem>()
            extractEmails(root, emails)
            Log.i(TAG, "Parsed ${emails.size} emails from node tree")
            emails
        } catch (e: Exception) {
            Log.e(TAG, "Error parsing Gmail inbox", e)
            emptyList()
        }
    }

    private fun extractEmails(node: JSONObject, emails: MutableList<EmailItem>) {
        val contentDesc = node.optString("contentDescription", "")
        val className = node.optString("className", "")
        val isClickable = node.optBoolean("isClickable", false)

        if (contentDesc.isNotBlank() && isInboxCandidate(contentDesc, className)) {
            parseEmailFromContentDescription(contentDesc)?.let { emails.add(it) }
        } else if (isClickable) {
            parseEmailFromTextChildren(node)?.let { emails.add(it) }
        }

        val children = node.optJSONArray("children")
        if (children != null) {
            for (i in 0 until children.length()) {
                extractEmails(children.getJSONObject(i), emails)
            }
        }
    }

    private fun isInboxCandidate(contentDesc: String, className: String): Boolean {
        val lower = contentDesc.lowercase()
        if (UI_KEYWORDS.any { lower.startsWith(it) || lower == it }) return false
        if (contentDesc.length < 12) return false
        if (!className.contains("View", ignoreCase = true) &&
            !className.contains("Layout", ignoreCase = true) &&
            !className.contains("Recycler", ignoreCase = true)
        ) {
            return false
        }

        val parts = splitParts(contentDesc)
        if (parts.size < 3) return false

        val hasTime = parts.any { looksLikeTime(it) }
        val hasUnread = lower.contains("unread")
        return hasTime || hasUnread
    }

    private fun parseEmailFromContentDescription(desc: String): EmailItem? {
        return try {
            val parts = splitParts(desc)
                .map { sanitizePart(it) }
                .filter { it.isNotBlank() && !looksLikeUiLabel(it) }
            if (parts.size < 3) return null

            val isUnread = parts.any { it.equals("unread", ignoreCase = true) } ||
                desc.lowercase().contains("unread")

            val filteredParts = parts.filterNot { it.equals("unread", ignoreCase = true) || it.equals("starred", ignoreCase = true) }
            val timeIndex = filteredParts.indexOfLast { looksLikeTime(it) }
            val time = if (timeIndex >= 0) filteredParts[timeIndex] else ""

            val bodyParts = if (timeIndex >= 0) filteredParts.filterIndexed { index, _ -> index != timeIndex } else filteredParts
            if (bodyParts.size < 2) return null

            val sender = bodyParts.firstOrNull()?.takeIf { it.isNotBlank() } ?: return null
            val subject = bodyParts.getOrNull(1).orEmpty()
            val preview = bodyParts.drop(2).joinToString(" ").trim()

            if (sender.isBlank() || (subject.isBlank() && preview.isBlank())) return null

            EmailItem(
                sender = sender,
                subject = subject,
                preview = preview,
                time = time,
                isUnread = isUnread
            )
        } catch (e: Exception) {
            Log.w(TAG, "Failed to parse email from description: ${desc.take(120)}", e)
            null
        }
    }

    private fun ensureInboxCache(nodeTreeJson: String) {
        if (cachedEmails.isNotEmpty()) return
        val emails = parseInboxEmails(nodeTreeJson)
            .distinctBy { "${it.sender}|${it.subject}|${it.time}|${it.preview.take(40)}" }
            .sortedWith(compareByDescending<EmailItem> { it.isUnread })
        cachedEmails = emails
        currentIndex = 0
    }

    private fun parseEmailFromTextChildren(node: JSONObject): EmailItem? {
        val texts = mutableListOf<String>()
        collectTexts(node, texts)
        val parts = texts
            .map { sanitizePart(it) }
            .filter { it.isNotBlank() && !looksLikeUiLabel(it) }
            .distinct()

        if (parts.size < 3) return null

        val timeIndex = parts.indexOfLast { looksLikeTime(it) }
        if (timeIndex < 0) return null

        val sender = parts.firstOrNull() ?: return null
        val subject = parts.getOrNull(1).orEmpty()
        val preview = parts.filterIndexed { index, _ -> index > 1 && index != timeIndex }.joinToString(" ").trim()
        val time = parts[timeIndex]
        val isUnread = node.optString("contentDescription", "").lowercase().contains("unread") ||
            parts.any { it.equals("unread", ignoreCase = true) }

        if (sender.isBlank() || (subject.isBlank() && preview.isBlank())) return null

        return EmailItem(
            sender = sender,
            subject = subject,
            preview = preview,
            time = time,
            isUnread = isUnread
        )
    }

    private fun collectTexts(node: JSONObject, texts: MutableList<String>) {
        val text = node.optString("text", "").trim()
        val contentDesc = node.optString("contentDescription", "").trim()

        if (text.isNotBlank()) {
            texts.add(text)
        } else if (contentDesc.isNotBlank() && !contentDesc.contains(",")) {
            texts.add(contentDesc)
        }

        val children = node.optJSONArray("children") ?: return
        for (i in 0 until children.length()) {
            collectTexts(children.getJSONObject(i), texts)
        }
    }

    private fun splitParts(value: String): List<String> {
        return value
            .split("\n", ",", "•", "|")
            .map { it.trim() }
            .flatMap { part -> part.split("  ").map { inner -> inner.trim() } }
            .filter { it.isNotBlank() }
    }

    private fun sanitizePart(value: String): String {
        return value
            .replace(Regex("\\s+"), " ")
            .replace(Regex("^(Inbox|Primary|Social|Promotions)\\s*:?\\s*", RegexOption.IGNORE_CASE), "")
            .trim()
    }

    private fun looksLikeUiLabel(value: String): Boolean {
        val lower = value.lowercase()
        return UI_KEYWORDS.any { lower == it || lower.startsWith("$it ") }
    }

    private fun looksLikeTime(value: String): Boolean {
        val trimmed = value.trim()
        return trimmed.matches(Regex("\\d{1,2}:\\d{2}\\s*(AM|PM|am|pm)?")) ||
            trimmed.matches(Regex("(Mon|Tue|Wed|Thu|Fri|Sat|Sun)", RegexOption.IGNORE_CASE)) ||
            trimmed.matches(Regex("(Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec)\\s+\\d{1,2}", RegexOption.IGNORE_CASE)) ||
            trimmed.matches(Regex("\\d+\\s*(m|min|h|hr|d|day|days|w|wk|weeks)", RegexOption.IGNORE_CASE)) ||
            trimmed.equals("yesterday", ignoreCase = true) ||
            trimmed.equals("today", ignoreCase = true)
    }

    private fun clearOpenEmail() {
        openEmail = null
        openEmailIndex = 0
    }

    private fun resolveRecipientEmail(to: String): String? {
        if (to.contains("@")) return to

        val emails = contactsAdapter.getEmailAddresses(to)
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()

        return when {
            emails.isEmpty() -> null
            else -> emails.first()
        }
    }

    private suspend fun performMailboxAction(
        accessibilityService: AccessibilityService,
        actionLabels: List<String>,
        successMessage: String
    ): String {
        return withContext(Dispatchers.Main) {
            try {
                val root = accessibilityService.rootInActiveWindow
                    ?: return@withContext "I can't see the email screen right now."

                val button = findActionButton(root, actionLabels)
                if (button == null) {
                    root.recycle()
                    return@withContext "I couldn't find that Gmail action on the current screen."
                }

                button.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                root.recycle()
                delay(1000)
                ensureInboxVisible(accessibilityService)
                clearOpenEmail()
                successMessage
            } catch (e: Exception) {
                Log.e(TAG, "Error performing Gmail action", e)
                "Something went wrong trying to complete that Gmail action."
            }
        }
    }

    private suspend fun ensureInboxVisible(accessibilityService: AccessibilityService) {
        val root = accessibilityService.rootInActiveWindow ?: return
        val onInbox = looksLikeInboxScreen(root)
        root.recycle()
        if (!onInbox) {
            accessibilityService.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
            delay(500)
        }
    }

    private fun findEmailRowNode(root: AccessibilityNodeInfo, email: EmailItem): AccessibilityNodeInfo? {
        val searchTerms = listOf(email.subject, email.sender, email.preview)
            .filter { it.isNotBlank() }
            .distinct()

        for (term in searchTerms) {
            val matches = root.findAccessibilityNodeInfosByText(term)
            for (node in matches) {
                val clickable = findClickableAncestorOrSelf(node) ?: node
                if (subtreeContains(clickable, email.sender) ||
                    subtreeContains(clickable, email.subject) ||
                    subtreeContains(clickable, email.preview.take(20))
                ) {
                    return clickable
                }
            }
        }
        return null
    }

    private fun subtreeContains(node: AccessibilityNodeInfo?, value: String): Boolean {
        if (node == null || value.isBlank()) return false
        val text = node.text?.toString().orEmpty()
        val desc = node.contentDescription?.toString().orEmpty()
        if (text.contains(value, ignoreCase = true) || desc.contains(value, ignoreCase = true)) {
            return true
        }

        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val result = subtreeContains(child, value)
            child.recycle()
            if (result) return true
        }
        return false
    }

    private fun parseOpenEmail(root: AccessibilityNodeInfo, fallback: EmailItem): OpenEmail {
        val rawStrings = mutableListOf<String>()
        collectVisibleStrings(root, rawStrings)

        val normalized = rawStrings
            .map { sanitizePart(it) }
            .filter { it.isNotBlank() }
            .distinct()

        val sender = extractSender(normalized) ?: fallback.sender
        val subject = extractSubject(normalized, fallback)
        val date = normalized.firstOrNull { looksLikeEmailDate(it) } ?: fallback.time
        val attachments = normalized.filter { looksLikeAttachment(it) }.distinct()

        val bodySegments = normalized
            .filterNot { looksLikeDetailUiLabel(it) }
            .filterNot { it.equals(subject, ignoreCase = true) }
            .filterNot { it.equals(sender, ignoreCase = true) }
            .filterNot { it.equals(date, ignoreCase = true) }
            .filterNot { attachments.contains(it) }
            .filterNot { looksLikeEmailAddress(it) && !it.contains(" ") }
            .flatMap { splitBodySegment(it) }
            .filter { it.isNotBlank() }
            .distinct()

        return OpenEmail(
            sender = sender.ifBlank { "Unknown sender" },
            subject = subject,
            date = date,
            bodySegments = bodySegments,
            attachments = attachments
        )
    }

    private fun collectVisibleStrings(node: AccessibilityNodeInfo, strings: MutableList<String>) {
        val text = node.text?.toString()?.trim().orEmpty()
        val desc = node.contentDescription?.toString()?.trim().orEmpty()

        if (text.isNotBlank()) {
            strings.add(text)
        }
        if (desc.isNotBlank() && desc != text) {
            strings.add(desc)
        }

        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            collectVisibleStrings(child, strings)
            child.recycle()
        }
    }

    private fun extractSender(values: List<String>): String? {
        values.firstOrNull {
            it.startsWith("from:", ignoreCase = true) || it.startsWith("from ", ignoreCase = true)
        }?.let {
            return it.substringAfter("from").trim().trim(':').trim()
        }

        return values.firstOrNull { looksLikeEmailAddress(it) }
    }

    private fun extractSubject(values: List<String>, fallback: EmailItem): String {
        if (fallback.subject.isNotBlank()) return fallback.subject

        return values.firstOrNull {
            !looksLikeDetailUiLabel(it) &&
                !looksLikeEmailDate(it) &&
                !looksLikeEmailAddress(it) &&
                it.length > 3
        } ?: ""
    }

    private fun splitBodySegment(value: String): List<String> {
        val collapsed = value.replace(Regex("\\s+"), " ").trim()
        if (collapsed.length <= 220) return listOf(collapsed)

        return collapsed
            .split(Regex("(?<=[.!?])\\s+"))
            .map { it.trim() }
            .filter { it.isNotBlank() }
    }

    private fun looksLikeDetailUiLabel(value: String): Boolean {
        val lower = value.lowercase()
        return UI_KEYWORDS.any { lower == it || lower.startsWith("$it ") } ||
            lower.startsWith("from:") ||
            lower.startsWith("to:")
    }

    private fun looksLikeEmailAddress(value: String): Boolean {
        return value.matches(Regex("[A-Z0-9._%+-]+@[A-Z0-9.-]+\\.[A-Z]{2,}", RegexOption.IGNORE_CASE))
    }

    private fun looksLikeEmailDate(value: String): Boolean {
        val trimmed = value.trim()
        return trimmed.matches(Regex(".*\\b\\d{1,2}:\\d{2}\\s*(AM|PM|am|pm)?\\b.*")) ||
            trimmed.matches(Regex(".*\\b(Mon|Tue|Wed|Thu|Fri|Sat|Sun)\\b.*", RegexOption.IGNORE_CASE)) ||
            trimmed.matches(Regex(".*\\b(Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec)\\b.*", RegexOption.IGNORE_CASE)) ||
            trimmed.matches(Regex(".*\\b\\d{1,2}/\\d{1,2}/\\d{2,4}\\b.*")) ||
            trimmed.equals("today", ignoreCase = true) ||
            trimmed.equals("yesterday", ignoreCase = true)
    }

    private fun looksLikeAttachment(value: String): Boolean {
        val lower = value.lowercase()
        return lower.contains("attachment") ||
            lower.endsWith(".pdf") ||
            lower.endsWith(".doc") ||
            lower.endsWith(".docx") ||
            lower.endsWith(".xls") ||
            lower.endsWith(".xlsx") ||
            lower.endsWith(".ppt") ||
            lower.endsWith(".pptx") ||
            lower.endsWith(".jpg") ||
            lower.endsWith(".jpeg") ||
            lower.endsWith(".png") ||
            lower.endsWith(".gif") ||
            lower.endsWith(".zip")
    }

    private fun findActionButton(root: AccessibilityNodeInfo, labels: List<String>): AccessibilityNodeInfo? {
        for (label in labels) {
            val matches = root.findAccessibilityNodeInfosByText(label)
            for (node in matches) {
                val clickable = findClickableAncestorOrSelf(node) ?: node
                if (clickable.isClickable) return clickable
            }
        }

        return findActionButtonRecursive(root, labels)
    }

    private fun findActionButtonRecursive(node: AccessibilityNodeInfo, labels: List<String>): AccessibilityNodeInfo? {
        val text = node.text?.toString()?.lowercase().orEmpty()
        val desc = node.contentDescription?.toString()?.lowercase().orEmpty()
        if (node.isClickable && labels.any { text.contains(it) || desc.contains(it) }) {
            return node
        }

        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val result = findActionButtonRecursive(child, labels)
            if (result != null) return result
            child.recycle()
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

    private fun findClickableAncestorOrSelf(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isClickable) return node
        val parent = node.parent ?: return null
        val result = findClickableAncestorOrSelf(parent)
        if (result == null) parent.recycle()
        return result
    }

    private fun looksLikeInboxScreen(root: AccessibilityNodeInfo): Boolean {
        val visible = mutableListOf<String>()
        collectVisibleStrings(root, visible)
        return visible.any {
            it.equals("Primary", ignoreCase = true) ||
                it.equals("Inbox", ignoreCase = true) ||
                it.equals("Social", ignoreCase = true) ||
                it.equals("Promotions", ignoreCase = true)
        }
    }
}
