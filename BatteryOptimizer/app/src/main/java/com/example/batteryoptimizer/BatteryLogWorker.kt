package com.example.batteryoptimizer

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.SystemClock
import android.util.Log
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.WorkManager
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.Data
import java.io.File
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.TimeUnit

class BatteryLogWorker(context: Context, workerParams: WorkerParameters) : Worker(context, workerParams) {

    private val tag = "BatteryLogWorker"

    // Constants for consistent file paths
    companion object {
        private const val LOGS_DIR = "Android/data/com.example.batteryoptimizer/logs"
        private const val FIVE_MINUTES_MS = 5 * 60 * 1000L
        private const val LOG_RETENTION_DAYS = 7

        // Helper method to get log directory path consistently
        fun getLogsDir(context: Context): File {
            return File(context.getExternalFilesDir(null), LOGS_DIR)
        }
    }

    override fun doWork(): Result {
        val startTime = System.currentTimeMillis()
        Log.d(tag, "BatteryLogWorker started at ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())}")

        try {
            val batteryManager = applicationContext.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
            val usageStatsManager = applicationContext.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
            val activityManager = applicationContext.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager

            // Battery
            val percentage = batteryManager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            val intentFilter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
            val batteryStatus: Intent? = applicationContext.registerReceiver(null, intentFilter)
            val temperature = batteryStatus?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1) ?: -1
            val voltage = batteryStatus?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1) ?: -1

            // CPU & RAM
            val cpuUsage = getCpuUsage()
            val ramUsage = getRamUsage(activityManager)

            // Timestamp
            val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
            val currentTime = sdf.format(Date())

            // Screen uptime in minutes
            val screenUpMinutes = getScreenUpTimeMinutes()

            // Network
            val (mobileFlag, mobileRxCat, mobileTxCat, wifiFlag, wifiRxCat, wifiTxCat) = getNetworkMetrics()

            // Common data for all apps in this collection cycle
            val commonData = listOf(
                currentTime,
                "${percentage}%",
                "${temperature / 10.0}°C",
                "${voltage / 1000.0}V",
                screenUpMinutes,
                cpuUsage,
                ramUsage,
                if (mobileFlag) "1" else "0",
                mobileRxCat.toString(),
                mobileTxCat.toString(),
                if (wifiFlag) "1" else "0",
                wifiRxCat.toString(),
                wifiTxCat.toString()
            )

            // Get all running apps
            val runningApps = getAllRunningApps(usageStatsManager, activityManager)

            // Create a unique timestamp for this log file
            val fileTimestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
            var entriesWritten = 0

            if (runningApps.isEmpty()) {
                // If no apps detected, log one row with "Unknown" as app
                val dataRow = commonData.plus(listOf("Unknown", "Unknown", "0", "0")).joinToString(",")
                entriesWritten += saveLogToFile(dataRow, fileTimestamp)
            } else {
                // Log each running app with its details
                for (app in runningApps) {
                    val appName = getAppName(app.packageName)
                    val dataRow = commonData.plus(listOf(
                        app.packageName,
                        appName,
                        if (app.isForeground) "1" else "0",
                        if (app.isBackground) "1" else "0"
                    )).joinToString(",")

                    entriesWritten += saveLogToFile(dataRow, fileTimestamp)
                }
            }

            Log.d(tag, "Logged $entriesWritten entries for ${runningApps.size} running applications")

            // Clean up old log files
            cleanupOldLogFiles()

            // Schedule the next run
            val executionTime = System.currentTimeMillis() - startTime
            scheduleNextRun(executionTime)

            JobSchedulerHelper.scheduleLogParserJob(applicationContext)


            return Result.success()
        } catch (e: Exception) {
            Log.e(tag, "Error in doWork: ${e.message}", e)

            // Even if this run failed, schedule the next one to maintain the 5-minute cycle
            scheduleNextRun(0)

            return Result.failure()
        }
    }

    private fun cleanupOldLogFiles() {
        try {
            val logsDir = getLogsDir(applicationContext)
            if (!logsDir.exists()) return

            val currentTime = System.currentTimeMillis()
            val retentionThreshold = currentTime - (LOG_RETENTION_DAYS * 24 * 60 * 60 * 1000L)

            val oldFiles = logsDir.listFiles { file ->
                file.isFile && file.lastModified() < retentionThreshold
            }

            oldFiles?.forEach { file ->
                val deleted = file.delete()
                if (deleted) {
                    Log.d(tag, "Deleted old log file: ${file.name}")
                }
            }

            Log.d(tag, "Cleanup completed. Removed ${oldFiles?.size ?: 0} old log files")
        } catch (e: Exception) {
            Log.e(tag, "Error cleaning up old logs: ${e.message}", e)
        }
    }

    private fun scheduleNextRun(executionTimeMs: Long = 0) {
        try {
            // Calculate delay to ensure exactly 5-minute intervals
            val delay = FIVE_MINUTES_MS - executionTimeMs
            val finalDelay = if (delay < 1000) 1000 else delay // Minimum 1 second delay

            // Schedule the next run with precise timing
            val workRequest = OneTimeWorkRequestBuilder<BatteryLogWorker>()
                .setInitialDelay(finalDelay, TimeUnit.MILLISECONDS)
                // Pass execution data for debugging
                .setInputData(Data.Builder()
                    .putLong("previous_execution_time", executionTimeMs)
                    .putLong("scheduled_at", System.currentTimeMillis())
                    .putLong("delay_ms", finalDelay)
                    .build())
                .build()

            WorkManager.getInstance(applicationContext).enqueue(workRequest)

            Log.d(tag, "Scheduled next BatteryLogWorker to run in ${finalDelay/1000} seconds (${SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(System.currentTimeMillis() + finalDelay))})")
        } catch (e: Exception) {
            Log.e(tag, "Failed to schedule next run: ${e.message}", e)

            // Fallback scheduling with fixed delay
            try {
                val workRequest = OneTimeWorkRequestBuilder<BatteryLogWorker>()
                    .setInitialDelay(5, TimeUnit.MINUTES)
                    .build()
                WorkManager.getInstance(applicationContext).enqueue(workRequest)
                Log.d(tag, "Fallback: Scheduled next run with fixed 5-minute delay")
            } catch (e2: Exception) {
                Log.e(tag, "Fatal: Could not schedule even fallback worker: ${e2.message}", e2)
            }
        }
    }

    private fun saveLogToFile(dataRow: String, fileTimestamp: String): Int {
        try {
            // Ensure the logs directory exists using the companion object method
            val logsDir = getLogsDir(applicationContext)
            if (!logsDir.exists()) {
                val created = logsDir.mkdirs()
                if (!created) {
                    Log.e(tag, "Failed to create logs directory at ${logsDir.absolutePath}")
                    return 0
                }
            }

            val logFile = File(logsDir, "$fileTimestamp.txt")
            Log.d(tag, "Writing to log file: ${logFile.absolutePath}")

            // Write header only if file doesn't exist
            if (!logFile.exists()) {
                logFile.writeText("DateTime,BatteryLevel,Temperature,Voltage,ScreenUpMinutes,CPUUsage,RAMUsage,MobileData,MobileRxSpeed,MobileTxSpeed,WiFiData,WiFiRxSpeed,WiFiTxSpeed,PackageName,AppName,IsForeground,IsBackground\n")
                Log.d(tag, "Created new log file with header")
            }

            // Append the data row
            logFile.appendText(dataRow + "\n")
            Log.d(tag, "Successfully appended log entry")

            return 1
        } catch (e: Exception) {
            Log.e(tag, "Error saving log: ${e.message}", e)
            return 0
        }
    }

    // Class to hold application info
    data class AppInfo(
        val packageName: String,
        val isForeground: Boolean,
        val isBackground: Boolean
    )

    private fun getAllRunningApps(usageStatsManager: UsageStatsManager, activityManager: ActivityManager): List<AppInfo> {
        try {
            val runningApps = mutableListOf<AppInfo>()
            val endTime = System.currentTimeMillis()
            // Use a wider time window (5 minutes)
            val beginTime = endTime - 5 * 60 * 1000

            // 1. First approach: Get apps from usage events
            val events = usageStatsManager.queryEvents(beginTime, endTime)
            val event = UsageEvents.Event()
            val packageStates = mutableMapOf<String, Int>()

            while (events.hasNextEvent()) {
                events.getNextEvent(event)
                if (event.eventType == UsageEvents.Event.ACTIVITY_RESUMED ||
                    event.eventType == UsageEvents.Event.ACTIVITY_PAUSED) {
                    packageStates[event.packageName] = event.eventType
                }
            }

            // 2. Second approach: Get apps from usage stats
            val stats = usageStatsManager.queryUsageStats(
                UsageStatsManager.INTERVAL_DAILY,
                beginTime, endTime
            )

            val recentlyUsedPackages = stats
                .filter { it.lastTimeUsed >= beginTime }
                .map { it.packageName }
                .toSet()

            // 3. Third approach: Get running processes
            val runningProcesses = activityManager.runningAppProcesses ?: emptyList()
            val processPackages = runningProcesses.flatMap { it.pkgList.toList() }.toSet()

            // Combine all sources
            val allPackages = (packageStates.keys + recentlyUsedPackages + processPackages).toSet()

            // For each package, determine if it's foreground or background
            for (packageName in allPackages) {
                if (packageName == applicationContext.packageName) continue  // Skip our own app

                val state = packageStates[packageName]
                val isForeground = state == UsageEvents.Event.ACTIVITY_RESUMED

                // Consider an app background if:
                // 1. It was explicitly paused in usage events
                // 2. It's in recently used packages but not in foreground
                // 3. It's in running processes but not in foreground
                val isBackground = state == UsageEvents.Event.ACTIVITY_PAUSED ||
                        (packageName in recentlyUsedPackages && !isForeground) ||
                        (packageName in processPackages && !isForeground)

                if (isForeground || isBackground) {
                    runningApps.add(AppInfo(packageName, isForeground, isBackground))
                }
            }

            Log.d(tag, "Found ${runningApps.size} running apps")
            return runningApps
        } catch (e: Exception) {
            Log.e(tag, "Error getting running apps: ${e.message}", e)
            return emptyList()
        }
    }

    private fun getCpuUsage(): String {
        return try {
            // Instead of directly reading /proc/stat which requires special permissions,
            // we'll use ActivityManager to get system load
            val activityManager = applicationContext.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager

            // Get memory info which includes CPU usage indirectly
            val memoryInfo = ActivityManager.MemoryInfo()
            activityManager.getMemoryInfo(memoryInfo)

            // Get process stats
            val processes = activityManager.runningAppProcesses ?: return "N/A"

            // Get runtime stats
            val runtime = Runtime.getRuntime()
            val maxMemory = runtime.maxMemory() / (1024.0 * 1024.0)
            val usedMemory = (runtime.totalMemory() - runtime.freeMemory()) / (1024.0 * 1024.0)
            val memoryUsagePercent = (usedMemory / maxMemory) * 100

            // Calculate a synthetic CPU load metric based on available data
            // This is an estimate - not as accurate as /proc/stat but doesn't require special permissions
            val cpuIntensiveProcessCount = processes.count {
                it.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
            }

            // Consider system memory pressure as an indicator of CPU load
            val memoryLoad = memoryInfo.availMem.toDouble() / memoryInfo.totalMem.toDouble()
            val memoryPressure = 100 - (memoryLoad * 100).toInt()

            // Synthetic CPU load as a combination of factors
            val syntheticCpuLoad = (cpuIntensiveProcessCount * 5 + memoryPressure * 0.7).coerceAtMost(100.0)

            // Log metrics for debugging
            Log.d(tag, "Memory usage: ${String.format("%.1f", memoryUsagePercent)}%, " +
                    "Memory pressure: $memoryPressure%, " +
                    "CPU-intensive processes: $cpuIntensiveProcessCount")

            // Return formatted result
            String.format(Locale.US, "%.2f%%", syntheticCpuLoad)
        } catch (e: Exception) {
            Log.e(tag, "Error estimating CPU usage: ${e.message}", e)
            "N/A"
        }
    }

    private fun getRamUsage(activityManager: ActivityManager): String {
        return try {
            val memInfo = ActivityManager.MemoryInfo()
            activityManager.getMemoryInfo(memInfo)
            val usedRam = memInfo.totalMem - memInfo.availMem
            val usedPercent = (usedRam * 100) / memInfo.totalMem
            "$usedPercent%"
        } catch (e: Exception) {
            Log.e(tag, "Error getting RAM usage: ${e.message}", e)
            "N/A"
        }
    }

    private fun getAppName(packageName: String): String {
        return try {
            if (packageName == "Unknown") return "Unknown"

            val pm: PackageManager = applicationContext.packageManager
            val info = pm.getApplicationInfo(packageName, PackageManager.GET_META_DATA)
            val appName = pm.getApplicationLabel(info).toString()
            appName
        } catch (e: Exception) {
            Log.w(tag, "Error getting app name for $packageName: ${e.message}")
            "Unknown"
        }
    }

    private fun getScreenUpTimeMinutes(): String {
        try {
            val prefs = applicationContext.getSharedPreferences("screen_time_prefs", Context.MODE_PRIVATE)
            val isScreenOn = prefs.getBoolean("is_screen_on", false)
            val screenOnTimestamp = prefs.getLong("screen_on_timestamp", 0L)

            return if (isScreenOn && screenOnTimestamp != 0L) {
                val currentUptime = SystemClock.elapsedRealtime()
                val diffMillis = currentUptime - screenOnTimestamp
                val minutes = diffMillis / (60 * 1000)
                minutes.toString()
            } else {
                "0"
            }
        } catch (e: Exception) {
            Log.e(tag, "Error getting screen uptime: ${e.message}", e)
            return "0"
        }
    }

    private fun categorizeBandwidth(kbps: Int): Int {
        return when {
            kbps > 10000 -> 2
            kbps in 3000..10000 -> 1
            else -> 0
        }
    }

    private fun getNetworkMetrics(): Tuple6<Boolean, Int, Int, Boolean, Int, Int> {
        try {
            val cm = applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val net = cm.activeNetwork ?: return Tuple6(false, 0, 0, false, 0, 0)
            val caps = cm.getNetworkCapabilities(net) ?: return Tuple6(false, 0, 0, false, 0, 0)

            val isMobile = caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
            val isWifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)

            // Fix for API level compatibility
            // Use fixed estimates as we're targeting API 28 (Android 9)
            // These values are estimates based on connection type
            val mobileRx = if (isMobile) 3000 else 0  // 3 Mbps download for mobile
            val mobileTx = if (isMobile) 1000 else 0  // 1 Mbps upload for mobile
            val wifiRx = if (isWifi) 5000 else 0      // 5 Mbps download for WiFi
            val wifiTx = if (isWifi) 2000 else 0      // 2 Mbps upload for WiFi

            return Tuple6(
                isMobile,
                categorizeBandwidth(mobileRx),
                categorizeBandwidth(mobileTx),
                isWifi,
                categorizeBandwidth(wifiRx),
                categorizeBandwidth(wifiTx)
            )
        } catch (e: Exception) {
            Log.e(tag, "Error getting network metrics: ${e.message}", e)
            return Tuple6(false, 0, 0, false, 0, 0)
        }
    }

    // Simple tuple class for returning six values
    data class Tuple6<A, B, C, D, E, F>(val first: A, val second: B, val third: C, val fourth: D, val fifth: E, val sixth: F)
}