package com.example.batteryoptimizer

import android.app.AppOpsManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.os.Process
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.batteryoptimizer.ui.theme.BatteryOptimizerTheme

class MainActivity : ComponentActivity() {
    private val tag = "MainActivity"
    private lateinit var screenTimeReceiver: ScreenTimeReceiver
    private var isOptimizationRunning by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Check for usage stats permission
        if (!checkUsageStatsPermission()) {
            requestUsageStatsPermission()
        }

        setContent {
            BatteryOptimizerTheme {
                MainContent(
                    isRunning = isOptimizationRunning,
                    onStartOptimization = {
                        startCompleteOptimizationPipeline()
                    },
                    onStopOptimization = {
                        stopCompleteOptimizationPipeline()
                    },
                    onViewResults = {
                        viewOptimizationResults()
                    }
                )
            }
        }

        try {
            // Register screen receiver
            registerScreenReceiver()

            // Check if service should auto-start
            if (checkUsageStatsPermission()) {
                // Auto-start optimization if previously enabled
                val prefs = getSharedPreferences("battery_optimizer_prefs", Context.MODE_PRIVATE)
                val autoStart = prefs.getBoolean("auto_start", false)

                if (autoStart) {
                    startCompleteOptimizationPipeline()
                }
            }
        } catch (e: Exception) {
            Log.e(tag, "Error in onCreate: ${e.message}", e)
        }
    }

    /**
     * Start complete optimization pipeline
     */
    private fun startCompleteOptimizationPipeline() {
        try {
            if (!checkUsageStatsPermission()) {
                Toast.makeText(this, "Please grant usage stats permission first",
                    Toast.LENGTH_LONG).show()
                requestUsageStatsPermission()
                return
            }

            Log.d(tag, "=".repeat(70))
            Log.d(tag, "STARTING COMPLETE BATTERY OPTIMIZATION PIPELINE")
            Log.d(tag, "=".repeat(70))

            // 1. Start Data Collection (BatteryLogWorker)
            BatteryLogWorkerSetup.setupPeriodicWorker(applicationContext)
            Log.d(tag, "✓ Data Collection Layer: STARTED")

            // 2. Start BatteryOptimizerService (integrates all components)
            val serviceIntent = Intent(applicationContext, BatteryOptimizerService::class.java)
            startService(serviceIntent)
            Log.d(tag, "✓ Battery Optimizer Service: STARTED")
            Log.d(tag, "✓ Real-Time Streamer: MONITORING")
            Log.d(tag, "✓ DDPG Inference Engine: READY")
            Log.d(tag, "✓ Policy Manager: READY")
            Log.d(tag, "✓ Feedback Loop: READY")

            isOptimizationRunning = true

            // Save preference
            val prefs = getSharedPreferences("battery_optimizer_prefs", Context.MODE_PRIVATE)
            prefs.edit().putBoolean("auto_start", true).apply()

            Toast.makeText(this, "Battery Optimization Started", Toast.LENGTH_SHORT).show()

            Log.d(tag, "=".repeat(70))
            Log.d(tag, "PIPELINE ACTIVE - Monitoring battery usage...")
            Log.d(tag, "=".repeat(70))

        } catch (e: Exception) {
            Log.e(tag, "Error starting optimization: ${e.message}", e)
            Toast.makeText(this, "Error starting optimization: ${e.message}",
                Toast.LENGTH_LONG).show()
        }
    }

    /**
     * Stop complete optimization pipeline
     */
    private fun stopCompleteOptimizationPipeline() {
        try {
            Log.d(tag, "Stopping Battery Optimization Pipeline...")

            // Stop service
            val serviceIntent = Intent(applicationContext, BatteryOptimizerService::class.java)
            stopService(serviceIntent)

            // Stop workers
            BatteryLogWorkerSetup.stopAllWorkers(applicationContext)

            isOptimizationRunning = false

            // Save preference
            val prefs = getSharedPreferences("battery_optimizer_prefs", Context.MODE_PRIVATE)
            prefs.edit().putBoolean("auto_start", false).apply()

            Toast.makeText(this, "Battery Optimization Stopped", Toast.LENGTH_SHORT).show()

            Log.d(tag, "Pipeline stopped successfully")

        } catch (e: Exception) {
            Log.e(tag, "Error stopping optimization: ${e.message}", e)
        }
    }

    /**
     * View optimization results
     */
    private fun viewOptimizationResults() {
        try {
            val resultsDir = getExternalFilesDir(null)?.let {
                java.io.File(it, "Android/data/com.example.batteryoptimizer/results")
            }

            if (resultsDir != null && resultsDir.exists()) {
                val resultFiles = resultsDir.listFiles()
                
                if (resultFiles != null && resultFiles.isNotEmpty()) {
                    Toast.makeText(this, "Found ${resultFiles.size} result files", Toast.LENGTH_SHORT).show()
                    Log.d(tag, "Result files found: ${resultFiles.map { it.name }}")
                } else {
                    Toast.makeText(this, "No result files found", Toast.LENGTH_SHORT).show()
                }
            } else {
                Toast.makeText(this, "Results directory not found", Toast.LENGTH_SHORT).show()
            }
        } catch (e: Exception) {
            Log.e(tag, "Error viewing results: ${e.message}", e)
            Toast.makeText(this, "Error viewing results: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    /**
     * Check if usage stats permission is granted
     */
    private fun checkUsageStatsPermission(): Boolean {
        return try {
            val appOpsManager = getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
            val mode = appOpsManager.checkOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                packageName
            )
            mode == AppOpsManager.MODE_ALLOWED
        } catch (e: Exception) {
            Log.e(tag, "Error checking usage stats permission: ${e.message}", e)
            false
        }
    }

    /**
     * Request usage stats permission from user
     */
    private fun requestUsageStatsPermission() {
        try {
            val intent = Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)
            startActivity(intent)
            Toast.makeText(this, "Please enable 'Usage access' for this app", Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            Log.e(tag, "Error requesting usage stats permission: ${e.message}", e)
            Toast.makeText(this, "Error opening settings: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    /**
     * Register screen on/off receiver
     */
    private fun registerScreenReceiver() {
        try {
            screenTimeReceiver = ScreenTimeReceiver()
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
            }
            registerReceiver(screenTimeReceiver, filter)
            Log.d(tag, "Screen receiver registered")
        } catch (e: Exception) {
            Log.e(tag, "Error registering screen receiver: ${e.message}", e)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        try {
            unregisterReceiver(screenTimeReceiver)
        } catch (e: Exception) {
            Log.e(tag, "Error unregistering receiver: ${e.message}", e)
        }
    }
}

/**
 * Main UI Content
 */
@Composable
fun MainContent(
    isRunning: Boolean,
    onStartOptimization: () -> Unit,
    onStopOptimization: () -> Unit,
    onViewResults: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Text(
                text = "Battery Optimizer",
                style = MaterialTheme.typography.headlineLarge,
                modifier = Modifier.padding(bottom = 32.dp)
            )

            Text(
                text = if (isRunning) "Optimization Active" else "Optimization Stopped",
                style = MaterialTheme.typography.bodyLarge,
                color = if (isRunning) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(bottom = 24.dp)
            )

            Button(
                onClick = if (isRunning) onStopOptimization else onStartOptimization,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp)
            ) {
                Text(if (isRunning) "Stop Optimization" else "Start Optimization")
            }

            Button(
                onClick = onViewResults,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp)
            ) {
                Text("View Results")
            }
        }
    }
}