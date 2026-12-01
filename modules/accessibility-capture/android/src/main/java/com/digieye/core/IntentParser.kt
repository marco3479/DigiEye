package com.digieye.core

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.MediaType.Companion.toMediaType
import org.json.JSONArray
import org.json.JSONObject

class IntentParser {

    companion object {
        private const val TAG = "IntentParser"
        private const val OPENAI_CHAT_URL = "https://api.openai.com/v1/chat/completions"

        private const val SYSTEM_PROMPT = """You are the intent parser for DigiEye, a voice assistant for blind users. Parse the user's spoken command into one of the available functions. Consider the conversation history for context resolution (e.g., "reply to that" refers to the most recent conversation).

Rules:
- Match the command to the most specific tool: phone_call for calls, sms_send for texts, whatsapp_send for WhatsApp messages, gmail_compose for emails, etc.
- For general knowledge questions or anything answerable with information, use "general_question".
- If no function covers what the user wants, use "unsupported".
- For file/folder operations, use the appropriate dir_* or file_* function.
- Prefer high-level tools over nav_* tools. Only use nav_tap, nav_scroll, nav_type, nav_select, nav_back when the user gives explicit UI commands (e.g., "tap the button", "scroll down").
- Only use "help" when the user explicitly asks for help.
- Prefer a specific function over general_question when the intent clearly matches."""

        private val FUNCTIONS = ToolDefinitions.buildChatTools()
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
        .build()

    suspend fun parse(
        apiKey: String,
        spokenText: String,
        conversationHistory: List<ConversationTurn>
    ): DigiEyeIntent {
        return try {
            val intent = callFunctionApi(apiKey, spokenText, conversationHistory)
            Log.i(TAG, "Parsed intent: $intent")
            intent
        } catch (e: Exception) {
            Log.e(TAG, "Intent parsing failed, falling back to help", e)
            DigiEyeIntent.Help
        }
    }

    private suspend fun callFunctionApi(
        apiKey: String,
        spokenText: String,
        history: List<ConversationTurn>
    ): DigiEyeIntent {
        val messages = JSONArray().apply {
            put(JSONObject().apply {
                put("role", "system")
                put("content", SYSTEM_PROMPT)
            })

            // Add conversation history for context
            for (turn in history) {
                put(JSONObject().apply {
                    put("role", "user")
                    put("content", turn.userText)
                })
                put(JSONObject().apply {
                    put("role", "assistant")
                    put("content", turn.response)
                })
            }

            put(JSONObject().apply {
                put("role", "user")
                put("content", spokenText)
            })
        }

        val body = JSONObject().apply {
            put("model", "gpt-4o")
            put("messages", messages)
            put("tools", FUNCTIONS)
            put("tool_choice", "required")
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
                Log.e(TAG, "OpenAI API error: ${response.code} ${response.body?.string()}")
                return@withContext DigiEyeIntent.Help
            }

            val responseBody = response.body?.string() ?: return@withContext DigiEyeIntent.Help
            val json = JSONObject(responseBody)

            val choice = json.getJSONArray("choices").getJSONObject(0)
            val message = choice.getJSONObject("message")

            val toolCalls = message.optJSONArray("tool_calls")
            if (toolCalls == null || toolCalls.length() == 0) {
                return@withContext DigiEyeIntent.Help
            }

            val toolCall = toolCalls.getJSONObject(0)
            val function = toolCall.getJSONObject("function")
            val name = function.getString("name")
            val args = try {
                JSONObject(function.getString("arguments"))
            } catch (e: Exception) {
                JSONObject()
            }

            mapToIntent(name, args)
        }
    }

    private fun mapToIntent(functionName: String, args: JSONObject): DigiEyeIntent {
        return when (functionName) {
            "x_check_mentions" -> DigiEyeIntent.XCheckMentions()
            "x_read_post" -> DigiEyeIntent.XReadPost(index = args.optInt("index", 0).takeIf { it > 0 })
            "x_draft_reply" -> DigiEyeIntent.XDraftReply(text = args.optString("text", ""))
            "x_confirm_post" -> DigiEyeIntent.XConfirmPost
            "x_search" -> DigiEyeIntent.XSearch(query = args.optString("query", ""))
            "x_read_timeline" -> DigiEyeIntent.XReadTimeline
            "file_list_recent" -> DigiEyeIntent.FileListRecent
            "file_search" -> DigiEyeIntent.FileSearch(query = args.optString("query", ""))
            "file_open" -> DigiEyeIntent.FileOpen(
                index = args.optInt("index", 0).takeIf { it > 0 },
                name = args.optString("name", "").takeIf { it.isNotEmpty() }
            )
            "file_summarize" -> DigiEyeIntent.FileSummarize
            "file_navigate" -> DigiEyeIntent.FileNavigate(
                direction = if (args.optString("direction") == "previous")
                    DigiEyeIntent.Direction.PREVIOUS else DigiEyeIntent.Direction.NEXT
            )
            "file_create" -> DigiEyeIntent.FileCreate(
                name = args.optString("name", "untitled"),
                content = args.optString("content", "")
            )
            "file_append" -> DigiEyeIntent.FileAppend(
                content = args.optString("content", "")
            )
            "file_edit" -> DigiEyeIntent.FileEdit(
                content = args.optString("content", "")
            )
            "file_play" -> DigiEyeIntent.FilePlay
            "file_rename" -> DigiEyeIntent.FileRename(
                newName = args.optString("new_name", "")
            )
            "file_move" -> DigiEyeIntent.FileMove(
                destination = args.optString("destination", "")
            )
            "dir_rename" -> DigiEyeIntent.DirectoryRename(
                newName = args.optString("new_name", "")
            )
            "dir_create" -> DigiEyeIntent.DirectoryCreate(
                name = args.optString("name", "new folder")
            )
            "dir_navigate" -> DigiEyeIntent.DirectoryNavigate(
                name = args.optString("name", "")
            )
            "dir_up" -> DigiEyeIntent.DirectoryUp
            "dir_list" -> DigiEyeIntent.DirectoryList
            "audio_start_recording" -> DigiEyeIntent.AudioStartRecording(
                name = args.optString("name", "").takeIf { it.isNotEmpty() }
            )
            "audio_stop_recording" -> DigiEyeIntent.AudioStopRecording
            "audio_transcribe" -> DigiEyeIntent.AudioTranscribe
            "settings_set_audio" -> DigiEyeIntent.SettingsSetAudioLevel(
                level = args.optString("level", "full")
            )
            "settings_toggle_wake_word" -> DigiEyeIntent.SettingsToggleWakeWord(
                enabled = args.optBoolean("enabled", true)
            )
            "settings_show" -> DigiEyeIntent.SettingsShow
            "where_am_i" -> DigiEyeIntent.WhereAmI
            "cancel" -> DigiEyeIntent.Cancel
            "go_back" -> DigiEyeIntent.GoBack
            "repeat" -> DigiEyeIntent.Repeat
            "describe_screen" -> DigiEyeIntent.DescribeScreen
            "general_question" -> DigiEyeIntent.GeneralQuestion(
                query = args.optString("query", "")
            )
            "unsupported" -> DigiEyeIntent.Unsupported(
                description = args.optString("description", "that")
            )
            else -> DigiEyeIntent.Help
        }
    }
}
