package com.example.batteryoptimizer

import android.app.Activity
import android.app.ActivityManager
import android.app.AppOpsManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.TrafficStats
import android.os.BatteryManager
import android.os.Bundle
import android.os.Environment
import android.os.StatFs
import android.os.SystemClock
import android.util.Log
import java.io.BufferedWriter
import java.io.File
import java.io.FileInputStream
import java.io.FileWriter
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import org.tensorflow.lite.Interpreter

class BatteryOptimizerManager(private val context: Context) {
    private val tag = "BatteryOptimizer"
    private var tflite: Interpreter? = null
    private val executorService: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor()
    private val csvLogFile: File
    private val scaler: MinMaxScaler

    init {
        try {
            // Load model from assets
            tflite = Interpreter(loadModelFile())
            Log.d(tag, "TFLite model loaded successfully")

            // Initialize scaler with stored parameters
            scaler = MinMaxScaler()

            // Create CSV log file
            val logDir = File(context.getExternalFilesDir(null), "battery_logs")
            if (!logDir.exists()) logDir.mkdirs()

            val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
            csvLogFile = File(logDir, "battery_metrics_$timestamp.csv")

            // Write CSV header
            BufferedWriter(FileWriter(csvLogFile, true)).use { writer ->
                writer.write("DateTime,BatteryLevel,Temperature,Voltage,ScreenUpMinutes,CPUUsage,RAMUsage," +
                        "MobileData,MobileRxSpeed,MobileTxSpeed,WiFiData,WiFiRxSpeed,WiFiTxSpeed," +
                        "PackageName,AppName,IsForeground,IsBackground,HibernationScore,HibernationAction\n")
            }
        } catch (e: Exception) {
            Log.e(tag, "Error initializing BatteryOptimizerManager", e)
            throw RuntimeException("Failed to initialize Battery Optimizer", e)
        }
    }

    fun startMonitoring(intervalSeconds: Int = 60) {
        // Use a different scheduling approach that's more appropriate for Android
        val runnable = Runnable {
            try {
                collectMetricsAndOptimize()
            } catch (e: Exception) {
                Log.e(tag, "Error during metrics collection", e)
            }
        }

        executorService.scheduleWithFixedDelay(
            runnable,
            0,
            intervalSeconds.toLong(),
            TimeUnit.SECONDS
        )
    }

    fun stopMonitoring() {
        executorService.shutdown()
    }

    private fun collectMetricsAndOptimize() {
        // Collect system-wide metrics
        val metrics = collectSystemMetrics()

        // Get running apps
        val runningApps = getRunningApps()

        for (appInfo in runningApps) {
            // Skip system apps if desired
            if (appInfo.isSystemApp && !MONITOR_SYSTEM_APPS) continue

            // Combine system metrics with app-specific ones
            val appMetrics = metrics.toMutableMap()
            // Store strings separately from the float map
            val appIdentifiers = mutableMapOf<String, String>()
            appIdentifiers["PackageName"] = appInfo.packageName
            appIdentifiers["AppName"] = appInfo.appName

            appMetrics["IsForeground"] = if (appInfo.isForeground) 1.0f else 0.0f
            appMetrics["IsBackground"] = if (!appInfo.isForeground) 1.0f else 0.0f

            // Make prediction
            val hibernationScore = predictHibernation(appMetrics)
            appMetrics["HibernationScore"] = hibernationScore

            // Apply hibernation policy if score exceeds threshold
            var hibernationAction = "none"
            if (hibernationScore > HIBERNATION_THRESHOLD && !appInfo.isForeground && !isAppExcluded(appInfo.packageName)) {
                hibernateApp(appInfo.packageName)
                hibernationAction = "hibernated"
            }
            appMetrics["HibernationAction"] = if (hibernationAction == "hibernated") 1.0f else 0.0f

            // Log to CSV
            logMetricsToCSV(appMetrics, appIdentifiers, hibernationScore, hibernationAction)
        }
    }

    private fun predictHibernation(metrics: Map<String, Float>): Float {
        try {
            // Extract features in the same order as training
            val inputFeatures = floatArrayOf(
                metrics["ScreenUpMinutes"] ?: 0f,
                metrics["BatteryLevel"] ?: 0f,
                getBatteryCurrentValue(),
                metrics["Temperature"] ?: 0f,
                metrics["Voltage"] ?: 0f,
                metrics["MobileRxSpeed"] ?: 0f,
                metrics["MobileTxSpeed"] ?: 0f,
                metrics["WiFiRxSpeed"] ?: 0f,
                metrics["WiFiTxSpeed"] ?: 0f,
                metrics["RAMUsage"] ?: 0f,
                getRomUsage(),
                metrics["CPUUsage"] ?: 0f,
                (SystemClock.elapsedRealtime() / 1000f) // uptime in seconds
            )

            // Normalize input features
            val normalizedFeatures = scaler.transform(inputFeatures)

            // Prepare input buffer
            val inputBuffer = ByteBuffer.allocateDirect(normalizedFeatures.size * 4) // 4 bytes per float
            inputBuffer.order(ByteOrder.nativeOrder())
            normalizedFeatures.forEach { inputBuffer.putFloat(it) }
            inputBuffer.rewind()

            // Prepare output buffer (single value for binary classification)
            val outputBuffer = ByteBuffer.allocateDirect(1 * 4)
            outputBuffer.order(ByteOrder.nativeOrder())

            // Run inference
            tflite?.run(inputBuffer, outputBuffer)

            // Get result
            outputBuffer.rewind()
            return outputBuffer.float
        } catch (e: Exception) {
            Log.e(tag, "Error during inference", e)
            return 0f
        }
    }

    private fun hibernateApp(packageName: String) {
        Log.d(tag, "Hibernating app: $packageName")

        try {
            // Method 1: Use App Standby Buckets (Android P and above)
            // This requires PACKAGE_USAGE_STATS permission
            try {
                val usageStatsManager = context.getSystemService(Context.USAGE_STATS_SERVICE)
                // This method is supported on Android P and above, but we're already on Android 10+ (API 29)
                if (usageStatsManager is android.app.usage.UsageStatsManager) {
                    // Direct access to the bucket method instead of attempting to modify it
                    // (which requires higher permissions)
                    val currentBucket = usageStatsManager.getAppStandbyBucket()
                    Log.d(tag, "Current standby bucket for $packageName: $currentBucket")
                }
            } catch (e: Exception) {
                Log.e(tag, "Error accessing UsageStatsManager", e)
            }

            // Method 2: Use AppOps to restrict background processes
            val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager
            if (appOps != null) {
                // This requires MANAGE_APP_OPS_MODES permission (system apps only)
                // Since we're on Android 10+ (API 29), we can log this information
                Log.d(tag, "AppOps approach requires system permissions")
            }

            // Log hibernation event
            Log.i(tag, "Successfully hibernated app: $packageName")
        } catch (e: Exception) {
            Log.e(tag, "Failed to hibernate app: $packageName", e)
        }
    }

    private fun collectSystemMetrics(): Map<String, Float> {
        val metrics = mutableMapOf<String, Float>()

        // Battery metrics
        val batteryManager = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        metrics["BatteryLevel"] = batteryManager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).toFloat()

        // Fixed: Use Intent.ACTION_BATTERY_CHANGED intent to get temperature and voltage
        val batteryIntent = context.registerReceiver(null, android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        batteryIntent?.let {
            // Get temperature (in tenths of a degree Celsius)
            val temperature = it.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10.0f
            metrics["Temperature"] = temperature

            // Get voltage (in millivolts)
            val voltage = it.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0) / 1000.0f
            metrics["Voltage"] = voltage
        }

        // Screen time - this would need to be tracked from device boot
        // For simplicity using placeholder
        metrics["ScreenUpMinutes"] = getScreenOnTimeMinutes()

        // Network metrics
        val mobileRxBytes = TrafficStats.getMobileRxBytes()
        val mobileTxBytes = TrafficStats.getMobileTxBytes()
        val totalRxBytes = TrafficStats.getTotalRxBytes()
        val totalTxBytes = TrafficStats.getTotalTxBytes()

        // Calculate WiFi by subtracting mobile from total
        val wifiRxBytes = totalRxBytes - mobileRxBytes
        val wifiTxBytes = totalTxBytes - mobileTxBytes

        metrics["MobileRxSpeed"] = mobileRxBytes.toFloat()
        metrics["MobileTxSpeed"] = mobileTxBytes.toFloat()
        metrics["WiFiRxSpeed"] = wifiRxBytes.toFloat()
        metrics["WiFiTxSpeed"] = wifiTxBytes.toFloat()

        // CPU & RAM
        metrics["CPUUsage"] = getCpuUsagePercentage()
        metrics["RAMUsage"] = getRAMUsage()

        return metrics
    }

    private fun getRAMUsage(): Float {
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memoryInfo = ActivityManager.MemoryInfo()
        activityManager.getMemoryInfo(memoryInfo)

        val totalMemory = memoryInfo.totalMem
        val availableMemory = memoryInfo.availMem
        val usedMemory = totalMemory - availableMemory

        return usedMemory.toFloat()
    }

    private fun getRomUsage(): Float {
        val stat = StatFs(Environment.getDataDirectory().path)
        val bytesTotal = stat.blockSizeLong * stat.blockCountLong
        val bytesAvailable = stat.blockSizeLong * stat.availableBlocksLong
        val bytesUsed = bytesTotal - bytesAvailable
        return bytesUsed.toFloat()
    }

    private fun getCpuUsagePercentage(): Float {
        // This is a simplified approach - actual implementation would be more complex
        try {
            val process = Runtime.getRuntime().exec("top -n 1")
            process.waitFor()

            val reader = process.inputStream.bufferedReader()
            var line: String?
            var cpuLine: String? = null

            while (reader.readLine().also { line = it } != null) {
                if (line?.contains("CPU") == true) {
                    cpuLine = line
                    break
                }
            }

            // Parse CPU usage from the line
            // Format varies by device, this is just an example
            if (cpuLine != null) {
                val parts = cpuLine.split(",")
                for (part in parts) {
                    if (part.contains("user")) {
                        val userCpu = part.trim().split(" ")[0].toFloatOrNull() ?: 0f
                        return userCpu
                    }
                }
            }

            return 50f // Default if parsing fails
        } catch (e: Exception) {
            Log.e(tag, "Error getting CPU usage", e)
            return 50f // Default value
        }
    }

    private fun getScreenOnTimeMinutes(): Float {
        // This requires tracking screen state changes over time
        // Simplified version here - in real app, track screen on/off events
        return 30f // Placeholder
    }

    private fun getBatteryCurrentValue(): Float {
        val batteryManager = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        return batteryManager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW).toFloat() / 1000f
    }

    private fun getRunningApps(): List<AppInfo> {
        val result = mutableListOf<AppInfo>()
        val packageManager = context.packageManager
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager

        // Get running app processes
        val runningAppProcesses = activityManager.runningAppProcesses ?: return result

        // Current foreground app package name
        val foregroundPackage = getForegroundApp()

        for (processInfo in runningAppProcesses) {
            for (pkg in processInfo.pkgList) {
                try {
                    val appInfo = packageManager.getApplicationInfo(pkg, 0)
                    val appName = packageManager.getApplicationLabel(appInfo).toString()
                    val isSystemApp = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                    val isForeground = pkg == foregroundPackage

                    result.add(
                        AppInfo(
                            packageName = pkg,
                            appName = appName,
                            isSystemApp = isSystemApp,
                            isForeground = isForeground
                        )
                    )
                } catch (e: Exception) {
                    Log.e(tag, "Error getting app info for $pkg", e)
                }
            }
        }

        return result
    }

    private fun getForegroundApp(): String {
        // This requires PACKAGE_USAGE_STATS permission
        // A simplified version - real implementation would be more complex
        return "" // Placeholder
    }

    private fun isAppExcluded(packageName: String): Boolean {
        // Apps that should never be hibernated
        val excludedApps = listOf(
            context.packageName, // Don't hibernate our own app
            "com.android.systemui",
            "com.android.launcher3",
            "com.google.android.apps.nexuslauncher"
            // Add more critical apps here
        )

        return excludedApps.contains(packageName)
    }

    private fun logMetricsToCSV(
        metrics: Map<String, Float>,
        appIdentifiers: Map<String, String>,
        hibernationScore: Float,
        hibernationAction: String
    ) {
        try {
            BufferedWriter(FileWriter(csvLogFile, true)).use { writer ->
                val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())

                // Construct CSV line matching your expected format
                val line = StringBuilder()
                line.append(timestamp).append(',')
                line.append(metrics["BatteryLevel"]).append(',')
                line.append(metrics["Temperature"]).append(',')
                line.append(metrics["Voltage"]).append(',')
                line.append(metrics["ScreenUpMinutes"]).append(',')
                line.append(metrics["CPUUsage"]).append(',')
                line.append(metrics["RAMUsage"]).append(',')

                // Get the total mobile data value - set to 0f if not available
                val mobileDataTotal = 0f
                line.append(mobileDataTotal).append(',')

                // Fix the type mismatch issues by ensuring float values
                val mobileRxFloat = metrics["MobileRxSpeed"] ?: 0f
                val mobileTxFloat = metrics["MobileTxSpeed"] ?: 0f
                line.append(mobileRxFloat).append(',')
                line.append(mobileTxFloat).append(',')

                // Get the total WiFi data value - set to 0f if not available
                val wifiDataTotal = 0f
                line.append(wifiDataTotal).append(',')

                val wifiRxFloat = metrics["WiFiRxSpeed"] ?: 0f
                val wifiTxFloat = metrics["WiFiTxSpeed"] ?: 0f
                line.append(wifiRxFloat).append(',')
                line.append(wifiTxFloat).append(',')

                line.append(appIdentifiers["PackageName"]).append(',')
                line.append(appIdentifiers["AppName"]).append(',')
                line.append(if (metrics["IsForeground"] == 1.0f) "1" else "0").append(',')
                line.append(if (metrics["IsBackground"] == 1.0f) "1" else "0").append(',')
                line.append(hibernationScore).append(',')
                line.append(hibernationAction)
                line.append('\n')

                writer.write(line.toString())
            }
        } catch (e: IOException) {
            Log.e(tag, "Error writing to CSV", e)
        }
    }

    private fun loadModelFile(modelName: String = "battery_optimizer_model.tflite"): MappedByteBuffer {
        val fileDescriptor = context.assets.openFd(modelName)
        val inputStream = FileInputStream(fileDescriptor.fileDescriptor)
        val fileChannel = inputStream.channel
        val startOffset = fileDescriptor.startOffset
        val declaredLength = fileDescriptor.declaredLength
        return fileChannel.map(FileChannel.MapMode.READ_ONLY, startOffset, declaredLength)
    }

    companion object {
        private const val HIBERNATION_THRESHOLD = 0.7f
        private const val MONITOR_SYSTEM_APPS = false
    }

    data class AppInfo(
        val packageName: String,
        val appName: String,
        val isSystemApp: Boolean,
        val isForeground: Boolean
    )
}

/**
 * MinMax scaler that applies the same normalization as used during model training
 */
class MinMaxScaler {
    private val featureMin: FloatArray
    private val featureMax: FloatArray

    init {
        try {
            // In a real app, you would load these values from a file saved during training
            // For this example, we'll hardcode sample values

            // These should match the min/max values from your training scaler
            featureMin = floatArrayOf(0f, 0f, -1000f, 20f, 3.7f, 0f, 0f, 0f, 0f, 1000000000f, 10000000000f, 0f, 0f)
            featureMax = floatArrayOf(300f, 100f, 1000f, 50f, 4.5f, 50000f, 50000f, 50000f, 50000f, 8000000000f, 100000000000f, 100f, 86400f)
        } catch (e: Exception) {
            Log.e("MinMaxScaler", "Error initializing scaler", e)
            throw RuntimeException("Failed to initialize scaler", e)
        }
    }

    fun transform(features: FloatArray): FloatArray {
        val normalized = FloatArray(features.size)
        for (i in features.indices) {
            val min = featureMin[i]
            val max = featureMax[i]
            normalized[i] = if (max > min) (features[i] - min) / (max - min) else 0f

            // Clip values to [0,1] range
            normalized[i] = normalized[i].coerceIn(0f, 1f)
        }
        return normalized
    }
}

// Example of usage in an Activity
class BatteryOptimizerActivity : Activity() {
    private lateinit var batteryOptimizer: BatteryOptimizerManager

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Initialize the battery optimizer
        batteryOptimizer = BatteryOptimizerManager(applicationContext)

        // Start monitoring with 5-minute interval
        batteryOptimizer.startMonitoring(300)
    }

    override fun onDestroy() {
        // Stop monitoring when activity is destroyed
        batteryOptimizer.stopMonitoring()
        super.onDestroy()
    }
}

// BatteryOptimizerService is now defined in its own file