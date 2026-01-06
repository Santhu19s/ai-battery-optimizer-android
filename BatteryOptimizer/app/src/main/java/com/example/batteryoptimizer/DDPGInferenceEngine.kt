package com.example.batteryoptimizer

import android.content.Context
import android.util.Log
import org.tensorflow.lite.Interpreter
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel

/**
 * DDPG Inference Engine
 * Loads the TensorFlow Lite model and performs inference
 */
class DDPGInferenceEngine(private val context: Context) {
    private val tag = "DDPGInferenceEngine"
    private var interpreter: Interpreter? = null
    private val featureScaler: FeatureScaler

    // Model configuration - Updated to match Python DDPG model
    private val inputSize = 10  // Matches the 10 features from Python training
    private val outputSize = 1  // Hibernation probability output

    init {
        try {
            // Load TFLite model
            val modelFile = loadModelFile("battery_optimizer_ddpg.tflite")
            interpreter = Interpreter(modelFile)

            Log.d(tag, "DDPG TFLite model loaded successfully")
            Log.d(tag, "Input tensor shape: ${interpreter?.getInputTensor(0)?.shape()?.contentToString()}")
            Log.d(tag, "Output tensor shape: ${interpreter?.getOutputTensor(0)?.shape()?.contentToString()}")

            // Initialize feature scaler
            featureScaler = FeatureScaler()

        } catch (e: Exception) {
            Log.e(tag, "Error initializing DDPG Inference Engine: ${e.message}", e)
            throw RuntimeException("Failed to load DDPG model", e)
        }
    }

    /**
     * Predict hibernation score for given features
     * @param features Raw feature values
     * @return Hibernation probability [0, 1]
     */
    fun predict(features: FloatArray): Float {
        try {
            // Validate input
            if (features.size != inputSize) {
                Log.w(tag, "Feature size mismatch. Expected: $inputSize, Got: ${features.size}")
                // Pad or truncate features
                val adjustedFeatures = FloatArray(inputSize) { i ->
                    if (i < features.size) features[i] else 0f
                }
                return predictInternal(adjustedFeatures)
            }

            return predictInternal(features)

        } catch (e: Exception) {
            Log.e(tag, "Error during prediction: ${e.message}", e)
            return 0f
        }
    }

    private fun predictInternal(features: FloatArray): Float {
        // Normalize features
        val normalizedFeatures = featureScaler.normalize(features)

        // Prepare input buffer
        val inputBuffer = ByteBuffer.allocateDirect(inputSize * 4)
        inputBuffer.order(ByteOrder.nativeOrder())

        normalizedFeatures.forEach { value ->
            inputBuffer.putFloat(value)
        }
        inputBuffer.rewind()

        // Prepare output buffer
        val outputBuffer = ByteBuffer.allocateDirect(outputSize * 4)
        outputBuffer.order(ByteOrder.nativeOrder())

        // Run inference
        interpreter?.run(inputBuffer, outputBuffer)

        // Get result
        outputBuffer.rewind()
        val hibernationScore = outputBuffer.float

        // Clip to [0, 1] range
        return hibernationScore.coerceIn(0f, 1f)
    }

    /**
     * Batch prediction for multiple apps
     */
    fun predictBatch(featuresList: List<FloatArray>): List<Float> {
        return featuresList.map { features ->
            predict(features)
        }
    }

    /**
     * Create features from Android system data for DDPG prediction
     * @param appData App-specific data from Android system
     * @return Feature array matching Python training format
     */
    fun createFeaturesFromAppData(appData: AppBatteryData): FloatArray {
        return floatArrayOf(
            appData.drainRate,                    // drain_rate
            appData.avgCpu,                       // avg_cpu
            appData.avgBatteryCurrent,            // avg_battery_current
            appData.avgBatteryPower,              // avg_battery_power
            appData.totalTimeMin,                 // total_time_min
            appData.powerPerMinute,               // power_per_minute
            appData.currentCpuRatio,              // current_cpu_ratio
            appData.efficiency,                   // efficiency
            appData.powerCpuProduct,              // power_cpu_product
            appData.totalDrop                     // total_drop
        )
    }

    /**
     * Load TFLite model from assets
     */
    private fun loadModelFile(modelName: String): MappedByteBuffer {
        val fileDescriptor = context.assets.openFd(modelName)
        val inputStream = FileInputStream(fileDescriptor.fileDescriptor)
        val fileChannel = inputStream.channel
        val startOffset = fileDescriptor.startOffset
        val declaredLength = fileDescriptor.declaredLength
        return fileChannel.map(FileChannel.MapMode.READ_ONLY, startOffset, declaredLength)
    }

    /**
     * Close interpreter and free resources
     */
    fun close() {
        try {
            interpreter?.close()
            interpreter = null
            Log.d(tag, "DDPG Inference Engine closed")
        } catch (e: Exception) {
            Log.e(tag, "Error closing interpreter: ${e.message}", e)
        }
    }
}

/**
 * Feature Scaler - Normalizes input features to [0, 1] range
 * Uses Min-Max scaling matching the Python training scaler
 */
class FeatureScaler {
    private val tag = "FeatureScaler"

    // Min-Max values from Python DDPG training (10 features)
    // Features: drain_rate, avg_cpu, avg_battery_current, avg_battery_power,
    //           total_time_min, power_per_minute, current_cpu_ratio,
    //           efficiency, power_cpu_product, total_drop
    private val featureRanges = listOf(
        Pair(0f, 1f),        // drain_rate (normalized)
        Pair(0f, 100f),      // avg_cpu (0-100%)
        Pair(-1000f, 0f),    // avg_battery_current (negative values)
        Pair(-1000f, 0f),    // avg_battery_power (negative values)
        Pair(0f, 1000f),     // total_time_min (0-1000 min)
        Pair(0f, 1000f),     // power_per_minute (calculated)
        Pair(0f, 100f),      // current_cpu_ratio (calculated)
        Pair(0f, 10f),       // efficiency (calculated)
        Pair(0f, 10000f),    // power_cpu_product (calculated)
        Pair(0f, 100f)       // total_drop (0-100%)
    )

    init {
        Log.d(tag, "FeatureScaler initialized with ${featureRanges.size} feature ranges")
    }

    /**
     * Normalize features using Min-Max scaling
     */
    fun normalize(features: FloatArray): FloatArray {
        val normalized = FloatArray(features.size)

        for (i in features.indices) {
            if (i < featureRanges.size) {
                val (min, max) = featureRanges[i]
                normalized[i] = if (max > min) {
                    ((features[i] - min) / (max - min)).coerceIn(0f, 1f)
                } else {
                    0f
                }
            } else {
                normalized[i] = features[i].coerceIn(0f, 1f)
            }
        }

        return normalized
    }

    /**
     * Denormalize features back to original scale
     */
    fun denormalize(normalizedFeatures: FloatArray): FloatArray {
        val denormalized = FloatArray(normalizedFeatures.size)

        for (i in normalizedFeatures.indices) {
            if (i < featureRanges.size) {
                val (min, max) = featureRanges[i]
                denormalized[i] = normalizedFeatures[i] * (max - min) + min
            } else {
                denormalized[i] = normalizedFeatures[i]
            }
        }

        return denormalized
    }
}

/**
 * Data class for app battery information
 * Matches the features used in Python DDPG training
 */
data class AppBatteryData(
    val drainRate: Float,           // drain_rate
    val avgCpu: Float,              // avg_cpu
    val avgBatteryCurrent: Float,   // avg_battery_current
    val avgBatteryPower: Float,     // avg_battery_power
    val totalTimeMin: Float,        // total_time_min
    val powerPerMinute: Float,      // power_per_minute
    val currentCpuRatio: Float,     // current_cpu_ratio
    val efficiency: Float,          // efficiency
    val powerCpuProduct: Float,     // power_cpu_product
    val totalDrop: Float            // total_drop
)