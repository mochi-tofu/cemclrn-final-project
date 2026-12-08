package com.cemclrn.wastesort

import android.content.Context
import org.json.JSONObject
import java.io.File

class UploadItem(
    val id: String,
    val predictedLabel: String,
    val confidence: Float,
    val userLabel: String,
    val modelVersion: String,
    val timestamp: String,
) {
    fun toJson(): String = JSONObject()
        .put("id", id)
        .put("predicted_label", predictedLabel)
        .put("confidence", confidence.toDouble())
        .put("user_label", userLabel)
        .put("model_version", modelVersion)
        .put("timestamp", timestamp)
        .toString()

    companion object {
        fun fromJson(s: String): UploadItem {
            val j = JSONObject(s)
            return UploadItem(
                j.getString("id"), j.getString("predicted_label"), j.getDouble("confidence").toFloat(),
                j.getString("user_label"), j.getString("model_version"), j.getString("timestamp"),
            )
        }
    }
}

/**
 * Offline queue. Every upload is first saved to the phone (a .jpg plus a .json),
 * then sent. If sending fails (no internet, server down), it stays here and is
 * retried on the next upload, on app start, or with the Retry button.
 */
class UploadQueue(context: Context) {

    private val dir = File(context.filesDir, "upload_queue").apply { mkdirs() }

    class FlushResult(val sent: Int, val remaining: Int, val lastUploadMs: Long?, val error: String?)

    fun add(item: UploadItem, jpeg: ByteArray) {
        File(dir, "${item.id}.jpg").writeBytes(jpeg)
        File(dir, "${item.id}.json").writeText(item.toJson()) // written last: marks the item complete
    }

    fun size(): Int = pending().size

    private fun pending(): List<File> =
        dir.listFiles { f -> f.name.endsWith(".json") }?.sortedBy { it.lastModified() } ?: emptyList()

    /** Sends queued items oldest first. Stops at the first failure. Blocking. */
    fun flush(api: ApiClient): FlushResult {
        var sent = 0
        var lastMs: Long? = null
        for (jsonFile in pending()) {
            val jpgFile = File(dir, jsonFile.name.removeSuffix(".json") + ".jpg")
            if (!jpgFile.exists()) {
                jsonFile.delete()
                continue
            }
            try {
                val item = UploadItem.fromJson(jsonFile.readText())
                lastMs = api.upload(item, jpgFile.readBytes())
                jsonFile.delete()
                jpgFile.delete()
                sent++
            } catch (e: Exception) {
                return FlushResult(sent, size(), lastMs, e.message ?: e.javaClass.simpleName)
            }
        }
        return FlushResult(sent, size(), lastMs, null)
    }
}
