package com.digieye.adapters

import android.Manifest
import android.app.NotificationManager
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.Settings
import android.telephony.SignalStrength
import android.telephony.TelephonyManager
import android.util.Log
import com.digieye.core.PermissionHelper
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class SystemControlsAdapter(private val context: Context) {

    companion object {
        private const val TAG = "SystemControlsAdapter"
        private const val WRITE_SETTINGS_REQUEST_KEY = "system_write_settings"
        private const val CAMERA_REQUEST_KEY = "system_camera"
        private const val BLUETOOTH_REQUEST_KEY = "system_bluetooth"
    }

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private val permissionHelper = PermissionHelper(context)

    // --- Volume ---

    fun adjustVolume(stream: String?, level: String?): String {
        val audioStream = when (stream?.lowercase()) {
            "media", "music" -> AudioManager.STREAM_MUSIC
            "ring", "ringtone", "ringer" -> AudioManager.STREAM_RING
            "alarm" -> AudioManager.STREAM_ALARM
            "notification" -> AudioManager.STREAM_NOTIFICATION
            null -> AudioManager.STREAM_MUSIC // default to media
            else -> AudioManager.STREAM_MUSIC
        }

        val streamName = when (audioStream) {
            AudioManager.STREAM_MUSIC -> "Media"
            AudioManager.STREAM_RING -> "Ringtone"
            AudioManager.STREAM_ALARM -> "Alarm"
            AudioManager.STREAM_NOTIFICATION -> "Notification"
            else -> "Media"
        }

        val maxVolume = audioManager.getStreamMaxVolume(audioStream)
        val currentVolume = audioManager.getStreamVolume(audioStream)

        when (level?.lowercase()) {
            "up", "louder", "raise" -> {
                audioManager.adjustStreamVolume(audioStream, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
            }
            "down", "quieter", "lower" -> {
                audioManager.adjustStreamVolume(audioStream, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
            }
            "mute" -> {
                audioManager.adjustStreamVolume(audioStream, AudioManager.ADJUST_MUTE, AudioManager.FLAG_SHOW_UI)
                return "$streamName volume muted."
            }
            "unmute" -> {
                audioManager.adjustStreamVolume(audioStream, AudioManager.ADJUST_UNMUTE, AudioManager.FLAG_SHOW_UI)
            }
            "max", "maximum", "full" -> {
                audioManager.setStreamVolume(audioStream, maxVolume, AudioManager.FLAG_SHOW_UI)
            }
            "min", "minimum" -> {
                audioManager.setStreamVolume(audioStream, 0, AudioManager.FLAG_SHOW_UI)
                return "$streamName volume set to minimum."
            }
            null -> {
                // No level specified — just report current volume
                val percent = if (maxVolume > 0) (currentVolume * 100) / maxVolume else 0
                return "$streamName volume is at $percent%."
            }
            else -> {
                // Try to parse as percentage
                val percentStr = level.replace("%", "").trim()
                val percent = percentStr.toIntOrNull()
                if (percent != null && percent in 0..100) {
                    val targetVolume = (percent * maxVolume) / 100
                    audioManager.setStreamVolume(audioStream, targetVolume, AudioManager.FLAG_SHOW_UI)
                } else {
                    return "I didn't understand the volume level '$level'. Try up, down, mute, unmute, or a percentage like 50%."
                }
            }
        }

        // Read back new volume
        val newVolume = audioManager.getStreamVolume(audioStream)
        val newMax = audioManager.getStreamMaxVolume(audioStream)
        val newPercent = if (newMax > 0) (newVolume * 100) / newMax else 0
        return "$streamName volume is now $newPercent%."
    }

    // --- Brightness ---

    fun adjustBrightness(level: String): String {
        val permissionMessage = ensureWriteSettingsPermissionMessage()
        if (permissionMessage != null) return permissionMessage

        return try {
            when (level.lowercase()) {
                "up", "brighter", "raise" -> {
                    val current = Settings.System.getInt(
                        context.contentResolver,
                        Settings.System.SCREEN_BRIGHTNESS,
                        128
                    )
                    val newLevel = (current + 25).coerceAtMost(255)
                    disableAutoBrightness()
                    Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, newLevel)
                    val percent = (newLevel * 100) / 255
                    "Brightness increased to $percent%."
                }
                "down", "dimmer", "lower" -> {
                    val current = Settings.System.getInt(
                        context.contentResolver,
                        Settings.System.SCREEN_BRIGHTNESS,
                        128
                    )
                    val newLevel = (current - 25).coerceAtLeast(10)
                    disableAutoBrightness()
                    Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, newLevel)
                    val percent = (newLevel * 100) / 255
                    "Brightness decreased to $percent%."
                }
                "max", "maximum", "full" -> {
                    disableAutoBrightness()
                    Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 255)
                    "Brightness set to maximum."
                }
                "min", "minimum", "low" -> {
                    disableAutoBrightness()
                    Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 10)
                    "Brightness set to minimum."
                }
                "auto", "automatic" -> {
                    Settings.System.putInt(
                        context.contentResolver,
                        Settings.System.SCREEN_BRIGHTNESS_MODE,
                        Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
                    )
                    "Auto brightness enabled."
                }
                else -> {
                    // Try to parse as percentage
                    val percentStr = level.replace("%", "").trim()
                    val percent = percentStr.toIntOrNull()
                    if (percent != null && percent in 0..100) {
                        val brightnessValue = ((percent * 255) / 100).coerceAtLeast(10)
                        disableAutoBrightness()
                        Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, brightnessValue)
                        "Brightness set to $percent%."
                    } else {
                        "I didn't understand the brightness level '$level'. Try up, down, max, min, auto, or a percentage like 50%."
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error adjusting brightness", e)
            "I couldn't change the brightness: ${e.message}"
        }
    }

    private fun disableAutoBrightness() {
        try {
            Settings.System.putInt(
                context.contentResolver,
                Settings.System.SCREEN_BRIGHTNESS_MODE,
                Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
            )
        } catch (e: Exception) {
            Log.w(TAG, "Could not disable auto brightness", e)
        }
    }

    // --- Flashlight ---

    fun toggleFlashlight(on: Boolean): String {
        val permissionMessage = ensureCameraPermissionMessage()
        if (permissionMessage != null) return permissionMessage

        return try {
            val cameraId = findFlashlightCamera()
                ?: return "This device doesn't seem to have a flashlight."

            cameraManager.setTorchMode(cameraId, on)
            if (on) "Flashlight is on." else "Flashlight is off."
        } catch (e: Exception) {
            Log.e(TAG, "Error toggling flashlight", e)
            "I couldn't control the flashlight: ${e.message}"
        }
    }

    private fun findFlashlightCamera(): String? {
        return try {
            for (id in cameraManager.cameraIdList) {
                val characteristics = cameraManager.getCameraCharacteristics(id)
                val hasFlash = characteristics.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) ?: false
                if (hasFlash) return id
            }
            null
        } catch (e: Exception) {
            Log.e(TAG, "Error finding flashlight camera", e)
            null
        }
    }

    // --- WiFi ---

    fun toggleWifi(action: String): String {
        return try {
            val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager

            when (action.lowercase()) {
                "status", "check" -> {
                    if (!wifiManager.isWifiEnabled) {
                        return "WiFi is off."
                    }
                    val connectionInfo = wifiManager.connectionInfo
                    val ssid = connectionInfo.ssid?.replace("\"", "") ?: "unknown"
                    if (ssid == "<unknown ssid>" || ssid == "unknown") {
                        "WiFi is on but not connected to a network."
                    } else {
                        "WiFi is on, connected to $ssid."
                    }
                }
                "on", "enable" -> {
                    // Android 10+ requires Settings panel intent
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        val intent = Intent(Settings.Panel.ACTION_WIFI)
                        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        context.startActivity(intent)
                        "Opening WiFi settings. Please toggle WiFi on."
                    } else {
                        @Suppress("DEPRECATION")
                        wifiManager.isWifiEnabled = true
                        "WiFi turned on."
                    }
                }
                "off", "disable" -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        val intent = Intent(Settings.Panel.ACTION_WIFI)
                        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        context.startActivity(intent)
                        "Opening WiFi settings. Please toggle WiFi off."
                    } else {
                        @Suppress("DEPRECATION")
                        wifiManager.isWifiEnabled = false
                        "WiFi turned off."
                    }
                }
                else -> "I didn't understand '$action'. Try on, off, or status."
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error toggling wifi", e)
            "I couldn't control WiFi: ${e.message}"
        }
    }

    // --- Bluetooth ---

    fun toggleBluetooth(action: String): String {
        val permissionMessage = ensureBluetoothPermissionMessage()
        if (permissionMessage != null) return permissionMessage

        return try {
            val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            val bluetoothAdapter = bluetoothManager?.adapter
                ?: return "This device doesn't support Bluetooth."

            when (action.lowercase()) {
                "status", "check" -> {
                    if (bluetoothAdapter.isEnabled) "Bluetooth is on." else "Bluetooth is off."
                }
                "on", "enable" -> {
                    if (bluetoothAdapter.isEnabled) {
                        "Bluetooth is already on."
                    } else {
                        val intent = Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)
                        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        context.startActivity(intent)
                        "Requesting to turn Bluetooth on."
                    }
                }
                "off", "disable" -> {
                    if (!bluetoothAdapter.isEnabled) {
                        "Bluetooth is already off."
                    } else {
                        // Android 13+ requires Settings panel
                        val intent = Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
                        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        context.startActivity(intent)
                        "Opening Bluetooth settings. Please toggle Bluetooth off."
                    }
                }
                else -> "I didn't understand '$action'. Try on, off, or status."
            }
        } catch (e: SecurityException) {
            "I need Bluetooth permission to do that. Please grant Bluetooth permission in Settings."
        } catch (e: Exception) {
            Log.e(TAG, "Error toggling bluetooth", e)
            "I couldn't control Bluetooth: ${e.message}"
        }
    }

    fun listBluetoothDevices(): String {
        val permissionMessage = ensureBluetoothPermissionMessage()
        if (permissionMessage != null) return permissionMessage

        return try {
            val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            val bluetoothAdapter = bluetoothManager?.adapter
                ?: return "This device doesn't support Bluetooth."

            if (!bluetoothAdapter.isEnabled) {
                return "Bluetooth is off. Turn it on first."
            }

            @Suppress("MissingPermission")
            val pairedDevices: Set<BluetoothDevice> = bluetoothAdapter.bondedDevices

            if (pairedDevices.isEmpty()) {
                return "No paired Bluetooth devices."
            }

            val sb = StringBuilder("Paired Bluetooth devices:\n")
            pairedDevices.forEachIndexed { index, device ->
                @Suppress("MissingPermission")
                val name = device.name ?: "Unknown device"
                val type = when (device.type) {
                    BluetoothDevice.DEVICE_TYPE_CLASSIC -> "Classic"
                    BluetoothDevice.DEVICE_TYPE_LE -> "Low Energy"
                    BluetoothDevice.DEVICE_TYPE_DUAL -> "Dual"
                    else -> ""
                }
                sb.append("${index + 1}. $name")
                if (type.isNotEmpty()) sb.append(" ($type)")
                sb.append("\n")
            }
            sb.toString().trim()
        } catch (e: SecurityException) {
            "I need Bluetooth permission to list devices. Please grant Bluetooth permission in Settings."
        } catch (e: Exception) {
            Log.e(TAG, "Error listing bluetooth devices", e)
            "I couldn't list Bluetooth devices: ${e.message}"
        }
    }

    // --- Battery ---

    fun getBattery(): String {
        return try {
            val batteryManager = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
            val level = batteryManager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            val isCharging = batteryManager.isCharging

            val chargingStatus = if (isCharging) "charging" else "not charging"
            "Battery is at $level%, $chargingStatus."
        } catch (e: Exception) {
            Log.e(TAG, "Error getting battery", e)
            "I couldn't check the battery: ${e.message}"
        }
    }

    // --- Phone Status ---

    fun getPhoneStatus(): String {
        return try {
            val parts = mutableListOf<String>()

            // Battery
            val batteryManager = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
            val batteryLevel = batteryManager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            val isCharging = batteryManager.isCharging
            parts.add("Battery: $batteryLevel%${if (isCharging) " (charging)" else ""}")

            // WiFi
            val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            if (wifiManager.isWifiEnabled) {
                val ssid = wifiManager.connectionInfo.ssid?.replace("\"", "") ?: "unknown"
                if (ssid != "<unknown ssid>" && ssid != "unknown") {
                    parts.add("WiFi: connected to $ssid")
                } else {
                    parts.add("WiFi: on, not connected")
                }
            } else {
                parts.add("WiFi: off")
            }

            // Bluetooth
            val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            val bluetoothAdapter = bluetoothManager?.adapter
            if (bluetoothAdapter != null) {
                parts.add("Bluetooth: ${if (bluetoothAdapter.isEnabled) "on" else "off"}")
            }

            // Signal strength
            val telephonyManager = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
            if (telephonyManager != null) {
                val simState = telephonyManager.simState
                if (simState == TelephonyManager.SIM_STATE_READY) {
                    parts.add("Cellular: connected")
                } else {
                    parts.add("Cellular: no SIM")
                }
            }

            // Storage
            val stat = StatFs(Environment.getDataDirectory().path)
            val availableBytes = stat.availableBytes
            val totalBytes = stat.totalBytes
            val availableGb = availableBytes / (1024.0 * 1024.0 * 1024.0)
            val totalGb = totalBytes / (1024.0 * 1024.0 * 1024.0)
            parts.add("Storage: %.1f GB free of %.1f GB".format(availableGb, totalGb))

            "Phone status:\n" + parts.joinToString("\n") { "• $it" }
        } catch (e: Exception) {
            Log.e(TAG, "Error getting phone status", e)
            "I couldn't get the full phone status: ${e.message}"
        }
    }

    // --- Time ---

    fun getTime(): String {
        val timeFormat = SimpleDateFormat("h:mm a", Locale.getDefault())
        val dateFormat = SimpleDateFormat("EEEE, MMMM d", Locale.getDefault())
        val now = Date()
        return "It's ${timeFormat.format(now)}, ${dateFormat.format(now)}."
    }

    // --- Do Not Disturb ---

    fun toggleDnd(enabled: Boolean): String {
        return try {
            val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

            // Check if we have DND access
            if (!notificationManager.isNotificationPolicyAccessGranted) {
                val intent = Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                return "I need Do Not Disturb access. Please grant it in the settings screen that just opened."
            }

            if (enabled) {
                notificationManager.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
                "Do Not Disturb is now on (priority only)."
            } else {
                notificationManager.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
                "Do Not Disturb is now off."
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error toggling DND", e)
            "I couldn't change Do Not Disturb: ${e.message}"
        }
    }

    private fun ensureWriteSettingsPermissionMessage(): String? {
        val status = permissionHelper.checkAndRequestPermissions(
            permissions = listOf(Manifest.permission.WRITE_SETTINGS),
            explanation = "DigiEye needs permission to change brightness settings. The system will ask you now.",
            requestKey = WRITE_SETTINGS_REQUEST_KEY
        )
        return permissionHelper.buildStatusMessage(
            status = status,
            requestedMessage = "DigiEye needs permission to change brightness. The system should ask you now.",
            deniedMessage = "I need permission to change brightness. You can enable it in Settings."
        )
    }

    private fun ensureCameraPermissionMessage(): String? {
        val status = permissionHelper.checkAndRequestPermissions(
            permissions = listOf(Manifest.permission.CAMERA),
            explanation = "DigiEye needs camera permission to control the flashlight. The system will ask you now.",
            requestKey = CAMERA_REQUEST_KEY
        )
        return permissionHelper.buildStatusMessage(
            status = status,
            requestedMessage = "DigiEye needs camera permission to do that. The system should ask you now.",
            deniedMessage = "I need camera permission to do that. You can enable it in Settings."
        )
    }

    private fun ensureBluetoothPermissionMessage(): String? {
        val status = permissionHelper.checkAndRequestPermissions(
            permissions = listOf(Manifest.permission.BLUETOOTH_CONNECT),
            explanation = "DigiEye needs Bluetooth permission to manage Bluetooth devices. The system will ask you now.",
            requestKey = BLUETOOTH_REQUEST_KEY
        )
        return permissionHelper.buildStatusMessage(
            status = status,
            requestedMessage = "DigiEye needs Bluetooth permission to do that. The system should ask you now.",
            deniedMessage = "I need Bluetooth permission to do that. You can enable it in Settings."
        )
    }
}
