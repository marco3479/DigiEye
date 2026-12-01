package com.digieye.adapters

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.MediaType.Companion.toMediaType
import org.json.JSONArray
import org.json.JSONObject

class XAdapter {

    companion object {
        private const val TAG = "XAdapter"
        private const val OPENAI_CHAT_URL = "https://api.openai.com/v1/chat/completions"
        private const val X_LAUNCH_DELAY_MS = 3000L
        private const val X_RETRY_DELAY_MS = 1000L
        private const val X_MAX_RETRIES = 3
    }

    private val parser = XNodeTreeParser()
    private val client = OkHttpClient.Builder()
        .connectTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
        .build()

    // State
    private var currentTweets: List<XNodeTreeParser.Tweet> = emptyList()
    private var currentIndex: Int = 0
    private var pendingReplyText: String? = null

    // References for launching X and re-capturing
    var accessibilityService: AccessibilityService? = null
    var context: Context? = null
    var nodeTreeProvider: (() -> String)? = null

    private fun launchXApp(): Boolean {
        val ctx = context ?: return false
        val intent = ctx.packageManager.getLaunchIntentForPackage("com.twitter.android")
            ?: ctx.packageManager.getLaunchIntentForPackage("com.twitter.android.lite")
            ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ctx.startActivity(intent)
        return true
    }

    private suspend fun ensureOnX(nodeTreeJson: String): String {
        if (parser.isXApp(nodeTreeJson)) return nodeTreeJson

        Log.i(TAG, "Not on X, launching app...")
        if (!launchXApp()) {
            throw IllegalStateException("X app is not installed")
        }

        delay(X_LAUNCH_DELAY_MS)

        // Retry capturing until X is visible
        repeat(X_MAX_RETRIES) { attempt ->
            val freshTree = nodeTreeProvider?.invoke() ?: return nodeTreeJson
            if (parser.isXApp(freshTree)) {
                Log.i(TAG, "X is now visible (attempt ${attempt + 1})")
                return freshTree
            }
            delay(X_RETRY_DELAY_MS)
        }

        // Return whatever we have — parsing will handle empty results
        return nodeTreeProvider?.invoke() ?: nodeTreeJson
    }

    suspend fun readTimeline(nodeTreeJson: String): String {
        val tree = try { ensureOnX(nodeTreeJson) } catch (e: Exception) {
            return "X doesn't seem to be installed on this phone."
        }
        val tweets = parser.parseTweets(tree)
        currentTweets = tweets
        currentIndex = 0

        if (tweets.isEmpty()) {
            return "I opened X but couldn't find any posts yet. It might still be loading. Try again in a moment."
        }

        val sb = StringBuilder("I see ${tweets.size} posts. ")
        tweets.take(3).forEachIndexed { index, tweet ->
            sb.append("${index + 1}: ${tweet.author} says, ${tweet.text.take(100)}. ")
        }
        if (tweets.size > 3) {
            sb.append("Say a number to hear more, or 'next' to keep going.")
        }
        return sb.toString()
    }

    suspend fun checkMentions(nodeTreeJson: String, apiKey: String): String {
        val tree = try { ensureOnX(nodeTreeJson) } catch (e: Exception) {
            return "X doesn't seem to be installed on this phone."
        }
        val tweets = parser.parseTweets(tree)
        currentTweets = tweets
        currentIndex = 0

        if (tweets.isEmpty()) {
            return "I opened X but couldn't find any mentions yet. It might still be loading. Try again in a moment."
        }

        val sb = StringBuilder("You have ${tweets.size} mentions visible. ")
        tweets.take(3).forEachIndexed { index, tweet ->
            sb.append("${index + 1}: ${tweet.author} — ${tweet.text.take(80)}. ")
        }
        if (tweets.size > 3) {
            sb.append("There are more. Say a number to hear the full post.")
        }
        return sb.toString()
    }

    fun readPost(index: Int?): String {
        if (currentTweets.isEmpty()) {
            return "No posts loaded. Say 'read my timeline' or 'check my mentions' first."
        }

        val idx = if (index != null) {
            (index - 1).coerceIn(0, currentTweets.size - 1)
        } else {
            currentIndex
        }
        currentIndex = idx

        val tweet = currentTweets[idx]
        val sb = StringBuilder()
        sb.append("Post ${idx + 1} of ${currentTweets.size}. ")
        sb.append("${tweet.author}, ${tweet.handle}. ")
        sb.append(tweet.text)
        sb.append(". ")

        if (tweet.timestamp.isNotEmpty()) {
            sb.append("Posted ${tweet.timestamp}. ")
        }

        if (tweet.hasImage) {
            sb.append("This post has an image. ")
        }

        val metrics = tweet.metrics
        val metricsParts = mutableListOf<String>()
        if (metrics.replies.isNotEmpty()) metricsParts.add("${metrics.replies} replies")
        if (metrics.reposts.isNotEmpty()) metricsParts.add("${metrics.reposts} reposts")
        if (metrics.likes.isNotEmpty()) metricsParts.add("${metrics.likes} likes")
        if (metricsParts.isNotEmpty()) {
            sb.append(metricsParts.joinToString(", "))
            sb.append(". ")
        }

        sb.append("You can reply, or say 'next' for the next post.")
        return sb.toString()
    }

    fun draftReply(text: String): String {
        if (currentTweets.isEmpty()) {
            return "No post selected to reply to. Read a post first."
        }

        pendingReplyText = text
        val tweet = currentTweets[currentIndex]
        return "Your reply to ${tweet.author} says: '$text'. Say 'post it' to send, or 'cancel' to discard."
    }

    suspend fun confirmPost(apiKey: String): String {
        val replyText = pendingReplyText
            ?: return "No draft to post. Draft a reply first."

        if (currentTweets.isEmpty()) {
            pendingReplyText = null
            return "I lost track of which post to reply to. Start over."
        }

        // Try to post via accessibility actions
        val service = accessibilityService
        if (service != null) {
            val posted = postViaAccessibility(service, replyText)
            pendingReplyText = null
            return if (posted) {
                "I sent your reply."
            } else {
                "I couldn't post the reply automatically. You may need to post it manually."
            }
        }

        pendingReplyText = null
        return "I can't post right now — the accessibility service isn't available."
    }

    suspend fun search(query: String, nodeTreeJson: String): String {
        val tree = try { ensureOnX(nodeTreeJson) } catch (e: Exception) {
            return "X doesn't seem to be installed on this phone."
        }
        val tweets = parser.parseTweets(tree)
        currentTweets = tweets
        currentIndex = 0

        if (tweets.isEmpty()) {
            return "I opened X but couldn't find posts matching '$query'. Try asking me to read the timeline instead."
        }

        val sb = StringBuilder("I found ${tweets.size} posts that might match '$query'. ")
        tweets.take(3).forEachIndexed { index, tweet ->
            sb.append("${index + 1}: ${tweet.author} — ${tweet.text.take(80)}. ")
        }
        return sb.toString()
    }

    private suspend fun postViaAccessibility(service: AccessibilityService, text: String): Boolean {
        return withContext(Dispatchers.Main) {
            try {
                val root = service.rootInActiveWindow ?: return@withContext false

                // Find the reply/compose text field
                val editField = findEditableField(root)
                if (editField != null) {
                    // Set the text
                    val args = Bundle().apply {
                        putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
                    }
                    editField.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)

                    // Wait for text to be set
                    delay(500)

                    // Find and tap the post/reply button
                    val postButton = findPostButton(root)
                    if (postButton != null) {
                        postButton.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                        root.recycle()
                        return@withContext true
                    }
                }

                root.recycle()
                false
            } catch (e: Exception) {
                Log.e(TAG, "Error posting via accessibility", e)
                false
            }
        }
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

    private fun findPostButton(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val text = node.text?.toString()?.lowercase() ?: ""
        val desc = node.contentDescription?.toString()?.lowercase() ?: ""

        if (node.isClickable && (
                text == "post" || text == "reply" || text == "tweet" ||
                desc.contains("post") || desc.contains("reply") || desc.contains("tweet")
            )) {
            return node
        }

        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val result = findPostButton(child)
            if (result != null) return result
            child.recycle()
        }
        return null
    }

    fun getCurrentTweets(): List<XNodeTreeParser.Tweet> = currentTweets
    fun hasPendingDraft(): Boolean = pendingReplyText != null
    fun getPendingDraft(): String? = pendingReplyText
    fun clearDraft() { pendingReplyText = null }
}
