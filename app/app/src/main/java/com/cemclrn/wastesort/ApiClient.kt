package com.cemclrn.wastesort

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Talks to the Tier 2 FastAPI server.
 *
 * Endpoints used (see app/README.md for the exact format):
 *   POST /upload        multipart: image, predicted_label, confidence, user_label, model_version, timestamp
 *   GET  /model/latest  -> {"version": "v2", "url": "/model/v2", "sha256": "..."}
 *   GET  <url>          -> the .tflite file
 * Blocking calls: run them off the main thread.
 */
class ApiClient(baseUrl: String) {

    private val base = baseUrl.trim().trimEnd('/')

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    class LatestModel(val version: String, val url: String, val sha256: String)

    // ngrok's free tier may show a warning page instead of the API; this header skips it.
    private fun request(url: String) = Request.Builder()
        .url(url)
        .header("ngrok-skip-browser-warning", "true")

    /** Sends one queued item. Returns the upload time in ms. Throws IOException on failure. */
    fun upload(item: UploadItem, jpeg: ByteArray): Long {
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("image", "${item.id}.jpg", jpeg.toRequestBody("image/jpeg".toMediaType()))
            .addFormDataPart("predicted_label", item.predictedLabel)
            .addFormDataPart("confidence", item.confidence.toString())
            .addFormDataPart("user_label", item.userLabel)
            .addFormDataPart("model_version", item.modelVersion)
            .addFormDataPart("timestamp", item.timestamp)
            .build()
        val t0 = System.currentTimeMillis()
        client.newCall(request("$base/upload").post(body).build()).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("Server answered HTTP ${resp.code}")
        }
        return System.currentTimeMillis() - t0
    }

    fun latestModel(): LatestModel {
        client.newCall(request("$base/model/latest").get().build()).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("Server answered HTTP ${resp.code}")
            val json = JSONObject(resp.body?.string() ?: throw IOException("Empty response"))
            val url = json.getString("url")
            val absolute = when {
                url.startsWith("http://") || url.startsWith("https://") -> url
                url.startsWith("/") -> base + url
                else -> "$base/$url"
            }
            return LatestModel(json.get("version").toString(), absolute, json.getString("sha256"))
        }
    }

    fun download(url: String): ByteArray {
        client.newCall(request(url).get().build()).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("Download failed: HTTP ${resp.code}")
            return resp.body?.bytes() ?: throw IOException("Empty download")
        }
    }
}
