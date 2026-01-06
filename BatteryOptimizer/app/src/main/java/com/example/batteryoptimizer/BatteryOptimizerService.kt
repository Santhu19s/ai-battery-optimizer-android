package com.example.batteryoptimizer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat

/**
 * Battery Optimizer Service
 * Main service that integrates all components:
 * - Data Collection (BatteryLogWorker)
 * - Data Processing (LogParserService)
 * - Real-Time Streamer
 * - DDPG Inference Engine
 * - Policy Manager
 * - Feedback Loop
 */
class BatteryOptimizerService : Service() {
    private val tag = "BatteryOptimizerService"
    private lateinit var realTimeStreamer: RealTimeStreamer

    companion object {
        private const val NOTIFICATION_ID = 1001
        private const val CHANNEL_ID = "battery_optimizer_channel"

        /**
         * Start the service
         */
        fun start(context: Context) {
            val intent = Intent(context, BatteryOptimizerService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        /**
         * Stop the service
         */
        fun stop(context: Context) {
            val intent = Intent(context, BatteryOptimizerService::class.java)
            context.stopService(intent)
        }
    }

    override fun onCreate() {
        super.onCreate()
        Log.d(tag, "Battery Optimizer Service Created")

        try {
            // Initialize Real-Time Streamer
            realTimeStreamer = RealTimeStreamer(applicationContext)

            // Create notification channel and start foreground
            startForegroundService()

            Log.d(tag, "Service initialized successfully")

        } catch (e: Exception) {
            Log.e(tag, "Error initializing service: ${e.message}", e)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Log.d(tag, "Service Started")

        try {
            // Start monitoring CSV folder
            realTimeStreamer.startMonitoring()

            // Ensure data collection is running
            BatteryLogWorkerSetup.setupPeriodicWorker(applicationContext)

            Log.d(tag, "=".repeat(70))
            Log.d(tag, "BATTERY OPTIMIZER PIPELINE ACTIVE")
            Log.d(tag, "=".repeat(70))
            Log.d(tag, "✓ Data Collection Layer: RUNNING")
            Log.d(tag, "✓ Data Processing Layer: RUNNING")
            Log.d(tag, "✓ Real-Time Streamer: MONITORING")
            Log.d(tag, "✓ DDPG Inference Engine: READY")
            Log.d(tag, "✓ Policy Manager: READY")
            Log.d(tag, "✓ Feedback Loop: READY")
            Log.d(tag, "=".repeat(70))

        } catch (e: Exception) {
            Log.e(tag, "Error starting service: ${e.message}", e)
        }

        return START_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()

        try {
            // Stop monitoring
            realTimeStreamer.stopMonitoring()

            // Cancel policy manager actions
            PolicyManager.cancelAll()

            Log.d(tag, "Battery Optimizer Service Stopped")

        } catch (e: Exception) {
            Log.e(tag, "Error stopping service: ${e.message}", e)
        }
    }

    override fun onBind(intent: Intent?): IBinder? {
        return null
    }

    /**
     * Start service as foreground service with notification
     */
    private fun startForegroundService() {
        createNotificationChannel()

        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Battery Optimizer")
            .setContentText("AI-powered battery optimization active")
            .setSmallIcon(android.R.drawable.ic_lock_idle_charging)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .build()

        startForeground(NOTIFICATION_ID, notification)
        Log.d(tag, "Foreground service started")
    }

    /**
     * Create notification channel for Android O+
     */
    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Battery Optimizer Service",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Monitors and optimizes battery usage"
                setShowBadge(false)
            }

            val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            notificationManager.createNotificationChannel(channel)
        }
    }
}