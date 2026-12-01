package com.digieye.accessibility

import android.content.Context
import android.os.SystemClock
import androidx.javascriptengine.JavaScriptSandbox
import androidx.javascriptengine.JavaScriptIsolate
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.TimeUnit

/** A generator lives in a separate Android sandbox process. Its only bridge is a JSON receipt. */
internal class LocalScript(private val context: Context) {
    private var sandbox: JavaScriptSandbox? = null
    private var isolate: JavaScriptIsolate? = null
    private var id = ""
    private var step = 0
    private val expiry = android.os.Handler(android.os.Looper.getMainLooper())
    private val expire = Runnable { close() }

    @Synchronized fun close() {
        expiry.removeCallbacks(expire)
        try { isolate?.close() } finally { isolate = null; sandbox?.close(); sandbox = null; id = "" }
    }

    @Synchronized fun run(input: JSONObject): String {
        val action = input.getString("action")
        if (action == "close") {
            if (id == input.optString("id")) close()
            return """{"done":true}"""
        }
        if (action == "start") {
            check(isolate == null) { "Another phone script is running." }
            require(input.getString("code").length in 1..12000)
        } else {
            require(action == "next" && id.isNotEmpty() && id == input.getString("id") && input.getInt("step") == step)
        }
        try {
            if (action == "start") {
                check(android.os.Build.VERSION.SDK_INT >= 26 && JavaScriptSandbox.isSupported()) { "Update Android System WebView to run local scripts." }
                val connection = JavaScriptSandbox.createConnectedInstanceAsync(context)
                sandbox = try { connection.get(8,TimeUnit.SECONDS) } catch (e: Exception) {
                    connection.addListener({ runCatching { connection.get().close() } }, java.util.concurrent.Executor { it.run() })
                    throw e
                }
                isolate = sandbox!!.createIsolate()
                id = UUID.randomUUID().toString()
                step = 0
                expiry.postAtTime(expire, SystemClock.uptimeMillis()+300000)
                evaluate("const phone=(name,args={})=>({name,args}); const task=(function*(){'use strict';\n"+input.getString("code")+"\n})(); ''")
            }
            val failure = input.optString("failure")
            val resume = if (failure.isNotEmpty()) "task.throw(new Error("+JSONObject.quote(failure.take(600))+"))"
                else "task.next("+org.json.JSONArray().put(input.opt("receipt") ?: JSONObject.NULL).toString()+ "[0]"+")"
            val result = JSONObject(evaluate("JSON.stringify("+resume+")"))
            if (result.getBoolean("done")) {
                close()
                return JSONObject().put("done",true).put("result",result.opt("value") ?: "Finished.").toString()
            }
            check(++step <= 32) { "Script reached 32 phone actions." }
            val call = result.getJSONObject("value")
            require(call.getString("name").length in 1..80 && call.optJSONObject("args") != null)
            return JSONObject().put("done",false).put("id",id).put("step",step).put("call",call).toString()
        } catch (e: Exception) { close(); throw e }
    }

    private fun evaluate(source: String): String {
        require(source.length <= 110000)
        val result = isolate!!.evaluateJavaScriptAsync(source).get(3,TimeUnit.SECONDS)
        require(result.length <= 64000) { "The script returned too much data." }
        return result
    }
}
