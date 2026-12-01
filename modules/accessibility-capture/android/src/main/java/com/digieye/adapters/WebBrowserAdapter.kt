package com.digieye.adapters

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

class WebBrowserAdapter(private val context: Context) {

    companion object {
        private const val TAG = "WebBrowserAdapter"
        private const val CUSTOM_SEARCH_URL = "https://www.googleapis.com/customsearch/v1"
        private const val OPENAI_CHAT_URL = "https://api.openai.com/v1/chat/completions"
        private const val MAX_RESULTS = 5
        private const val PAGE_CHUNK_SIZE = 900

        private val UI_KEYWORDS = listOf(
            "back",
            "forward",
            "refresh",
            "reload",
            "new tab",
            "open tabs",
            "tabs",
            "address bar",
            "search or type web address",
            "share",
            "bookmark",
            "bookmarks",
            "history",
            "downloads",
            "menu",
            "more options",
            "close tab",
            "home",
            "open in app",
            "sign in",
            "accept all",
            "manage options",
            "cookie",
            "privacy",
            "terms",
            "ad",
            "ads",
            "sponsored"
        )
    }

    data class SearchResult(
        val title: String,
        val snippet: String,
        val url: String
    )

    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    private var cachedResults: List<SearchResult> = emptyList()
    private var cachedPageChunks: List<String> = emptyList()
    private var currentPageIndex: Int = 0
    private var currentPageTitle: String? = null

    suspend fun webSearch(query: String): String {
        val apiKey = getConfigValue("google_search_api_key", "GOOGLE_SEARCH_API_KEY")
            ?: return "Google Search API key is missing. Add GOOGLE_SEARCH_API_KEY to the app config first."
        val cx = getConfigValue("google_search_cx", "GOOGLE_SEARCH_CX")
            ?: return "Google Search CX is missing. Add GOOGLE_SEARCH_CX to the app config first."

        val url = CUSTOM_SEARCH_URL.toHttpUrlOrNull()?.newBuilder()
            ?.addQueryParameter("key", apiKey)
            ?.addQueryParameter("cx", cx)
            ?.addQueryParameter("q", query)
            ?.addQueryParameter("num", MAX_RESULTS.toString())
            ?.build()
            ?: return "I couldn't build the web search request."

        return withContext(Dispatchers.IO) {
            try {
                val request = Request.Builder().url(url).build()
                val response = client.newCall(request).execute()
                if (!response.isSuccessful) {
                    Log.e(TAG, "Custom Search API error: ${response.code}")
                    return@withContext "I couldn't search the web right now."
                }

                val body = response.body?.string().orEmpty()
                val json = JSONObject(body)
                val items = json.optJSONArray("items") ?: JSONArray()
                val results = mutableListOf<SearchResult>()

                for (i in 0 until minOf(items.length(), MAX_RESULTS)) {
                    val item = items.getJSONObject(i)
                    results.add(
                        SearchResult(
                            title = item.optString("title", "Untitled result"),
                            snippet = item.optString("snippet", ""),
                            url = item.optString("link", "")
                        )
                    )
                }

                cachedResults = results
                if (results.isEmpty()) {
                    return@withContext "I couldn't find any web results for '$query'."
                }

                val sb = StringBuilder("I found ${results.size} web results for '$query'. ")
                results.forEachIndexed { index, result ->
                    sb.append("${index + 1}: ${result.title}")
                    if (result.snippet.isNotBlank()) sb.append(" — ${result.snippet.take(120)}")
                    sb.append(". ")
                }
                sb.append("Say 'open result 1' to open one.")
                sb.toString()
            } catch (e: Exception) {
                Log.e(TAG, "Error searching the web", e)
                "I couldn't search the web right now."
            }
        }
    }

    fun openResult(index: Int): String {
        val result = cachedResults.getOrNull(index - 1)
            ?: return if (cachedResults.isEmpty()) {
                "No web results are cached. Search the web first."
            } else {
                "I couldn't find result $index. Say a number between 1 and ${cachedResults.size}."
            }

        return try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(result.url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            "Opened result $index: ${result.title}."
        } catch (e: Exception) {
            Log.e(TAG, "Error opening browser result", e)
            "I couldn't open that result in the browser."
        }
    }

    fun readPage(nodeTreeJson: String): String {
        val blocks = extractReadableBlocks(nodeTreeJson)
        if (blocks.isEmpty()) {
            cachedPageChunks = emptyList()
            currentPageIndex = 0
            currentPageTitle = null
            return "I couldn't find readable page text yet. The page might still be loading."
        }

        currentPageTitle = blocks.firstOrNull()
        cachedPageChunks = chunkBlocks(blocks)
        currentPageIndex = 0

        return formatCurrentPageChunk(isFirstPage = true)
    }

    fun readMore(): String {
        if (cachedPageChunks.isEmpty()) {
            return "No page content is loaded. Open a web page first, then ask me to read it."
        }

        if (currentPageIndex >= cachedPageChunks.size) {
            return "That's the end of the page."
        }

        return formatCurrentPageChunk(isFirstPage = false)
    }

    suspend fun summarizePage(nodeTreeJson: String, apiKey: String): String {
        val blocks = extractReadableBlocks(nodeTreeJson)
        if (blocks.isEmpty()) {
            return "I couldn't extract enough page text to summarize it."
        }

        val pageText = blocks.joinToString("\n\n").take(5000)
        val summary = summarizeWithAi(apiKey, pageText)
            ?: return "I couldn't summarize the page right now."

        return "Here's a summary of the page: $summary"
    }

    fun getCachedResults(): List<SearchResult> = cachedResults

    private fun formatCurrentPageChunk(isFirstPage: Boolean): String {
        val chunk = cachedPageChunks.getOrNull(currentPageIndex)
            ?: return "That's the end of the page."

        val sb = StringBuilder()
        if (isFirstPage) {
            currentPageTitle?.takeIf { it.isNotBlank() }?.let {
                sb.append("Page title: $it. ")
            }
            sb.append("Reading page. ")
        } else {
            sb.append("More from the page. ")
        }

        sb.append(chunk)
        currentPageIndex += 1

        if (currentPageIndex < cachedPageChunks.size) {
            sb.append(" Say 'read more' to continue.")
        } else {
            sb.append(" That's the end of the page.")
        }
        return sb.toString()
    }

    private fun extractReadableBlocks(nodeTreeJson: String): List<String> {
        return try {
            val root = JSONObject(nodeTreeJson)
            val rawBlocks = mutableListOf<String>()
            collectReadableText(root, rawBlocks)
            rawBlocks
                .map { normalizeBlock(it) }
                .filter { it.isNotBlank() }
                .filterNot { looksLikeUiLabel(it) }
                .distinct()
        } catch (e: Exception) {
            Log.e(TAG, "Error parsing browser page", e)
            emptyList()
        }
    }

    private fun collectReadableText(node: JSONObject, blocks: MutableList<String>) {
        val text = node.optString("text", "")
        val contentDesc = node.optString("contentDescription", "")

        addReadableCandidate(text, blocks)
        if (contentDesc != text) {
            addReadableCandidate(contentDesc, blocks)
        }

        val children = node.optJSONArray("children") ?: return
        for (i in 0 until children.length()) {
            collectReadableText(children.getJSONObject(i), blocks)
        }
    }

    private fun addReadableCandidate(value: String, blocks: MutableList<String>) {
        val cleaned = normalizeBlock(value)
        if (cleaned.isBlank()) return
        if (cleaned.length < 3) return
        if (looksLikeUiLabel(cleaned)) return
        if (looksLikeUrl(cleaned) && cleaned.length < 60) return
        blocks.add(cleaned)
    }

    private fun chunkBlocks(blocks: List<String>): List<String> {
        val chunks = mutableListOf<String>()
        var current = StringBuilder()

        for (block in blocks) {
            if (current.isNotEmpty() && current.length + block.length + 2 > PAGE_CHUNK_SIZE) {
                chunks.add(current.toString().trim())
                current = StringBuilder()
            }
            if (current.isNotEmpty()) current.append(" ")
            current.append(block)
        }

        if (current.isNotEmpty()) {
            chunks.add(current.toString().trim())
        }
        return chunks
    }

    private suspend fun summarizeWithAi(apiKey: String, pageText: String): String? {
        val messages = JSONArray().apply {
            put(JSONObject().apply {
                put("role", "system")
                put("content", "You are DigiEye, summarizing a web page for a blind user. Be concise, concrete, and keep it under 4 sentences.")
            })
            put(JSONObject().apply {
                put("role", "user")
                put("content", "Summarize this web page content:\n\n$pageText")
            })
        }

        val body = JSONObject().apply {
            put("model", "gpt-4o")
            put("messages", messages)
            put("max_tokens", 300)
        }

        val request = Request.Builder()
            .url(OPENAI_CHAT_URL)
            .addHeader("Authorization", "Bearer $apiKey")
            .addHeader("Content-Type", "application/json")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()

        return withContext(Dispatchers.IO) {
            val response = client.newCall(request).execute()
            if (!response.isSuccessful) {
                Log.e(TAG, "OpenAI summary API error: ${response.code}")
                return@withContext null
            }

            val responseBody = response.body?.string() ?: return@withContext null
            val json = JSONObject(responseBody)
            json.getJSONArray("choices")
                .getJSONObject(0)
                .getJSONObject("message")
                .getString("content")
        }
    }

    private fun getConfigValue(prefKey: String, metaKey: String): String? {
        val prefs = context.getSharedPreferences("digieye_config", Context.MODE_PRIVATE)
        val fromPrefs = prefs.getString(prefKey, null)
        if (!fromPrefs.isNullOrBlank()) return fromPrefs

        return try {
            val appInfo = context.packageManager.getApplicationInfo(
                context.packageName,
                PackageManager.GET_META_DATA
            )
            appInfo.metaData?.getString(metaKey)?.takeIf { it.isNotBlank() }
        } catch (e: Exception) {
            null
        }
    }

    private fun normalizeBlock(value: String): String {
        return value
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun looksLikeUiLabel(value: String): Boolean {
        val lower = value.lowercase()
        return UI_KEYWORDS.any { lower == it || lower.startsWith("$it ") || lower.contains(" $it ") } ||
            lower.startsWith("http://") ||
            lower.startsWith("https://") ||
            lower == "www"
    }

    private fun looksLikeUrl(value: String): Boolean {
        val lower = value.lowercase()
        return lower.startsWith("http://") ||
            lower.startsWith("https://") ||
            Regex("""[a-z0-9.-]+\.[a-z]{2,}(/[^\s]*)?""", RegexOption.IGNORE_CASE).matches(lower)
    }
}
