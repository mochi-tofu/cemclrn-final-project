package com.cemclrn.wastesort

import android.graphics.Bitmap
import android.os.SystemClock
import org.tensorflow.lite.Interpreter
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Model output for one photo. probs are in labels.txt order. */
class Prediction(val labels: List<String>, val probs: FloatArray, val inferenceMs: Double) {
    val topIndex: Int get() = probs.indices.maxByOrNull { probs[it] } ?: 0
    val topLabel: String get() = labels[topIndex]
    val confidence: Float get() = probs[topIndex]
    fun topK(k: Int): List<Pair<String, Float>> =
        probs.indices.sortedByDescending { probs[it] }.take(k).map { labels[it] to probs[it] }
}

class BenchmarkResult(
    val warmupRuns: Int,
    val timedRuns: Int,
    val medianMs: Double,
    val meanMs: Double,
    val minMs: Double,
    val maxMs: Double,
)

/**
 * Runs the .tflite model with LiteRT.
 *
 * Matches how the model was trained (waste_segregation_training.ipynb):
 *  - input: 1 x 224 x 224 x 3 float32, raw RGB 0 to 255 (no normalization here;
 *    MobileNetV2 preprocess_input is inside the model)
 *  - resize: the whole photo is stretched to 224 x 224 (tf.image.resize), no crop
 *  - output: 8 softmax probabilities in labels.txt order
 *
 * Not thread-safe: call it from one thread only (MainActivity uses a single-thread dispatcher).
 */
class WasteClassifier(
    modelBuffer: ByteBuffer,
    val labels: List<String>,
    val numThreads: Int = 4,
) : Closeable {

    private val interpreter: Interpreter
    val loadTimeMs: Double
    private val input: ByteBuffer =
        ByteBuffer.allocateDirect(4 * SIZE * SIZE * 3).order(ByteOrder.nativeOrder())
    private val pixels = IntArray(SIZE * SIZE)

    init {
        val t0 = SystemClock.elapsedRealtimeNanos()
        interpreter = Interpreter(modelBuffer, Interpreter.Options().setNumThreads(numThreads))
        loadTimeMs = (SystemClock.elapsedRealtimeNanos() - t0) / 1e6

        val inShape = interpreter.getInputTensor(0).shape()
        val outShape = interpreter.getOutputTensor(0).shape()
        if (!inShape.contentEquals(intArrayOf(1, SIZE, SIZE, 3)) || outShape.last() != labels.size) {
            interpreter.close()
            throw IllegalArgumentException(
                "Model shape mismatch: input ${inShape.contentToString()}, " +
                    "output ${outShape.contentToString()}, labels.txt has ${labels.size} classes"
            )
        }
    }

    fun classify(bitmap: Bitmap): Prediction {
        fillInput(bitmap)
        val output = Array(1) { FloatArray(labels.size) }
        val t0 = SystemClock.elapsedRealtimeNanos()
        interpreter.run(input, output)
        val ms = (SystemClock.elapsedRealtimeNanos() - t0) / 1e6
        return Prediction(labels, output[0], ms)
    }

    /** Latency test from the plan: 10 warm-up runs, then 100 timed runs. */
    fun benchmark(bitmap: Bitmap, warmupRuns: Int = 10, timedRuns: Int = 100): BenchmarkResult {
        fillInput(bitmap)
        val output = Array(1) { FloatArray(labels.size) }
        repeat(warmupRuns) {
            input.rewind()
            interpreter.run(input, output)
        }
        val times = DoubleArray(timedRuns)
        for (i in 0 until timedRuns) {
            input.rewind()
            val t0 = SystemClock.elapsedRealtimeNanos()
            interpreter.run(input, output)
            times[i] = (SystemClock.elapsedRealtimeNanos() - t0) / 1e6
        }
        times.sort()
        val median = if (timedRuns % 2 == 1) times[timedRuns / 2]
        else (times[timedRuns / 2 - 1] + times[timedRuns / 2]) / 2
        return BenchmarkResult(warmupRuns, timedRuns, median, times.average(), times.first(), times.last())
    }

    /** Stretch to 224 x 224 and write raw 0..255 RGB floats into the input buffer. */
    private fun fillInput(bitmap: Bitmap) {
        val scaled = Bitmap.createScaledBitmap(bitmap, SIZE, SIZE, true)
        scaled.getPixels(pixels, 0, SIZE, 0, 0, SIZE, SIZE)
        if (scaled !== bitmap) scaled.recycle()
        input.rewind()
        for (p in pixels) {
            input.putFloat(((p shr 16) and 0xFF).toFloat()) // R
            input.putFloat(((p shr 8) and 0xFF).toFloat())  // G
            input.putFloat((p and 0xFF).toFloat())          // B
        }
        input.rewind()
    }

    override fun close() = interpreter.close()

    companion object {
        const val SIZE = 224
    }
}
