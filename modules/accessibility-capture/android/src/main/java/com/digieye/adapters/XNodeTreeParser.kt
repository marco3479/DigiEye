package com.digieye.adapters

import android.util.Log
import org.json.JSONObject

class XNodeTreeParser {

    companion object {
        private const val TAG = "XNodeTreeParser"

        // Known X/Twitter package identifiers
        val X_PACKAGES = setOf(
            "com.twitter.android",
            "com.twitter.android.lite"
        )
    }

    data class Tweet(
        val author: String,
        val handle: String,
        val text: String,
        val timestamp: String,
        val hasImage: Boolean,
        val metrics: TweetMetrics
    )

    data class TweetMetrics(
        val replies: String = "",
        val reposts: String = "",
        val likes: String = ""
    )

    fun parseTweets(nodeTreeJson: String): List<Tweet> {
        return try {
            val root = JSONObject(nodeTreeJson)
            val tweets = mutableListOf<Tweet>()
            extractTweets(root, tweets)
            Log.i(TAG, "Parsed ${tweets.size} tweets from node tree")
            tweets
        } catch (e: Exception) {
            Log.e(TAG, "Error parsing tweets", e)
            emptyList()
        }
    }

    private fun extractTweets(node: JSONObject, tweets: MutableList<Tweet>) {
        // X/Twitter uses ViewGroups with specific patterns for tweet cells.
        // A tweet cell typically contains:
        // - Author name (bold text)
        // - Handle (@username)
        // - Tweet text content
        // - Timestamp
        // - Action buttons (reply, repost, like counts)
        //
        // We look for content descriptions that follow X's accessibility patterns,
        // or reconstruct from text nodes within tweet containers.

        val contentDesc = node.optString("contentDescription", "")
        val text = node.optString("text", "")
        val className = node.optString("className", "")
        val viewId = node.optString("viewId", "")

        // X uses content descriptions on tweet containers that follow this pattern:
        // "AuthorName, @handle, tweet text, timestamp, N replies, N reposts, N likes"
        if (contentDesc.isNotEmpty() && contentDesc.contains("@") && contentDesc.contains(",")) {
            val tweet = parseTweetFromContentDescription(contentDesc)
            if (tweet != null) {
                tweets.add(tweet)
            }
        }

        // Recurse into children
        val children = node.optJSONArray("children")
        if (children != null) {
            for (i in 0 until children.length()) {
                extractTweets(children.getJSONObject(i), tweets)
            }
        }
    }

    private fun parseTweetFromContentDescription(desc: String): Tweet? {
        // X's content description format varies but commonly:
        // "Name @handle · time\nTweet text\nReplies N, Reposts N, Likes N"
        // or comma-separated: "Name, @handle, text, time ago, N replies, N reposts, N likes"
        try {
            val parts = desc.split(",").map { it.trim() }
            if (parts.size < 3) return null

            // Find the handle (@...)
            val handleIndex = parts.indexOfFirst { it.startsWith("@") }
            if (handleIndex < 0) return null

            val author = parts.subList(0, handleIndex).joinToString(", ").trim()
            val handle = parts[handleIndex].trim()

            // The text is everything between handle and the timestamp/metrics
            // Metrics typically end with "replies", "reposts", "likes", "reply", "repost", "like"
            val metricsKeywords = listOf("reply", "replies", "repost", "reposts", "retweet", "retweets", "like", "likes", "view", "views")
            var metricsStartIndex = parts.size
            for (i in parts.indices.reversed()) {
                val lower = parts[i].lowercase()
                if (metricsKeywords.any { lower.contains(it) }) {
                    metricsStartIndex = i
                } else {
                    break
                }
            }

            // Timestamp is typically right before metrics (e.g., "2h", "Mar 15")
            val timestampIndex = if (metricsStartIndex > handleIndex + 2) metricsStartIndex - 1 else -1
            val timestamp = if (timestampIndex > handleIndex) parts[timestampIndex].trim() else ""

            val textEndIndex = if (timestampIndex > handleIndex) timestampIndex else metricsStartIndex
            val tweetText = parts.subList(handleIndex + 1, textEndIndex).joinToString(", ").trim()

            // Parse metrics
            val metricsText = if (metricsStartIndex < parts.size) {
                parts.subList(metricsStartIndex, parts.size).joinToString(", ")
            } else ""

            val metrics = parseMetrics(metricsText)

            if (tweetText.isEmpty() && author.isEmpty()) return null

            return Tweet(
                author = author,
                handle = handle,
                text = tweetText,
                timestamp = timestamp,
                hasImage = desc.lowercase().let { it.contains("image") || it.contains("photo") || it.contains("gif") },
                metrics = metrics
            )
        } catch (e: Exception) {
            Log.w(TAG, "Failed to parse tweet from: ${desc.take(100)}", e)
            return null
        }
    }

    private fun parseMetrics(metricsText: String): TweetMetrics {
        val replies = extractMetric(metricsText, listOf("reply", "replies"))
        val reposts = extractMetric(metricsText, listOf("repost", "reposts", "retweet", "retweets"))
        val likes = extractMetric(metricsText, listOf("like", "likes"))
        return TweetMetrics(replies = replies, reposts = reposts, likes = likes)
    }

    private fun extractMetric(text: String, keywords: List<String>): String {
        val lower = text.lowercase()
        for (keyword in keywords) {
            val idx = lower.indexOf(keyword)
            if (idx >= 0) {
                // Look for a number before the keyword
                val before = text.substring(0, idx).trim().trimEnd(',').trim()
                val number = before.split(",", " ").lastOrNull()?.trim()
                if (number != null && (number.all { it.isDigit() } || number.matches(Regex("[\\d.]+[KkMm]?")))) {
                    return number
                }
            }
        }
        return ""
    }

    fun isXApp(nodeTreeJson: String): Boolean {
        // Check if the root node's package matches X/Twitter
        return try {
            val root = JSONObject(nodeTreeJson)
            val viewId = root.optString("viewId", "")
            X_PACKAGES.any { viewId.startsWith(it) } ||
                nodeTreeJson.contains("com.twitter.android")
        } catch (e: Exception) {
            false
        }
    }
}
