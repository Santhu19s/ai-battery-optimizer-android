package com.example.batteryoptimizer

import android.content.Context
import android.util.Log
import androidx.work.*
import java.util.concurrent.TimeUnit

/**
 * Helper class to set up the BatteryLogWorker
 * This should be called from your Application class or MainActivity
 */
object BatteryLogWorkerSetup {
    private const val TAG = "BatteryLogWorkerSetup"
    private const val WORKER_TAG = "battery_log_worker"
    private const val BACKUP_WORKER_TAG = "battery_log_worker_backup"
    private const val WORKER_NAME = "BatteryLoggerWork"
    private const val BACKUP_WORKER_NAME = "BatteryLoggerWork_backup"

    /**
     * Sets up the BatteryLogWorker to run continuously
     * Uses UNIQUE work requests to prevent duplicate workers
     */
    fun setupPeriodicWorker(context: Context) {
        try {
            Log.d(TAG, "Setting up BatteryLogWorker")

            // IMPORTANT: Cancel all existing workers and wait for completion
            val workManager = WorkManager.getInstance(context)

            // Cancel all workers with both tags
            workManager.cancelAllWorkByTag(WORKER_TAG)
            workManager.cancelAllWorkByTag(BACKUP_WORKER_TAG)
            workManager.cancelUniqueWork(WORKER_NAME)
            workManager.cancelUniqueWork(BACKUP_WORKER_NAME)

            // Add a small delay to ensure cancellation completes
            Thread.sleep(500)

            // Set up constraints
            val constraints = Constraints.Builder()
                .setRequiresBatteryNotLow(false) // Changed to false to ensure it runs
                .build()

            // Use periodic worker (runs every 15 minutes minimum)
            val periodicRequest = PeriodicWorkRequestBuilder<BatteryLogWorker>(
                15, TimeUnit.MINUTES,  // Minimum interval
                5, TimeUnit.MINUTES    // Flex interval
            )
                .setConstraints(constraints)
                .addTag(BACKUP_WORKER_TAG)
                .build()

            // Use REPLACE policy to ensure only one instance
            workManager.enqueueUniquePeriodicWork(
                BACKUP_WORKER_NAME,
                ExistingPeriodicWorkPolicy.REPLACE,
                periodicRequest
            )

            Log.d(TAG, "BatteryLogWorker setup complete")

        } catch (e: Exception) {
            Log.e(TAG, "Error setting up BatteryLogWorker: ${e.message}", e)
        }
    }

    /**
     * Schedules an immediate run of the BatteryLogWorker
     * Checks if a worker is already running to avoid duplicates
     */
    fun scheduleImmediateRunIfNeeded(context: Context) {
        try {
            val workManager = WorkManager.getInstance(context)

            // Create one-time work request
            val oneTimeRequest = OneTimeWorkRequestBuilder<BatteryLogWorker>()
                .addTag(WORKER_TAG)
                .build()

            // Use KEEP policy to avoid starting if one is already running
            workManager.enqueueUniqueWork(
                "${WORKER_NAME}_immediate",
                ExistingWorkPolicy.KEEP,
                oneTimeRequest
            )

            Log.d(TAG, "Scheduled immediate BatteryLogWorker run (if not already running)")
        } catch (e: Exception) {
            Log.e(TAG, "Error scheduling immediate BatteryLogWorker run: ${e.message}", e)
        }
    }

    /**
     * Stops all battery logging workers
     */
    fun stopAllWorkers(context: Context) {
        try {
            val workManager = WorkManager.getInstance(context)

            // Cancel by tag
            workManager.cancelAllWorkByTag(WORKER_TAG)
            workManager.cancelAllWorkByTag(BACKUP_WORKER_TAG)

            // Cancel by unique name
            workManager.cancelUniqueWork(WORKER_NAME)
            workManager.cancelUniqueWork(BACKUP_WORKER_NAME)
            workManager.cancelUniqueWork("${WORKER_NAME}_immediate")

            Log.d(TAG, "All BatteryLogWorker instances stopped")
        } catch (e: Exception) {
            Log.e(TAG, "Error stopping BatteryLogWorkers: ${e.message}", e)
        }
    }

    /**
     * Check current worker status for debugging
     */
    fun checkWorkerStatus(context: Context) {
        try {
            val workManager = WorkManager.getInstance(context)

            val workInfos = workManager.getWorkInfosByTag(WORKER_TAG).get()
            Log.d(TAG, "Current workers with tag $WORKER_TAG: ${workInfos.size}")
            workInfos.forEach { workInfo ->
                Log.d(TAG, "  Worker ID: ${workInfo.id}, State: ${workInfo.state}")
            }

            val backupWorkInfos = workManager.getWorkInfosByTag(BACKUP_WORKER_TAG).get()
            Log.d(TAG, "Current backup workers with tag $BACKUP_WORKER_TAG: ${backupWorkInfos.size}")
            backupWorkInfos.forEach { workInfo ->
                Log.d(TAG, "  Backup Worker ID: ${workInfo.id}, State: ${workInfo.state}")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error checking worker status: ${e.message}", e)
        }
    }
}