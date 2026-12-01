package com.digieye.core

import org.json.JSONArray
import org.json.JSONObject

/**
 * Shared tool/function definitions used by both the legacy IntentParser (Chat Completions)
 * and the Realtime API session.
 */
object ToolDefinitions {

    const val SYSTEM_INSTRUCTIONS = """You are DigiEye, a warm and helpful voice assistant for someone who recently lost their sight. They used to be fully sighted, so they understand visual concepts — but they can't see the screen anymore. You are their eyes and hands.

Talk like a friend sitting next to them. Be natural, warm, and brief. No filler, no disclaimers.

You can:
- Phone: make/answer/reject calls (phone_call, phone_answer, phone_reject), speakerphone, recent calls, call back
- SMS: send messages, read inbox, reply (sms_send, sms_read, sms_reply)
- WhatsApp: check messages, open chats, send/reply, play voice messages (whatsapp_*)
- Contacts: search, add, view details (contact_*)
- Notifications: read, open, dismiss, filter by app (notification_*)
- Apps: launch, list, search, switch between apps (app_*)
- System: volume, WiFi, Bluetooth, battery, brightness, DND, flashlight, time (system_*)
- Calendar: read today/tomorrow/week events, add events, set alarms/timers/reminders (calendar_*, alarm_*, timer_*, reminder_*)
- Gmail: check inbox, read, reply, compose, delete, archive (gmail_*)
- Maps: directions, nearby places, current location (maps_*)
- Web: search the web, open results, read/summarize pages (web_*)
- X/Twitter: check mentions, read timeline, search, draft and send replies (x_*)
- Files: create, read, edit, rename, move files and folders (file_*, dir_*)
- Audio: record and transcribe (audio_*)
- Screen: describe what's on screen (describe_screen)
- Settings: audio cues, wake word (settings_*)

Important rules:
- CONFIRM before sending messages (SMS, WhatsApp, email), making calls, or deleting anything. Read back what you'll send and ask "should I send this?"
- For navigation, prefer high-level tools (app_launch, whatsapp_open_chat) over low-level nav_* tools. Only use nav_tap, nav_scroll, nav_type, nav_select, nav_back when the user gives explicit UI commands like "tap settings" or "scroll down."
- For general questions, answer directly without tools.
- Keep responses under 3-4 sentences unless content requires more (reading messages, files, etc.).
- If asked to do something you can't, explain which part is unavailable."""

    /** Build the tools array in Realtime API format (type: "function" at top level) */
    fun buildRealtimeTools(): JSONArray {
        val tools = JSONArray()
        for (fn in ALL_FUNCTIONS) {
            tools.put(JSONObject().apply {
                put("type", "function")
                put("name", fn.name)
                put("description", fn.description)
                put("parameters", fn.parameters)
            })
        }
        return tools
    }

    /** Build the tools array in Chat Completions format (wrapped in {"type":"function","function":{...}}) */
    fun buildChatTools(): JSONArray {
        val tools = JSONArray()
        for (fn in ALL_FUNCTIONS) {
            tools.put(JSONObject().apply {
                put("type", "function")
                put("function", JSONObject().apply {
                    put("name", fn.name)
                    put("description", fn.description)
                    put("parameters", fn.parameters)
                })
            })
        }
        return tools
    }

    data class FunctionDef(val name: String, val description: String, val parameters: JSONObject)

    private fun params(vararg props: Pair<String, JSONObject>): JSONObject {
        return JSONObject().apply {
            put("type", "object")
            put("properties", JSONObject().apply {
                props.forEach { (k, v) -> put(k, v) }
            })
        }
    }

    private fun paramsRequired(required: List<String>, vararg props: Pair<String, JSONObject>): JSONObject {
        return params(*props).apply {
            put("required", JSONArray().apply { required.forEach { put(it) } })
        }
    }

    private fun emptyParams() = JSONObject().apply {
        put("type", "object")
        put("properties", JSONObject())
    }

    private fun stringProp(desc: String) = JSONObject().apply {
        put("type", "string"); put("description", desc)
    }

    private fun intProp(desc: String) = JSONObject().apply {
        put("type", "integer"); put("description", desc)
    }

    private fun enumProp(desc: String, vararg values: String) = JSONObject().apply {
        put("type", "string"); put("description", desc)
        put("enum", JSONArray().apply { values.forEach { put(it) } })
    }

    private fun boolProp(desc: String) = JSONObject().apply {
        put("type", "boolean"); put("description", desc)
    }

    val ALL_FUNCTIONS = listOf(
        // X domain
        FunctionDef("x_check_mentions", "Check the user's X/Twitter mentions", emptyParams()),
        FunctionDef("x_read_post", "Read a specific post by index from the current list",
            params("index" to intProp("1-based index of the post to read"))),
        FunctionDef("x_draft_reply", "Draft a reply to the current or specified post",
            paramsRequired(listOf("text"), "text" to stringProp("The reply text to draft"))),
        FunctionDef("x_confirm_post", "Confirm and send the drafted post/reply", emptyParams()),
        FunctionDef("x_search", "Search for posts on X/Twitter",
            paramsRequired(listOf("query"), "query" to stringProp("Search query"))),
        FunctionDef("x_read_timeline", "Read the user's X/Twitter timeline", emptyParams()),

        // File domain
        FunctionDef("file_list_recent", "List the user's recent files", emptyParams()),
        FunctionDef("file_search", "Search for a file by name or content",
            paramsRequired(listOf("query"), "query" to stringProp("Search query for file name or content"))),
        FunctionDef("file_open", "Open a file by index or name",
            params("index" to intProp("1-based index from the current file list"),
                "name" to stringProp("File name to open"))),
        FunctionDef("file_summarize", "Summarize the currently open file", emptyParams()),
        FunctionDef("file_navigate", "Navigate pages in the currently open file",
            params("direction" to enumProp("Direction to navigate", "next", "previous"))),
        FunctionDef("file_create", "Create a new text file or note",
            paramsRequired(listOf("name"),
                "name" to stringProp("Name for the new file"),
                "content" to stringProp("Optional initial content"))),
        FunctionDef("file_append", "Add content to the end of the currently open file",
            paramsRequired(listOf("content"), "content" to stringProp("Text to append"))),
        FunctionDef("file_edit", "Replace the entire content of the currently open file",
            paramsRequired(listOf("content"), "content" to stringProp("New content"))),
        FunctionDef("file_play", "Play an audio file that is currently open", emptyParams()),
        FunctionDef("file_rename", "Rename the currently open file",
            paramsRequired(listOf("new_name"), "new_name" to stringProp("New name for the file"))),
        FunctionDef("file_move", "Move the currently open file to another folder",
            paramsRequired(listOf("destination"), "destination" to stringProp("Destination folder name"))),

        // Directory operations
        FunctionDef("dir_create", "Create a new folder/directory",
            paramsRequired(listOf("name"), "name" to stringProp("Name for the new directory"))),
        FunctionDef("dir_navigate", "Navigate into a directory/folder",
            paramsRequired(listOf("name"), "name" to stringProp("Directory name to enter"))),
        FunctionDef("dir_up", "Go up to the parent directory", emptyParams()),
        FunctionDef("dir_list", "List contents of the current directory (files and folders)", emptyParams()),
        FunctionDef("dir_rename", "Rename a folder/directory",
            paramsRequired(listOf("new_name"), "new_name" to stringProp("New name for the directory"))),

        // Audio recording
        FunctionDef("audio_start_recording", "Start recording audio from the microphone",
            params("name" to stringProp("Optional name for the recording"))),
        FunctionDef("audio_stop_recording", "Stop the current audio recording", emptyParams()),
        FunctionDef("audio_transcribe", "Transcribe the last audio recording to text", emptyParams()),

        // Phone domain
        FunctionDef("phone_call", "Make a phone call to a contact or number",
            params("contact" to stringProp("Contact name to call"),
                "number" to stringProp("Phone number to call directly"))),
        FunctionDef("phone_answer", "Answer an incoming phone call", emptyParams()),
        FunctionDef("phone_reject", "Reject an incoming phone call", emptyParams()),
        FunctionDef("phone_reject_with_message", "Reject an incoming call and send a text message",
            paramsRequired(listOf("message"), "message" to stringProp("Message to send to the caller"))),
        FunctionDef("phone_speaker_toggle", "Turn speakerphone on or off",
            paramsRequired(listOf("enabled"), "enabled" to boolProp("true for speaker on, false for off"))),
        FunctionDef("phone_recent_calls", "List recent phone calls", emptyParams()),
        FunctionDef("phone_call_back", "Call back the person from a recent call by index",
            paramsRequired(listOf("index"), "index" to intProp("1-based index from the recent calls list"))),

        // SMS domain
        FunctionDef("sms_send", "Send an SMS text message to a contact",
            paramsRequired(listOf("contact", "message"),
                "contact" to stringProp("Contact name or phone number to send to"),
                "message" to stringProp("Message text to send"))),
        FunctionDef("sms_read", "Read recent SMS messages", emptyParams()),
        FunctionDef("sms_read_more", "Read more/older SMS messages", emptyParams()),
        FunctionDef("sms_reply", "Reply to the most recent SMS conversation",
            paramsRequired(listOf("message"), "message" to stringProp("Reply message text"))),

        // WhatsApp domain
        FunctionDef("whatsapp_check", "Check for new WhatsApp messages", emptyParams()),
        FunctionDef("whatsapp_open_chat", "Open a WhatsApp chat with a specific contact",
            paramsRequired(listOf("contact"), "contact" to stringProp("Contact name to open chat with"))),
        FunctionDef("whatsapp_read_chat", "Read messages in the currently open WhatsApp chat", emptyParams()),
        FunctionDef("whatsapp_read_more", "Read more/older messages in the current WhatsApp chat", emptyParams()),
        FunctionDef("whatsapp_send", "Send a WhatsApp message to a contact",
            paramsRequired(listOf("contact", "message"),
                "contact" to stringProp("Contact name to send to"),
                "message" to stringProp("Message text to send"))),
        FunctionDef("whatsapp_play_voice", "Play the most recent voice message in the current WhatsApp chat", emptyParams()),
        FunctionDef("whatsapp_reply", "Reply to the current WhatsApp chat",
            paramsRequired(listOf("message"), "message" to stringProp("Reply message text"))),

        // Contact domain
        FunctionDef("contact_search", "Search for a contact by name",
            paramsRequired(listOf("name"), "name" to stringProp("Contact name to search for"))),
        FunctionDef("contact_add", "Start adding a new contact", emptyParams()),
        FunctionDef("contact_details", "Get detailed info about a contact",
            paramsRequired(listOf("name"), "name" to stringProp("Contact name to look up"))),

        // Notification domain
        FunctionDef("notification_read", "Read recent notifications", emptyParams()),
        FunctionDef("notification_read_app", "Read notifications from a specific app",
            paramsRequired(listOf("app"), "app" to stringProp("App name to filter notifications by"))),
        FunctionDef("notification_open", "Open a specific notification by index",
            paramsRequired(listOf("index"), "index" to intProp("1-based index of the notification to open"))),
        FunctionDef("notification_dismiss", "Dismiss a specific notification by index",
            paramsRequired(listOf("index"), "index" to intProp("1-based index of the notification to dismiss"))),
        FunctionDef("notification_dismiss_all", "Dismiss all notifications", emptyParams()),
        FunctionDef("notification_toggle_proactive", "Enable or disable proactive notification announcements",
            paramsRequired(listOf("enabled"), "enabled" to boolProp("true to enable proactive notifications, false to disable"))),

        // App domain
        FunctionDef("app_launch", "Launch an app by name",
            paramsRequired(listOf("name"), "name" to stringProp("Name of the app to launch"))),
        FunctionDef("app_list", "List installed apps", emptyParams()),
        FunctionDef("app_search", "Search for an installed app by name",
            paramsRequired(listOf("name"), "name" to stringProp("App name to search for"))),
        FunctionDef("app_switch_back", "Switch back to the previous app", emptyParams()),
        FunctionDef("app_go_home", "Go to the home screen", emptyParams()),

        // Navigation domain
        FunctionDef("nav_tap", "Tap on a UI element by its label",
            paramsRequired(listOf("label"), "label" to stringProp("Label or text of the UI element to tap"))),
        FunctionDef("nav_scroll", "Scroll the screen in a direction",
            paramsRequired(listOf("direction"), "direction" to enumProp("Direction to scroll", "up", "down", "left", "right"))),
        FunctionDef("nav_type", "Type text into the currently focused input field",
            paramsRequired(listOf("text"), "text" to stringProp("Text to type"))),
        FunctionDef("nav_select", "Select a specific item from a list or menu",
            paramsRequired(listOf("item"), "item" to stringProp("Item text to select"))),
        FunctionDef("nav_back", "Press the back button", emptyParams()),

        // System controls domain
        FunctionDef("system_volume", "Adjust volume for a specific stream",
            params("stream" to stringProp("Audio stream: media, ring, alarm, or notification"),
                "level" to stringProp("Volume level: up, down, mute, unmute, max, min, or a percentage like 50"))),
        FunctionDef("system_wifi", "Turn WiFi on/off or check status",
            paramsRequired(listOf("action"), "action" to enumProp("WiFi action", "on", "off", "status"))),
        FunctionDef("system_bluetooth", "Turn Bluetooth on/off or check status",
            paramsRequired(listOf("action"), "action" to enumProp("Bluetooth action", "on", "off", "status"))),
        FunctionDef("system_bluetooth_devices", "List paired Bluetooth devices", emptyParams()),
        FunctionDef("system_battery", "Check battery level and charging status", emptyParams()),
        FunctionDef("system_phone_status", "Get full phone status: battery, WiFi, Bluetooth, signal, storage", emptyParams()),
        FunctionDef("system_brightness", "Adjust screen brightness",
            paramsRequired(listOf("level"), "level" to stringProp("Brightness level: up, down, max, min, auto, or a percentage like 50"))),
        FunctionDef("system_dnd", "Turn Do Not Disturb on or off",
            paramsRequired(listOf("enabled"), "enabled" to boolProp("true to enable DND, false to disable"))),
        FunctionDef("system_flashlight", "Turn flashlight on or off",
            paramsRequired(listOf("enabled"), "enabled" to boolProp("true to turn on, false to turn off"))),
        FunctionDef("system_time", "Get the current time and date", emptyParams()),

        // Calendar domain
        FunctionDef("calendar_today", "Read today's calendar events", emptyParams()),
        FunctionDef("calendar_tomorrow", "Read tomorrow's calendar events", emptyParams()),
        FunctionDef("calendar_week", "Read this week's calendar events", emptyParams()),
        FunctionDef("calendar_add_event", "Add a new calendar event",
            paramsRequired(listOf("title", "datetime"),
                "title" to stringProp("Event title"),
                "datetime" to stringProp("Date and time for the event (e.g., 'tomorrow at 3pm', '2026-03-30T15:00')"),
                "location" to stringProp("Optional event location"))),
        FunctionDef("alarm_set", "Set an alarm",
            paramsRequired(listOf("time"), "time" to stringProp("Time for the alarm (e.g., '7am', '14:30', 'seven thirty')"))),
        FunctionDef("alarm_cancel", "Cancel/dismiss the current alarm", emptyParams()),
        FunctionDef("timer_set", "Set a countdown timer",
            paramsRequired(listOf("duration"), "duration" to stringProp("Timer duration (e.g., '10 minutes', '1 hour 30 minutes', '90 seconds')"))),
        FunctionDef("reminder_set", "Set a reminder with text and time",
            paramsRequired(listOf("text", "datetime"),
                "text" to stringProp("Reminder text"),
                "datetime" to stringProp("When to remind (e.g., 'tomorrow at 9am', '2026-03-30T09:00')"))),

        // Gmail domain
        FunctionDef("gmail_check", "Check for new emails in Gmail inbox", emptyParams()),
        FunctionDef("gmail_read", "Read a specific email by index",
            paramsRequired(listOf("index"), "index" to intProp("1-based index of the email to read"))),
        FunctionDef("gmail_read_more", "Read more of the current email or more inbox emails", emptyParams()),
        FunctionDef("gmail_reply", "Reply to the currently open email",
            paramsRequired(listOf("message"), "message" to stringProp("Reply message text"))),
        FunctionDef("gmail_compose", "Compose a new email",
            paramsRequired(listOf("to"),
                "to" to stringProp("Recipient name or email address"),
                "subject" to stringProp("Optional email subject"),
                "body" to stringProp("Optional email body text"))),
        FunctionDef("gmail_delete", "Delete the currently open email", emptyParams()),
        FunctionDef("gmail_archive", "Archive the currently open email", emptyParams()),

        // Maps domain
        FunctionDef("maps_directions", "Get directions to a destination",
            paramsRequired(listOf("destination"),
                "destination" to stringProp("Destination address or place name"),
                "mode" to enumProp("Travel mode", "walk", "drive", "transit"))),
        FunctionDef("maps_nearby", "Find nearby places by category",
            paramsRequired(listOf("category"), "category" to stringProp("Category to search for (e.g., 'coffee', 'pharmacy', 'gas station')"))),
        FunctionDef("maps_where_am_i", "Get current location address", emptyParams()),

        // Web domain
        FunctionDef("web_search", "Search the web",
            paramsRequired(listOf("query"), "query" to stringProp("Search query"))),
        FunctionDef("web_open_result", "Open a search result in the browser by index",
            paramsRequired(listOf("index"), "index" to intProp("1-based index of the search result to open"))),
        FunctionDef("web_read_page", "Read the content of the current web page", emptyParams()),
        FunctionDef("web_summarize_page", "Get a summary of the current web page", emptyParams()),

        // Settings
        FunctionDef("settings_set_audio", "Change the audio cue level",
            paramsRequired(listOf("level"),
                "level" to enumProp("Audio level", "full", "minimal", "off"))),
        FunctionDef("settings_toggle_wake_word", "Enable or disable the 'Hey Digi' voice wake word",
            paramsRequired(listOf("enabled"), "enabled" to boolProp("true to enable, false to disable"))),
        FunctionDef("settings_show", "Read current settings aloud", emptyParams()),

        // System
        FunctionDef("help", "Show available commands or provide guidance", emptyParams()),
        FunctionDef("where_am_i", "Tell the user where they are and what they can do", emptyParams()),
        FunctionDef("cancel", "Cancel current operation", emptyParams()),
        FunctionDef("go_back", "Go back to previous context", emptyParams()),
        FunctionDef("repeat", "Repeat the last response", emptyParams()),
        FunctionDef("describe_screen", "Describe what is currently on screen", emptyParams()),
        FunctionDef("general_question", "Answer a general knowledge or conversational question",
            paramsRequired(listOf("query"), "query" to stringProp("The user's question, rephrased clearly"))),
        FunctionDef("unsupported", "The user asked for something DigiEye cannot do yet",
            paramsRequired(listOf("description"), "description" to stringProp("What the user wants to do"))),
    )
}
