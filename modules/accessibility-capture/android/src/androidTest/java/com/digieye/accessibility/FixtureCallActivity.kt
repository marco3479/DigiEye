package com.digieye.accessibility

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout

class FixtureCallActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent.action == "ANSWER") {
            sendBroadcast(Intent(this, FixtureCallReceiver::class.java).setAction("ANSWER"))
            finish()
            return
        }
        val controls = LinearLayout(this)
        for ((command, resource) in listOf("ANSWER" to "tap_accept_button", "DECLINE" to "tap_decline_button")) {
            controls.addView(Button(this).apply {
                id = resources.getIdentifier(resource, "id", packageName)
                text = command
                setOnClickListener {
                    sendBroadcast(Intent(this@FixtureCallActivity, FixtureCallReceiver::class.java).setAction(command))
                    finish()
                }
            })
        }
        setContentView(controls)
    }
}
