package com.example.batteryoptimizer

import android.app.job.JobParameters
import android.app.job.JobService
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.*

class LogParserService : JobService() {

    override fun onStartJob(params: JobParameters?): Boolean {
        Thread {
            try {
                val logsDir = File(applicationContext.getExternalFilesDir(null), "Android/data/com.example.batteryoptimizer/logs")
                val csvDir = File(applicationContext.getExternalFilesDir(null), "Android/data/com.example.batteryoptimizer/csv_logs")
                if (!csvDir.exists()) csvDir.mkdirs()

                val txtFiles = logsDir.listFiles { f -> f.extension == "txt" }
                    ?.sortedByDescending { it.lastModified() } ?: emptyList()

                if (txtFiles.isNotEmpty()) {
                    val latestTxt = txtFiles.first()
                    // 1) copy to CSV
                    val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
                    val csvFile = File(csvDir, "battery_logs_$timestamp.csv")
                    FileInputStream(latestTxt).use { inp ->
                        FileOutputStream(csvFile).use { out -> inp.copyTo(out) }
                    }

                    // 2) feature‐extract
//                    val extracted = FeatureExtractor.extractImportantFeatures(applicationContext, csvFile)
                    // 3) stream into model
//                    RealTimeStreamer.streamToModel(extracted)
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
            jobFinished(params, false)
        }.start()
        return true
    }

    override fun onStopJob(params: JobParameters?) = false
}
