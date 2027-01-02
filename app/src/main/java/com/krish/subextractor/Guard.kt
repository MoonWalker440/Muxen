// SPDX-License-Identifier: GPL-2.0-or-later
// Holds long jobs while the battery is hot, or while the phone is not charging if asked to.
package com.krish.subextractor

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import kotlinx.coroutines.flow.MutableStateFlow

object Guard {
    @Volatile private var checked = 0L

    /** Set by the pause button; a running tool stops at its next progress report. */
    val paused = MutableStateFlow(false)

    private fun reason(context: Context): String? {
        val prefs = context.getSharedPreferences("settings", 0)
        val limit = prefs.getInt("heatLimit", 0)
        val charging = prefs.getBoolean("chargingOnly", false)
        if (limit == 0 && !charging) return null
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return null
        val degrees = battery.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10
        if (charging && battery.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) == 0) return "Waiting for the charger"
        // Once stopped, it waits until 2 degrees below the limit.
        val waiting = held
        if (limit > 0 && degrees >= (if (waiting) limit - 2 else limit)) return "Cooling down, battery at $degrees °C"
        return null
    }

    @Volatile private var held = false

    /** Blocks while the job should not run. Cheap to call often. */
    fun wait(context: Context, cancelled: () -> Boolean, say: (String) -> Unit) {
        while (paused.value && !cancelled()) {
            say("Paused")
            Thread.sleep(500)
        }
        if (System.currentTimeMillis() - checked < 5_000) return
        checked = System.currentTimeMillis()
        held = false
        while (!cancelled()) {
            val why = reason(context) ?: break
            held = true
            say(why)
            Thread.sleep(3_000)
        }
        held = false
    }
}
