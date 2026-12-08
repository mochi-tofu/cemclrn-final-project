package com.cemclrn.wastesort

import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    companion object {
        /** Tuned on the val set: 93.2% accuracy on accepted predictions, 96.3% coverage. */
        const val THRESHOLD = 0.60f
        const val NUM_THREADS = 4
    }

    // All model calls run on this one thread (the LiteRT Interpreter is not thread-safe).
    private val modelThread = Executors.newSingleThreadExecutor().asCoroutineDispatcher()

    private lateinit var store: ModelStore
    private lateinit var queue: UploadQueue
    private lateinit var labels: List<String>
    private var classifier: WasteClassifier? = null

    private var lastBitmap: Bitmap? = null
    private var lastPrediction: Prediction? = null
    private var photoUri: Uri? = null

    private lateinit var imgPreview: ImageView
    private lateinit var txtBin: TextView
    private lateinit var txtResult: TextView
    private lateinit var feedbackPanel: LinearLayout
    private lateinit var btnConfirm: Button
    private lateinit var txtPickPrompt: TextView
    private lateinit var spinnerLabel: Spinner
    private lateinit var txtUploadStatus: TextView
    private lateinit var editServerUrl: EditText
    private lateinit var txtModelInfo: TextView
    private lateinit var txtBenchmark: TextView

    private val takePicture = registerForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val uri = photoUri
        if (ok && uri != null) onImage(uri)
    }

    private val pickImage = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) onImage(uri)
    }

    private val prefs by lazy { getSharedPreferences("settings", MODE_PRIVATE) }
    private val serverUrl: String get() = prefs.getString("server_url", "") ?: ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        imgPreview = findViewById(R.id.imgPreview)
        txtBin = findViewById(R.id.txtBin)
        txtResult = findViewById(R.id.txtResult)
        feedbackPanel = findViewById(R.id.feedbackPanel)
        btnConfirm = findViewById(R.id.btnConfirm)
        txtPickPrompt = findViewById(R.id.txtPickPrompt)
        spinnerLabel = findViewById(R.id.spinnerLabel)
        txtUploadStatus = findViewById(R.id.txtUploadStatus)
        editServerUrl = findViewById(R.id.editServerUrl)
        txtModelInfo = findViewById(R.id.txtModelInfo)
        txtBenchmark = findViewById(R.id.txtBenchmark)

        store = ModelStore(this)
        queue = UploadQueue(this)
        labels = assets.open("labels.txt").bufferedReader().readLines().map { it.trim() }.filter { it.isNotEmpty() }

        spinnerLabel.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, labels)
        editServerUrl.setText(serverUrl)

        findViewById<Button>(R.id.btnCamera).setOnClickListener { openCamera() }
        findViewById<Button>(R.id.btnGallery).setOnClickListener {
            pickImage.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }
        btnConfirm.setOnClickListener { onConfirm() }
        findViewById<Button>(R.id.btnSubmitLabel).setOnClickListener { onSubmitLabel() }
        findViewById<Button>(R.id.btnSaveUrl).setOnClickListener { onSaveUrl() }
        findViewById<Button>(R.id.btnCheckUpdate).setOnClickListener { checkForUpdate(manual = true) }
        findViewById<Button>(R.id.btnRollback).setOnClickListener { onRollback() }
        findViewById<Button>(R.id.btnRetryUploads).setOnClickListener { flushQueue() }
        findViewById<Button>(R.id.btnBenchmark).setOnClickListener { onBenchmark() }

        lifecycleScope.launch {
            loadModel()
            // On launch: check the server for a newer model and send any queued uploads.
            if (serverUrl.isNotBlank()) {
                checkForUpdate(manual = false)
                flushQueue()
            } else {
                showQueueStatus()
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        classifier?.close()
        modelThread.close()
    }

    // ---------- Model ----------

    /** Loads the current model. Returns true if it loaded. */
    private suspend fun loadModel(): Boolean {
        val info = store.current
        val result = withContext(modelThread) {
            runCatching {
                val c = WasteClassifier(store.loadBuffer(info), labels, NUM_THREADS)
                classifier?.close()
                classifier = c
                c
            }
        }
        result.onSuccess { c ->
            val src = if (info.isBundled) "bundled in app" else "downloaded"
            txtModelInfo.text = "Model ${info.version} ($src), loaded in %.1f ms".format(Locale.US, c.loadTimeMs)
        }.onFailure { e ->
            txtModelInfo.text = "Model ${info.version} failed to load: ${e.message}"
        }
        return result.isSuccess
    }

    private fun checkForUpdate(manual: Boolean) {
        val url = serverUrl
        if (url.isBlank()) {
            if (manual) toast("Set the server URL first")
            return
        }
        lifecycleScope.launch {
            if (manual) txtModelInfo.text = "Checking for a newer model..."
            val current = store.current
            val message = withContext(Dispatchers.IO) {
                try {
                    val api = ApiClient(url)
                    val latest = api.latestModel()
                    if (ModelStore.versionNumber(latest.version) <= ModelStore.versionNumber(current.version)) {
                        return@withContext "Up to date (${current.version})"
                    }
                    val bytes = api.download(latest.url)
                    val sha = ModelStore.sha256(bytes)
                    if (!sha.equals(latest.sha256, ignoreCase = true)) {
                        return@withContext "Download of ${latest.version} rejected: SHA-256 mismatch"
                    }
                    store.install(latest.version, bytes)
                    null // installed
                } catch (e: Exception) {
                    "Update check failed: ${e.message ?: e.javaClass.simpleName}"
                }
            }
            if (message == null) {
                if (!loadModel()) {
                    store.rollback()
                    loadModel()
                    toast("New model did not load, rolled back")
                } else {
                    toast("Updated to ${store.current.version}")
                }
            } else if (manual || message.startsWith("Download")) {
                txtModelInfo.text = txtModelInfo.text.toString().substringBefore("\n") + "\n" + message
            }
        }
    }

    private fun onRollback() {
        if (!store.rollback()) {
            toast("No previous model to roll back to")
            return
        }
        lifecycleScope.launch {
            loadModel()
            toast("Now using ${store.current.version}")
        }
    }

    // ---------- Classify ----------

    private fun openCamera() {
        val dir = File(cacheDir, "photos").apply { mkdirs() }
        val file = File(dir, "capture.jpg")
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        photoUri = uri
        takePicture.launch(uri)
    }

    private fun onImage(uri: Uri) {
        val c = classifier
        if (c == null) {
            toast("No model loaded")
            return
        }
        lifecycleScope.launch {
            try {
                val bitmap = withContext(Dispatchers.IO) { ImageUtils.loadBitmap(this@MainActivity, uri) }
                imgPreview.setImageBitmap(bitmap)
                val prediction = withContext(modelThread) { c.classify(bitmap) }
                lastBitmap = bitmap
                lastPrediction = prediction
                showPrediction(prediction)
            } catch (e: Exception) {
                toast("Could not read photo: ${e.message}")
            }
        }
    }

    private fun showPrediction(p: Prediction) {
        val top3 = p.topK(3).joinToString("\n") { (label, prob) -> "  $label  ${percent(prob)}" }
        val timing = "Inference: %.1f ms (model %s)".format(Locale.US, p.inferenceMs, store.current.version)

        if (p.confidence >= THRESHOLD) {
            setBin(Bins.forLabel(p.topLabel), "${p.topLabel} (${percent(p.confidence)})")
            txtResult.text = "Top 3:\n$top3\n$timing"
            btnConfirm.visibility = View.VISIBLE
            txtPickPrompt.text = "Wrong? Select the material:"
        } else {
            setBin(Bins.UNKNOWN, null)
            txtResult.text = "Not sure. Please select the material.\n\nTop 3:\n$top3\n$timing"
            btnConfirm.visibility = View.GONE
            txtPickPrompt.text = "Select the material:"
        }
        spinnerLabel.setSelection(p.topIndex)
        feedbackPanel.visibility = View.VISIBLE
        txtUploadStatus.text = ""
    }

    private fun setBin(bin: Bin, detail: String?) {
        txtBin.text = if (detail == null) bin.name else "${bin.name}\n$detail"
        txtBin.setBackgroundColor(bin.color)
    }

    // ---------- Feedback and upload ----------

    /** User says the confident prediction is correct: nothing to learn, so no upload. */
    private fun onConfirm() {
        feedbackPanel.visibility = View.GONE
        txtUploadStatus.text = "Confirmed. Not uploaded (confident and correct)."
    }

    /**
     * Upload policy: upload if the user corrected the label OR the model was below the threshold.
     */
    private fun onSubmitLabel() {
        val p = lastPrediction ?: return
        val bitmap = lastBitmap ?: return
        val userLabel = labels[spinnerLabel.selectedItemPosition]
        val corrected = userLabel != p.topLabel
        val lowConfidence = p.confidence < THRESHOLD

        setBin(Bins.forLabel(userLabel), "$userLabel (your answer)")
        feedbackPanel.visibility = View.GONE

        if (!corrected && !lowConfidence) {
            txtUploadStatus.text = "Confirmed. Not uploaded (confident and correct)."
            return
        }

        val item = UploadItem(
            id = UUID.randomUUID().toString(),
            predictedLabel = p.topLabel,
            confidence = p.confidence,
            userLabel = userLabel,
            modelVersion = store.current.version,
            timestamp = Instant.now().toString(),
        )
        lifecycleScope.launch {
            withContext(Dispatchers.IO) { queue.add(item, ImageUtils.toJpeg(bitmap)) }
            flushQueue()
        }
    }

    private fun flushQueue() {
        val url = serverUrl
        if (url.isBlank()) {
            showQueueStatus()
            return
        }
        lifecycleScope.launch {
            if (queue.size() == 0) {
                showQueueStatus()
                return@launch
            }
            txtUploadStatus.text = "Uploading..."
            val r = withContext(Dispatchers.IO) { queue.flush(ApiClient(url)) }
            txtUploadStatus.text = buildString {
                if (r.sent > 0) append("Uploaded ${r.sent} photo(s)")
                if (r.lastUploadMs != null) append(", last took ${r.lastUploadMs} ms")
                if (r.error != null) {
                    if (isNotEmpty()) append(". ")
                    append("Upload failed (${r.error}). ${r.remaining} saved on phone, will retry.")
                } else if (r.sent > 0) {
                    append(".")
                }
            }
        }
    }

    private fun showQueueStatus() {
        val n = queue.size()
        txtUploadStatus.text = when {
            n == 0 -> ""
            serverUrl.isBlank() -> "$n photo(s) saved on phone. Set the server URL to upload."
            else -> "$n photo(s) waiting to upload."
        }
    }

    private fun onSaveUrl() {
        val url = editServerUrl.text.toString().trim().trimEnd('/')
        if (url.isNotEmpty() && !url.startsWith("http://") && !url.startsWith("https://")) {
            toast("URL must start with http:// or https://")
            return
        }
        prefs.edit().putString("server_url", url).apply()
        editServerUrl.setText(url)
        toast("Saved")
        if (url.isNotEmpty()) {
            checkForUpdate(manual = true)
            flushQueue()
        }
    }

    // ---------- Latency benchmark ----------

    private fun onBenchmark() {
        val c = classifier ?: return toast("No model loaded")
        val bitmap = lastBitmap ?: ImageUtils.grayBitmap()
        txtBenchmark.text = "Running 10 warm-up + 100 timed runs..."
        lifecycleScope.launch {
            val r = withContext(modelThread) { c.benchmark(bitmap) }
            txtBenchmark.text = buildString {
                appendLine("Phone: ${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE})")
                appendLine("Model: ${store.current.version}, CPU, $NUM_THREADS threads (LiteRT default CPU path)")
                appendLine("Model load: %.1f ms".format(Locale.US, c.loadTimeMs))
                appendLine("Runs: ${r.warmupRuns} warm-up + ${r.timedRuns} timed")
                appendLine("Median: %.2f ms".format(Locale.US, r.medianMs))
                append("Mean %.2f, min %.2f, max %.2f ms".format(Locale.US, r.meanMs, r.minMs, r.maxMs))
            }
        }
    }

    // ---------- Helpers ----------

    private fun percent(p: Float) = "%.1f%%".format(Locale.US, p * 100)

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
