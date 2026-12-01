package com.digieye.accessibility

import android.content.Context
import android.content.Intent
import android.provider.Settings
import org.json.JSONObject

/** Discover public Settings pages implemented by this handset, including OEM differences. */
internal class SettingsPages(private val context: Context) {
    private val manager = context.packageManager
    private val settingsPackage by lazy { Intent(Settings.ACTION_SETTINGS).resolveActivity(manager)?.packageName }
    private val pages by lazy {
        val available = sortedMapOf("main" to Settings.ACTION_SETTINGS)
        for (field in Settings::class.java.fields) {
            if (!field.name.startsWith("ACTION_") || !field.name.endsWith("_SETTINGS") || field.type != String::class.java) continue
            val action = field.get(null) as? String ?: continue
            if (!action.startsWith("android.settings.")) continue
            val intent = Intent(action).setPackage(settingsPackage)
            if (intent.resolveActivity(manager) != null) {
                available[field.name.removePrefix("ACTION_").removeSuffix("_SETTINGS").lowercase()] = action
            }
        }
        available
    }
    fun run(args: JSONObject): String {
        if (args.getString("action") == "list") {
            val terms = args.optString("query").lowercase().split(Regex("[^a-z0-9]+")).filter { it.isNotBlank() }
            val matches = pages.keys.filter { name -> terms.isEmpty() || terms.any { name.contains(it) } }
            return "Available Settings pages: " + matches.joinToString(", ").ifEmpty { "No matching shortcut. Open main and use Settings search." }
        }
        require(args.getString("action") == "open")
        val key = args.optString("page","main")
        val action = pages[key] ?: return "Unknown page. List available pages or open main and use Settings search."
        try {
            context.startActivity(Intent(action).setPackage(settingsPackage).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (error: RuntimeException) {
            if (key == "main") throw error
            context.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return "Opened the main Settings page instead. Read it and use Settings search."
        }
        return "Opened Settings page $key. Read the screen to find the current device value."
    }
}
