package com.cemclrn.wastesort

import android.content.Context
import java.io.File
import java.io.FileNotFoundException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/**
 * Keeps track of which model file the app uses.
 *  - v1 ships inside the app (assets/model_v1_int8.tflite).
 *  - Newer versions are downloaded from the server into the app's private storage.
 *  - The previous model is kept so the app can roll back.
 */
class ModelStore(private val context: Context) {

    class ModelInfo(val version: String, val file: File?) {
        val isBundled: Boolean get() = file == null
    }

    private val prefs = context.getSharedPreferences("models", Context.MODE_PRIVATE)
    private val dir = File(context.filesDir, "models").apply { mkdirs() }

    val current: ModelInfo
        get() = info(prefs.getString(KEY_CUR_VERSION, null), prefs.getString(KEY_CUR_PATH, null))
            ?: ModelInfo(BUNDLED_VERSION, null)

    val previous: ModelInfo?
        get() = info(prefs.getString(KEY_PREV_VERSION, null), prefs.getString(KEY_PREV_PATH, null))

    /** path "" means the bundled model. */
    private fun info(version: String?, path: String?): ModelInfo? {
        if (version == null || path == null) return null
        if (path.isEmpty()) return ModelInfo(version, null)
        val f = File(path)
        return if (f.exists()) ModelInfo(version, f) else null
    }

    fun loadBuffer(model: ModelInfo = current): ByteBuffer {
        val bytes = model.file?.readBytes()
            ?: try {
                context.assets.open(BUNDLED_ASSET).use { it.readBytes() }
            } catch (e: FileNotFoundException) {
                throw FileNotFoundException(
                    "No model found. Put $BUNDLED_ASSET in app/src/main/assets, " +
                        "or set the server URL and tap Check update."
                )
            }
        return ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).apply {
            put(bytes)
            rewind()
        }
    }

    /** Saves a verified download as the current model; the old current becomes previous. */
    fun install(version: String, bytes: ByteArray) {
        val target = File(dir, "model_$version.tflite")
        val tmp = File(dir, "download.tmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(target)) {
            target.writeBytes(bytes)
            tmp.delete()
        }
        val old = current
        prefs.edit()
            .putString(KEY_PREV_VERSION, old.version)
            .putString(KEY_PREV_PATH, old.file?.absolutePath ?: "")
            .putString(KEY_CUR_VERSION, version)
            .putString(KEY_CUR_PATH, target.absolutePath)
            .apply()
        cleanup()
    }

    /** Swaps current and previous. Returns false if there is no previous model. */
    fun rollback(): Boolean {
        val prev = previous ?: return false
        val cur = current
        prefs.edit()
            .putString(KEY_CUR_VERSION, prev.version)
            .putString(KEY_CUR_PATH, prev.file?.absolutePath ?: "")
            .putString(KEY_PREV_VERSION, cur.version)
            .putString(KEY_PREV_PATH, cur.file?.absolutePath ?: "")
            .apply()
        return true
    }

    /** Deletes downloaded models that are neither current nor previous. */
    private fun cleanup() {
        val keep = setOf(current.file?.absolutePath, previous?.file?.absolutePath)
        dir.listFiles()?.forEach { if (it.absolutePath !in keep) it.delete() }
    }

    companion object {
        const val BUNDLED_VERSION = "v1"
        const val BUNDLED_ASSET = "model_v1_int8.tflite"
        private const val KEY_CUR_VERSION = "current_version"
        private const val KEY_CUR_PATH = "current_path"
        private const val KEY_PREV_VERSION = "previous_version"
        private const val KEY_PREV_PATH = "previous_path"

        fun versionNumber(v: String): Int = v.filter { it.isDigit() }.toIntOrNull() ?: 0

        fun sha256(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}
