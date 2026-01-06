package com.example.batteryoptimizer

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log

/**
 * BroadcastReceiver to track screen on/off events
 * Used to calculate screen on time for battery usage analysis
 */
class ScreenTimeReceiver : BroadcastReceiver() {
    private val tag = "ScreenTimeReceiver"

    override fun onReceive(context: Context, intent: Intent) {
        try {
            val action = intent.action ?: return
            val prefs = context.getSharedPreferences("screen_time_prefs", Context.MODE_PRIVATE)
            val editor = prefs.edit()

            when (action) {
                Intent.ACTION_SCREEN_ON -> {
                    Log.d(tag, "Screen turned ON")
                    val currentTime = SystemClock.elapsedRealtime()
                    editor.putBoolean("is_screen_on", true)
                    editor.putLong("screen_on_timestamp", currentTime)
                    editor.apply()

                    // FIXED: Use the correct method name
                    // Force a battery log entry when screen state changes
                    BatteryLogWorkerSetup.scheduleImmediateRunIfNeeded(context)
                }

                Intent.ACTION_SCREEN_OFF -> {
                    Log.d(tag, "Screen turned OFF")
                    // Update screen on time tracking
                    val screenOnTimestamp = prefs.getLong("screen_on_timestamp", 0L)
                    if (screenOnTimestamp > 0) {
                        val currentTime = SystemClock.elapsedRealtime()
                        val screenOnDuration = currentTime - screenOnTimestamp

                        // Add to total screen on time
                        val totalScreenOnTime = prefs.getLong("total_screen_on_time", 0L) + screenOnDuration
                        editor.putLong("total_screen_on_time", totalScreenOnTime)
                        Log.d(tag, "Total screen on time: ${totalScreenOnTime / (60 * 1000)} minutes")
                    }

                    editor.putBoolean("is_screen_on", false)
                    editor.apply()

                    // FIXED: Use the correct method name
                    // Force a battery log entry when screen state changes
                    BatteryLogWorkerSetup.scheduleImmediateRunIfNeeded(context)
                }
            }
        } catch (e: Exception) {
            Log.e(tag, "Error in ScreenTimeReceiver: ${e.message}", e)
        }
    }
}