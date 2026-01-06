package com.example.batteryoptimizer

import android.app.ActivityManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.util.Log
import kotlinx.coroutines.*
import java.io.File
import java.text.SimpleDateFormat
import java.util.*

/**
 * Feedback Loop
 * Verifies that hibernation actions were successfully applied
 * Re-collects data to confirm hibernated apps are no longer running
 */
object FeedbackLoop {
    private val tag = "FeedbackLoop"
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    /**
     * Verify hibernation actions by checking if apps are still running
     */
    fun verifyHibernation(context: Context, hibernatedPackages: List<String>) {
        scope.launch {
            try {
                Log.d(tag, "=".repeat(70))
                Log.d(tag, "FEEDBACK LOOP - VERIFYING HIBERNATION")
                Log.d(tag, "=".repeat(70))

                delay(3000) // Wait 3 seconds for system to fully apply changes

                // Get currently running apps
                val runningApps = getCurrentlyRunningApps(context)

                // Check which hibernated apps are still running
                val verificationResults = mutableListOf<VerificationResult>()

                for (packageName in hibernatedPackages) {
                    val isStillRunning = runningApps.contains(packageName)
                    val status = if (isStillRunning) "FAILED" else "SUCCESS"

                    verificationResults.add(
                        VerificationResult(
                            packageName = packageName,
                            wasHibernated = true,
                            isStillRunning = isStillRunning,
                            status = status,
                            timestamp = getCurrentTimestamp()
                        )
                    )

                    if (isStillRunning) {
                        Log.w(tag, "❌ $packageName is STILL RUNNING (hibernation failed)")
                    } else {
                        Log.d(tag, "✓ $packageName successfully hibernated (not running)")
                    }
                }

                // Calculate success rate
                val successCount = verificationResults.count { it.status == "SUCCESS" }
                val totalCount = verificationResults.size
                val successRate = if (totalCount > 0) {
                    (successCount.toFloat() / totalCount * 100).toInt()
                } else 0

                Log.d(tag, "")
                Log.d(tag, "Verification Summary:")
                Log.d(tag, "  Total hibernated: $totalCount")
                Log.d(tag, "  Successfully hibernated: $successCount")
                Log.d(tag, "  Still running: ${totalCount - successCount}")
                Log.d(tag, "  Success rate: $successRate%")
                Log.d(tag, "=".repeat(70))

                // Save verification results
                saveVerificationResults(context, verificationResults, successRate)

                // Collect post-hibernation metrics
                collectPostHibernationMetrics(context, hibernatedPackages)

                // Re-trigger hibernation for failed apps if needed
                if (successRate < 100) {
                    retryFailedHibernations(context, verificationResults.filter { it.isStillRunning })
                }

            } catch (e: Exception) {
                Log.e(tag, "Error in verification: ${e.message}", e)
            }
        }
    }

    /**
     * Get currently running apps using multiple methods for accuracy
     */
    private fun getCurrentlyRunningApps(context: Context): Set<String> {
        val runningApps = mutableSetOf<String>()

        try {
            // Method 1: ActivityManager
            val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val processes = activityManager.runningAppProcesses ?: emptyList()

            for (process in processes) {
                runningApps.addAll(process.pkgList)
            }

            // Method 2: UsageStatsManager (recent activity)
            val usageStatsManager = context.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
            val endTime = System.currentTimeMillis()
            val beginTime = endTime - 10000 // Last 10 seconds

            val events = usageStatsManager.queryEvents(beginTime, endTime)
            val event = UsageEvents.Event()

            while (events.hasNextEvent()) {
                events.getNextEvent(event)
                if (event.eventType == UsageEvents.Event.ACTIVITY_RESUMED) {
                    runningApps.add(event.packageName)
                }
            }

            Log.d(tag, "Currently running apps detected: ${runningApps.size}")

        } catch (e: Exception) {
            Log.e(tag, "Error getting running apps: ${e.message}")
        }

        return runningApps
    }

    /**
     * Collect post-hibernation metrics to measure battery impact
     */
    private suspend fun collectPostHibernationMetrics(
        context: Context,
        hibernatedPackages: List<String>
    ) = withContext(Dispatchers.IO) {
        try {
            delay(5000) // Wait 5 seconds after hibernation

            val batteryInfo = BatteryMetricsCollector.collectBatteryMetrics(context)
            val systemInfo = BatteryMetricsCollector.collectSystemMetrics(context)

            Log.d(tag, "Post-hibernation metrics collected:")
            Log.d(tag, "  Battery level: ${batteryInfo["battery_level"]}%")
            Log.d(tag, "  CPU usage: ${systemInfo["cpu_usage"]}")
            Log.d(tag, "  RAM usage: ${systemInfo["ram_usage"]}")

            // Save post-hibernation snapshot
            savePostHibernationSnapshot(context, hibernatedPackages, batteryInfo, systemInfo)

        } catch (e: Exception) {
            Log.e(tag, "Error collecting post-hibernation metrics: ${e.message}")
        }
    }

    /**
     * Retry hibernation for apps that failed
     */
    private suspend fun retryFailedHibernations(
        context: Context,
        failedApps: List<VerificationResult>
    ) = withContext(Dispatchers.IO) {
        if (failedApps.isEmpty()) return@withContext

        Log.d(tag, "Retrying hibernation for ${failedApps.size} apps...")

        delay(5000) // Wait 5 seconds before retry

        for (result in failedApps) {
            try {
                Log.d(tag, "Retrying: ${result.packageName}")

                // Force stop more aggressively
                val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
                activityManager.killBackgroundProcesses(result.packageName)

                // Try shell command
                Runtime.getRuntime().exec("am force-stop ${result.packageName}")

                delay(500)

            } catch (e: Exception) {
                Log.e(tag, "Error retrying ${result.packageName}: ${e.message}")
            }
        }

        // Verify again after retry
        delay(2000)
        val stillRunning = getCurrentlyRunningApps(context)
        val retrySuccessCount = failedApps.count { !stillRunning.contains(it.packageName) }

        Log.d(tag, "Retry results: $retrySuccessCount/${failedApps.size} apps successfully hibernated")
    }

    /**
     * Save verification results to CSV
     */
    private fun saveVerificationResults(
        context: Context,
        results: List<VerificationResult>,
        successRate: Int
    ) {
        try {
            val feedbackDir = File(context.getExternalFilesDir(null),
                "Android/data/com.example.batteryoptimizer/feedback")
            if (!feedbackDir.exists()) feedbackDir.mkdirs()

            val timestamp = System.currentTimeMillis()
            val feedbackFile = File(feedbackDir, "verification_$timestamp.csv")

            val totalCount = results.size
            val successCount = results.count { it.status == "SUCCESS" }
            
            feedbackFile.bufferedWriter().use { writer ->
                writer.write("Timestamp,PackageName,WasHibernated,IsStillRunning,Status\n")

                for (result in results) {
                    writer.write("${result.timestamp},${result.packageName}," +
                            "${result.wasHibernated},${result.isStillRunning},${result.status}\n")
                }

                // Add summary row
                writer.write("\n")
                writer.write("Summary,TotalApps,SuccessCount,FailCount,SuccessRate\n")
                writer.write(",$totalCount,$successCount,${results.size - successCount},$successRate%\n")
            }

            Log.d(tag, "Verification results saved to: ${feedbackFile.absolutePath}")

        } catch (e: Exception) {
            Log.e(tag, "Error saving verification results: ${e.message}", e)
        }
    }

    /**
     * Save post-hibernation system snapshot
     */
    private fun savePostHibernationSnapshot(
        context: Context,
        hibernatedPackages: List<String>,
        batteryInfo: Map<String, Any>,
        systemInfo: Map<String, Any>
    ) {
        try {
            val snapshotDir = File(context.getExternalFilesDir(null),
                "Android/data/com.example.batteryoptimizer/snapshots")
            if (!snapshotDir.exists()) snapshotDir.mkdirs()

            val timestamp = System.currentTimeMillis()
            val snapshotFile = File(snapshotDir, "post_hibernation_$timestamp.csv")

            snapshotFile.bufferedWriter().use { writer ->
                writer.write("Timestamp,HibernatedAppsCount,BatteryLevel,Temperature," +
                        "CPUUsage,RAMUsage,HibernatedApps\n")

                writer.write("${getCurrentTimestamp()},${hibernatedPackages.size}," +
                        "${batteryInfo["battery_level"]},${batteryInfo["temperature"]}," +
                        "${systemInfo["cpu_usage"]},${systemInfo["ram_usage"]}," +
                        "\"${hibernatedPackages.joinToString(";")}\"\n")
            }

            Log.d(tag, "Post-hibernation snapshot saved to: ${snapshotFile.absolutePath}")

        } catch (e: Exception) {
            Log.e(tag, "Error saving snapshot: ${e.message}", e)
        }
    }

    /**
     * Get current timestamp in formatted string
     */
    private fun getCurrentTimestamp(): String {
        return SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
    }

    /**
     * Generate comprehensive feedback report
     */
    fun generateFeedbackReport(context: Context): FeedbackReport {
        val feedbackDir = File(context.getExternalFilesDir(null),
            "Android/data/com.example.batteryoptimizer/feedback")

        val verificationFiles = feedbackDir.listFiles { file ->
            file.name.startsWith("verification_")
        }?.sortedByDescending { it.lastModified() } ?: emptyList()

        if (verificationFiles.isEmpty()) {
            return FeedbackReport(
                totalVerifications = 0,
                averageSuccessRate = 0,
                totalAppsHibernated = 0,
                totalAppsFailed = 0
            )
        }

        var totalSuccessRate = 0
        var totalApps = 0
        var totalFailed = 0

        // Parse verification files (simplified)
        for (file in verificationFiles) {
            // Parse CSV and extract metrics
            // Implementation omitted for brevity
        }

        return FeedbackReport(
            totalVerifications = verificationFiles.size,
            averageSuccessRate = if (verificationFiles.isNotEmpty())
                totalSuccessRate / verificationFiles.size else 0,
            totalAppsHibernated = totalApps,
            totalAppsFailed = totalFailed
        )
    }

    /**
     * Data classes
     */
    data class VerificationResult(
        val packageName: String,
        val wasHibernated: Boolean,
        val isStillRunning: Boolean,
        val status: String,
        val timestamp: String
    )

    data class FeedbackReport(
        val totalVerifications: Int,
        val averageSuccessRate: Int,
        val totalAppsHibernated: Int,
        val totalAppsFailed: Int
    )
}

/**
 * Battery Metrics Collector
 * Collects system metrics for verification
 */
object BatteryMetricsCollector {

    fun collectBatteryMetrics(context: Context): Map<String, Any> {
        val metrics = mutableMapOf<String, Any>()

        try {
            val batteryManager = context.getSystemService(Context.BATTERY_SERVICE) as android.os.BatteryManager

            metrics["battery_level"] = batteryManager.getIntProperty(
                android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY)

            val batteryIntent = context.registerReceiver(null,
                android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))

            batteryIntent?.let {
                metrics["temperature"] = it.getIntExtra(
                    android.os.BatteryManager.EXTRA_TEMPERATURE, 0) / 10.0
                metrics["voltage"] = it.getIntExtra(
                    android.os.BatteryManager.EXTRA_VOLTAGE, 0) / 1000.0
            }

        } catch (e: Exception) {
            Log.e("BatteryMetrics", "Error collecting battery metrics: ${e.message}")
        }

        return metrics
    }

    fun collectSystemMetrics(context: Context): Map<String, Any> {
        val metrics = mutableMapOf<String, Any>()

        try {
            val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val memInfo = ActivityManager.MemoryInfo()
            activityManager.getMemoryInfo(memInfo)

            val usedRam = memInfo.totalMem - memInfo.availMem
            val ramPercent = (usedRam * 100) / memInfo.totalMem

            metrics["ram_usage"] = "$ramPercent%"
            metrics["cpu_usage"] = "N/A" // Placeholder

        } catch (e: Exception) {
            Log.e("SystemMetrics", "Error collecting system metrics: ${e.message}")
        }

        return metrics
    }
}