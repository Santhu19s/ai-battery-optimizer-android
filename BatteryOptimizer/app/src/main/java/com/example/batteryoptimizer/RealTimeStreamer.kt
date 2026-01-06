package com.example.batteryoptimizer

import android.content.Context
import android.os.FileObserver
import android.util.Log
import java.io.File
import java.io.BufferedReader
import java.io.FileReader
import kotlinx.coroutines.*

/**
 * Real-Time Streamer
 * Monitors CSV folder for new files and triggers DDPG model inference
 */
class RealTimeStreamer(private val context: Context) {
    private val tag = "RealTimeStreamer"
    private var fileObserver: FileObserver? = null
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    // Paths
    private val csvLogsDir = File(context.getExternalFilesDir(null),
        "Android/data/com.example.batteryoptimizer/csv_logs")
    private val resultsDir = File(context.getExternalFilesDir(null),
        "Android/data/com.example.batteryoptimizer/results")

    // DDPG Model inference engine
    private lateinit var ddpgInference: DDPGInferenceEngine

    init {
        // Ensure directories exist
        if (!csvLogsDir.exists()) csvLogsDir.mkdirs()
        if (!resultsDir.exists()) resultsDir.mkdirs()

        // Initialize DDPG model
        try {
            ddpgInference = DDPGInferenceEngine(context)
            Log.d(tag, "DDPG Inference Engine initialized successfully")
        } catch (e: Exception) {
            Log.e(tag, "Failed to initialize DDPG engine: ${e.message}", e)
        }
    }

    /**
     * Start monitoring CSV folder for new files
     */
    fun startMonitoring() {
        try {
            Log.d(tag, "Starting Real-Time Streamer monitoring on: ${csvLogsDir.absolutePath}")

            fileObserver = object : FileObserver(csvLogsDir.absolutePath, CREATE or CLOSE_WRITE) {
                override fun onEvent(event: Int, path: String?) {
                    if (path == null) return

                    when (event) {
                        CREATE, CLOSE_WRITE -> {
                            if (path.endsWith(".csv")) {
                                Log.d(tag, "New CSV file detected: $path")
                                scope.launch {
                                    processNewCsvFile(File(csvLogsDir, path))
                                }
                            }
                        }
                    }
                }
            }

            fileObserver?.startWatching()
            Log.d(tag, "File observer started successfully")

            // Process any existing CSV files on startup
            processExistingFiles()

        } catch (e: Exception) {
            Log.e(tag, "Error starting monitoring: ${e.message}", e)
        }
    }

    /**
     * Stop monitoring
     */
    fun stopMonitoring() {
        try {
            fileObserver?.stopWatching()
            scope.cancel()
            ddpgInference.close()
            Log.d(tag, "Real-Time Streamer stopped")
        } catch (e: Exception) {
            Log.e(tag, "Error stopping monitoring: ${e.message}", e)
        }
    }

    /**
     * Process existing CSV files in the folder
     */
    private fun processExistingFiles() {
        try {
            val existingFiles = csvLogsDir.listFiles { file ->
                file.isFile && file.extension == "csv"
            }?.sortedByDescending { it.lastModified() }

            if (existingFiles != null && existingFiles.isNotEmpty()) {
                Log.d(tag, "Found ${existingFiles.size} existing CSV files to process")

                // Process only the latest file to avoid duplicate processing
                scope.launch {
                    processNewCsvFile(existingFiles.first())
                }
            }
        } catch (e: Exception) {
            Log.e(tag, "Error processing existing files: ${e.message}", e)
        }
    }

    /**
     * Process a new CSV file - extract features and run inference
     */
    private suspend fun processNewCsvFile(csvFile: File) {
        withContext(Dispatchers.IO) {
            try {
                Log.d(tag, "Processing CSV file: ${csvFile.name}")

                // Read and parse CSV
                val appRecords = parseCsvFile(csvFile)

                if (appRecords.isEmpty()) {
                    Log.w(tag, "No valid records found in CSV file")
                    return@withContext
                }

                Log.d(tag, "Extracted ${appRecords.size} app records from CSV")

                // Run inference for each app
                val results = mutableListOf<HibernationResult>()

                for (record in appRecords) {
                    try {
                        val hibernationScore = ddpgInference.predict(record.features)
                        val action = if (hibernationScore > 0.5) "Hibernate" else "Keep Active"

                        results.add(
                            HibernationResult(
                                timestamp = record.timestamp,
                                packageName = record.packageName,
                                appName = record.appName,
                                hibernationScore = hibernationScore,
                                action = action,
                                features = record.features
                            )
                        )

                        Log.d(tag, "Predicted for ${record.appName}: $action (score: $hibernationScore)")

                    } catch (e: Exception) {
                        Log.e(tag, "Error predicting for ${record.packageName}: ${e.message}")
                    }
                }

                // Save results to CSV
                if (results.isNotEmpty()) {
                    saveResults(results, csvFile.nameWithoutExtension)

                    // Trigger Policy Manager to execute actions
                    PolicyManager.executeHibernationActions(context, results)
                }

            } catch (e: Exception) {
                Log.e(tag, "Error processing CSV file: ${e.message}", e)
            }
        }
    }

    /**
     * Parse CSV file and extract app records with features
     */
    private fun parseCsvFile(csvFile: File): List<AppRecord> {
        val records = mutableListOf<AppRecord>()

        try {
            BufferedReader(FileReader(csvFile)).use { reader ->
                // Read header
                val header = reader.readLine()?.split(",") ?: return emptyList()

                // Read data lines
                var line: String?
                while (reader.readLine().also { line = it } != null) {
                    try {
                        val values = line!!.split(",")
                        if (values.size < header.size) continue

                        // Extract features matching DDPG model input
                        val features = extractFeatures(header, values)
                        val packageName = values[getColumnIndex(header, "PackageName")]
                        val appName = values[getColumnIndex(header, "AppName")]
                        val timestamp = values[getColumnIndex(header, "DateTime")]

                        records.add(
                            AppRecord(
                                timestamp = timestamp,
                                packageName = packageName,
                                appName = appName,
                                features = features
                            )
                        )

                    } catch (e: Exception) {
                        Log.w(tag, "Error parsing line: ${e.message}")
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(tag, "Error reading CSV file: ${e.message}", e)
        }

        return records
    }

    /**
     * Extract features from CSV row matching DDPG model training features
     * Features: drain_rate, avg_cpu, avg_battery_current, avg_battery_power,
     *           total_time_min, power_per_minute, current_cpu_ratio,
     *           efficiency, power_cpu_product, total_drop
     */
    private fun extractFeatures(header: List<String>, values: List<String>): FloatArray {
        // Calculate derived features
        val cpuUsage = getFloatValue(header, values, "CPUUsage", 0f)
        val batteryCurrent = getFloatValue(header, values, "BatteryCurrent", 0f)
        val batteryPower = getFloatValue(header, values, "BatteryPower", 0f)
        val screenTime = getFloatValue(header, values, "ScreenUpMinutes", 0f)
        val batteryDrop = getFloatValue(header, values, "BatteryDrop", 0f)
        
        // Calculate drain rate (battery drop per minute)
        val drainRate = if (screenTime > 0) batteryDrop / screenTime else 0f
        
        // Calculate power per minute
        val powerPerMinute = if (screenTime > 0) batteryPower * (batteryDrop / screenTime) else 0f
        
        // Calculate current CPU ratio
        val currentCpuRatio = if (cpuUsage > 0) batteryCurrent / cpuUsage else 0f
        
        // Calculate efficiency
        val efficiency = if (screenTime > 0) batteryDrop / screenTime else 0f
        
        // Calculate power CPU product
        val powerCpuProduct = batteryPower * cpuUsage

        return floatArrayOf(
            drainRate,              // drain_rate
            cpuUsage,               // avg_cpu
            batteryCurrent,         // avg_battery_current
            batteryPower,           // avg_battery_power
            screenTime,             // total_time_min
            powerPerMinute,         // power_per_minute
            currentCpuRatio,        // current_cpu_ratio
            efficiency,             // efficiency
            powerCpuProduct,        // power_cpu_product
            batteryDrop             // total_drop
        )
    }

    private fun getColumnIndex(header: List<String>, columnName: String): Int {
        return header.indexOfFirst { it.trim().equals(columnName, ignoreCase = true) }
            .takeIf { it >= 0 } ?: 0
    }

    private fun getFloatValue(header: List<String>, values: List<String>,
                              columnName: String, default: Float): Float {
        val index = getColumnIndex(header, columnName)
        if (index < 0 || index >= values.size) return default

        return try {
            val value = values[index].trim()
            // Remove % or other units
            value.replace("%", "")
                .replace("°C", "")
                .replace("V", "")
                .toFloatOrNull() ?: default
        } catch (e: Exception) {
            default
        }
    }

    /**
     * Save inference results to CSV file
     */
    private fun saveResults(results: List<HibernationResult>, originalFileName: String) {
        try {
            val timestamp = System.currentTimeMillis()
            val resultFile = File(resultsDir, "results_${originalFileName}_$timestamp.csv")

            resultFile.bufferedWriter().use { writer ->
                // Write header
                writer.write("DateTime,PackageName,AppName,HibernationScore,Action," +
                        "BatteryLevel,Temperature,Voltage,ScreenUpMinutes,CPUUsage,RAMUsage," +
                        "MobileRxSpeed,MobileTxSpeed,WiFiRxSpeed,WiFiTxSpeed," +
                        "IsForeground,IsBackground\n")

                // Write data
                for (result in results) {
                    val features = result.features
                    writer.write(
                        "${result.timestamp},${result.packageName},${result.appName}," +
                                "${result.hibernationScore},${result.action}," +
                                "${features.joinToString(",")}\n"
                    )
                }
            }

            Log.d(tag, "Results saved to: ${resultFile.absolutePath}")
            Log.d(tag, "Total apps analyzed: ${results.size}")
            Log.d(tag, "Apps to hibernate: ${results.count { it.action == "Hibernate" }}")

        } catch (e: Exception) {
            Log.e(tag, "Error saving results: ${e.message}", e)
        }
    }

    /**
     * Data classes
     */
    data class AppRecord(
        val timestamp: String,
        val packageName: String,
        val appName: String,
        val features: FloatArray
    )

    data class HibernationResult(
        val timestamp: String,
        val packageName: String,
        val appName: String,
        val hibernationScore: Float,
        val action: String,
        val features: FloatArray
    )
}