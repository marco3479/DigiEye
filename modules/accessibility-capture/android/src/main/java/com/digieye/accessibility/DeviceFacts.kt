package com.digieye.accessibility

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Environment
import android.os.PowerManager
import android.os.StatFs
import org.json.JSONArray
import org.json.JSONObject

/** Read-only public SDK data that can be explored and combined by a local script. */
internal class DeviceFacts(private val context: Context) {
    private val sources = listOf("battery", "battery_properties", "power", "storage")
    fun read(source: String): JSONObject = when (source) {
        "list" -> JSONObject().put("sources",JSONArray(sources))
        "battery" -> {
            val state = context.registerReceiver(null,IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val manager = context.getSystemService(BatteryManager::class.java)
            val level = state?.getIntExtra(BatteryManager.EXTRA_LEVEL,-1) ?: -1
            val scale = state?.getIntExtra(BatteryManager.EXTRA_SCALE,-1) ?: -1
            val percent = if (scale > 0 && level >= 0) 100 * level / scale else manager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            JSONObject().apply {
                if (percent in 0..100) put("percent",percent)
                put("charging",manager.isCharging)
                state?.extras?.let { extras ->
                    val fields=JSONObject()
                    for (key in extras.keySet()) when (val value=extras.get(key)) {
                        is Number, is Boolean, is String -> fields.put(key,value)
                    }
                    put("broadcastFields",fields)
                }
                put("perAppEnergy", "Android exposes per-app battery history on the Battery usage Settings screen. These readings describe the whole phone.")
            }
        }
        "battery_properties" -> {
            val manager=context.getSystemService(BatteryManager::class.java)
            JSONObject().apply {
                for (field in BatteryManager::class.java.fields.filter { it.name.startsWith("BATTERY_PROPERTY_") && it.type==Integer.TYPE }) {
                    val value=runCatching { manager.getLongProperty(field.getInt(null)) }.getOrNull()
                    if (value!=null && value!=Long.MIN_VALUE) put(field.name,value)
                }
            }
        }
        "power" -> context.getSystemService(PowerManager::class.java).let {
            JSONObject().put("batterySaver",it.isPowerSaveMode).put("interactive",it.isInteractive).put("idle",it.isDeviceIdleMode)
        }
        "storage" -> StatFs(Environment.getDataDirectory().path).let {
            JSONObject().put("availableBytes",it.availableBytes).put("totalBytes",it.totalBytes)
        }
        else -> error("Unknown device source. List sources first.")
    }
}
