package com.digieye.adapters

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.util.Log

class AppLauncherAdapter(private val context: Context) {

    companion object {
        private const val TAG = "AppLauncherAdapter"

        // Common aliases: spoken name -> package name
        private val ALIASES = mapOf(
            "camera" to listOf("com.android.camera2", "com.android.camera", "com.google.android.GoogleCamera", "com.sec.android.app.camera"),
            "browser" to listOf("com.android.chrome", "org.mozilla.firefox", "com.opera.browser"),
            "chrome" to listOf("com.android.chrome"),
            "messages" to listOf("com.google.android.apps.messaging", "com.android.mms"),
            "phone" to listOf("com.google.android.dialer", "com.android.dialer", "com.samsung.android.dialer"),
            "dialer" to listOf("com.google.android.dialer", "com.android.dialer"),
            "settings" to listOf("com.android.settings"),
            "gallery" to listOf("com.google.android.apps.photos", "com.android.gallery3d", "com.sec.android.gallery3d"),
            "photos" to listOf("com.google.android.apps.photos"),
            "maps" to listOf("com.google.android.apps.maps"),
            "youtube" to listOf("com.google.android.youtube"),
            "facebook" to listOf("com.facebook.katana"), "messenger" to listOf("com.facebook.orca"),
            "instagram" to listOf("com.instagram.android"),
            "gmail" to listOf("com.google.android.gm"),
            "whatsapp" to listOf("com.whatsapp", "com.whatsapp.w4b"),
            "calendar" to listOf("com.google.android.calendar", "com.android.calendar"),
            "clock" to listOf("com.google.android.deskclock", "com.android.deskclock"),
            "calculator" to listOf("com.google.android.calculator", "com.android.calculator2"),
            "music" to listOf("com.spotify.music", "com.google.android.apps.youtube.music", "com.apple.android.music"),
            "spotify" to listOf("com.spotify.music"),
            "store" to listOf("com.android.vending"),
            "play store" to listOf("com.android.vending"),
            "x" to listOf("com.twitter.android", "com.twitter.android.lite"),
            "twitter" to listOf("com.twitter.android", "com.twitter.android.lite")
        )
    }

    // Cache of launchable apps
    private var appCache: List<AppInfo> = emptyList()
    private var cacheTimestamp: Long = 0
    private val CACHE_TTL_MS = 60_000L // 1 minute

    data class AppInfo(
        val label: String,
        val packageName: String
    )

    fun launchApp(name: String): String {
        // 1. Check aliases first
        val aliasKey = name.lowercase().trim()
        val aliasPackages = ALIASES[aliasKey]
        if (aliasPackages != null) {
            for (pkg in aliasPackages) {
                val intent = context.packageManager.getLaunchIntentForPackage(pkg)
                if (intent != null) {
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(intent)
                    val label = getAppLabel(pkg) ?: name
                    return "Opening $label."
                }
            }
        }

        // 2. Fuzzy match against installed apps
        val apps = getLaunchableApps()
        val matches = apps.filter { it.label.contains(name, ignoreCase = true) }

        return when {
            matches.isEmpty() -> {
                // Try package name match as last resort
                val intent = context.packageManager.getLaunchIntentForPackage(name)
                if (intent != null) {
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(intent)
                    val label = getAppLabel(name) ?: name
                    "Opening $label."
                } else {
                    "I couldn't find an app called '$name'. Say 'list apps' to see what's installed."
                }
            }
            matches.size == 1 -> {
                val app = matches[0]
                val intent = context.packageManager.getLaunchIntentForPackage(app.packageName)
                if (intent != null) {
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(intent)
                    "Opening ${app.label}."
                } else {
                    "I found ${app.label} but couldn't open it."
                }
            }
            else -> {
                // Multiple matches — try exact match first
                val exact = matches.find { it.label.equals(name, ignoreCase = true) }
                if (exact != null) {
                    val intent = context.packageManager.getLaunchIntentForPackage(exact.packageName)
                    if (intent != null) {
                        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        context.startActivity(intent)
                        return "Opening ${exact.label}."
                    }
                }
                // Disambiguation
                val list = matches.take(5).joinToString(", ") { it.label }
                "I found multiple apps matching '$name': $list. Which one?"
            }
        }
    }

    fun listApps(): String {
        val apps = getLaunchableApps()
        if (apps.isEmpty()) {
            return "I couldn't find any launchable apps."
        }

        val sorted = apps.sortedBy { it.label.lowercase() }
        val sb = StringBuilder("You have ${sorted.size} apps installed. ")
        sorted.forEachIndexed { index, app ->
            if (index < 30) {
                sb.append("${app.label}, ")
            }
        }
        if (sorted.size > 30) {
            sb.append("and ${sorted.size - 30} more. ")
        }
        sb.append("Say 'open' followed by an app name to launch it.")
        return sb.toString()
    }

    fun searchApp(name: String): String {
        // Check aliases
        val aliasKey = name.lowercase().trim()
        val aliasPackages = ALIASES[aliasKey]
        if (aliasPackages != null) {
            for (pkg in aliasPackages) {
                val intent = context.packageManager.getLaunchIntentForPackage(pkg)
                if (intent != null) {
                    val label = getAppLabel(pkg) ?: name
                    return "Yes, $label is installed."
                }
            }
        }

        val apps = getLaunchableApps()
        val matches = apps.filter { it.label.contains(name, ignoreCase = true) }

        return when {
            matches.isEmpty() -> "No, I couldn't find an app called '$name' on this phone."
            matches.size == 1 -> "Yes, ${matches[0].label} is installed."
            else -> {
                val list = matches.take(5).joinToString(", ") { it.label }
                "I found ${matches.size} apps matching '$name': $list."
            }
        }
    }

    fun switchBack(accessibilityService: AccessibilityService): String {
        val success = accessibilityService.performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS)
        return if (success) {
            "Showing recent apps. Tap one to switch to it."
        } else {
            "I couldn't open the recent apps screen."
        }
    }

    fun goHome(accessibilityService: AccessibilityService): String {
        val success = accessibilityService.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
        return if (success) {
            "Gone to the home screen."
        } else {
            "I couldn't go to the home screen."
        }
    }

    private fun getLaunchableApps(): List<AppInfo> {
        val now = System.currentTimeMillis()
        if (appCache.isNotEmpty() && now - cacheTimestamp < CACHE_TTL_MS) {
            return appCache
        }

        val intent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val resolveInfos: List<ResolveInfo> = context.packageManager.queryIntentActivities(intent, 0)

        appCache = resolveInfos.mapNotNull { ri ->
            val label = ri.loadLabel(context.packageManager)?.toString() ?: return@mapNotNull null
            val pkg = ri.activityInfo?.packageName ?: return@mapNotNull null
            AppInfo(label = label, packageName = pkg)
        }.distinctBy { it.packageName }

        cacheTimestamp = now
        return appCache
    }

    private fun getAppLabel(packageName: String): String? {
        return try {
            val appInfo = context.packageManager.getApplicationInfo(packageName, 0)
            context.packageManager.getApplicationLabel(appInfo)?.toString()
        } catch (e: PackageManager.NameNotFoundException) {
            null
        }
    }
}
