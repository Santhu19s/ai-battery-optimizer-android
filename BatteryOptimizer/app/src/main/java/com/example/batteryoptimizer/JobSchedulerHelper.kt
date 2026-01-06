package com.example.batteryoptimizer

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.util.Log

/**
 * Helper class to schedule jobs for the battery optimizer
 */
object JobSchedulerHelper {
    private const val TAG = "JobSchedulerHelper"
    private const val LOG_PARSER_JOB_ID = 1001

    /**
     * Schedules the LogParserService to run immediately
     * This service parses raw log files and converts them to CSV format
     */
    fun scheduleLogParserJob(context: Context) {
        try {
            val jobScheduler = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler
            val componentName = ComponentName(context, LogParserService::class.java)

            val jobInfo = JobInfo.Builder(LOG_PARSER_JOB_ID, componentName)
                .setMinimumLatency(1000) // Wait at least 1 second before starting
                .setOverrideDeadline(3000) // Run within 3 seconds max
                .setRequiresDeviceIdle(false)
                .setRequiresCharging(false)
                .setPersisted(true) // Job persists across reboots
                .build()

            val result = jobScheduler.schedule(jobInfo)
            if (result == JobScheduler.RESULT_SUCCESS) {
                Log.d(TAG, "LogParserService job scheduled successfully")
            } else {
                Log.e(TAG, "Failed to schedule LogParserService job")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error scheduling LogParserService job: ${e.message}", e)
        }
    }
}