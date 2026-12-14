package com.openjarvis.vision

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.media.MediaMetadataRetriever
import android.speech.tts.TextToSpeech
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.label.ImageLabeling
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions
import com.google.mlkit.vision.objects.DetectedObject
import com.google.mlkit.vision.objects.ObjectDetection
import com.google.mlkit.vision.objects.defaults.ObjectDetectorOptions
import java.io.File
import java.util.Locale
import com.openjarvis.voice.VoiceManager
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min

/**
 * Foreground, user-visible camera capture for accessible scene descriptions.
 * Recognition is on-device: ML Kit image labels + object boxes + estimated object color.
 * It deliberately reports uncertainty instead of inventing detailed scene facts.
 */
class VisionCaptureActivity : Activity() {
    private lateinit var previewView: PreviewView
    private lateinit var statusView: TextView
    private lateinit var captureButton: Button
    private lateinit var imageCapture: ImageCapture
    private lateinit var videoCapture: VideoCapture<Recorder>
    private var recording: Recording? = null
    private val captureMode: String by lazy { intent.getStringExtra(EXTRA_MODE).orEmpty() }
    private val videoMode: Boolean by lazy { captureMode == MODE_VIDEO }
    private val ocrMode: Boolean by lazy { captureMode == MODE_OCR }
    private lateinit var cameraExecutor: ExecutorService
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var voiceManager: VoiceManager? = null
    private var isAnalyzing = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cameraExecutor = Executors.newSingleThreadExecutor()
        buildAccessibleUi()
        voiceManager = runCatching { VoiceManager(this) }.getOrNull()
        tts = TextToSpeech(this) { status ->
            ttsReady = status == TextToSpeech.SUCCESS
            if (ttsReady) tts?.language = Locale("fa", "IR")
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.CAMERA), REQUEST_CAMERA)
        }
    }

    private fun buildAccessibleUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(24, 24, 24, 24)
        }
        statusView = TextView(this).apply {
            text = "دوربین آماده می‌شود..."
            textSize = 20f
            gravity = Gravity.CENTER
            contentDescription = text.toString()
        }
        previewView = PreviewView(this).apply {
            contentDescription = "پیش‌نمایش زندهٔ دوربین پشت"
            importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_YES
        }
        captureButton = Button(this).apply {
            text = when { videoMode -> "ویدئوی ۵ ثانیه‌ای بگیر و توصیف کن"; ocrMode -> "از نوشته عکس بگیر و متن را بخوان"; else -> "عکس بگیر و محیط را توضیح بده" }
            contentDescription = text.toString()
            setOnClickListener { if (videoMode) recordShortClip() else captureAndDescribe() }
        }
        root.addView(statusView, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        root.addView(previewView, LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        root.addView(captureButton, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        setContentView(root)
    }

    private fun startCamera() {
        statusView.text = if (videoMode) "دوربین فعال است؛ ویدئوی کوتاه آماده می‌شود." else "دوربین فعال است؛ در حال آماده‌سازی عکس."
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            try {
                val provider = providerFuture.get()
                val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
                imageCapture = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                    .setTargetRotation(previewView.display.rotation)
                    .build()
                videoCapture = VideoCapture.withOutput(
                    Recorder.Builder()
                        .setQualitySelector(QualitySelector.from(Quality.SD))
                        .build()
                )
                provider.unbindAll()
                if (videoMode) {
                    provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, videoCapture)
                } else {
                    provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, imageCapture)
                }
                previewView.postDelayed({
                    if (!isFinishing) {
                        if (videoMode) recordShortClip() else captureAndDescribe()
                    }
                }, 1100L)
            } catch (error: Exception) {
                announce("راه‌اندازی دوربین ناموفق بود. مجوز و دسترسی دوربین را بررسی کن.")
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun recordShortClip() {
        if (!::videoCapture.isInitialized || recording != null || isFinishing) return
        captureButton.isEnabled = false
        statusView.text = "در حال ضبط ویدئوی بی‌صدا به مدت پنج ثانیه..."
        val file = File(cacheDir, "mx5_vision_video_${System.currentTimeMillis()}.mp4")
        val options = FileOutputOptions.Builder(file).build()
        try {
            recording = videoCapture.output
                .prepareRecording(this, options)
                .start(ContextCompat.getMainExecutor(this)) { event ->
                    if (event is VideoRecordEvent.Finalize) {
                        recording = null
                        if (event.hasError()) {
                            captureButton.isEnabled = true
                            announce("ضبط ویدئو ناموفق بود.")
                            file.delete()
                        } else {
                            statusView.text = "ویدئو ضبط شد؛ چند فریم آن بررسی می‌شود."
                            analyzeVideo(file)
                        }
                    }
                }
            Handler(Looper.getMainLooper()).postDelayed({ recording?.stop() }, 5000L)
        } catch (_: Exception) {
            recording = null
            captureButton.isEnabled = true
            announce("شروع ضبط ویدئو ممکن نشد.")
            file.delete()
        }
    }

    private fun analyzeVideo(file: File) {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.absolutePath)
        } catch (_: Exception) {
            retriever.release()
            file.delete()
            captureButton.isEnabled = true
            announce("خواندن ویدئو ناموفق بود.")
            return
        }
        val labeler = ImageLabeling.getClient(ImageLabelerOptions.DEFAULT_OPTIONS)
        val found = linkedMapOf<String, Int>()
        val frameTimes = listOf(0L, 1_000_000L, 2_000_000L, 3_000_000L, 4_000_000L)
        fun inspectFrame(index: Int) {
            if (index >= frameTimes.size) {
                labeler.close()
                retriever.release()
                file.delete()
                val summary = found.entries.sortedByDescending { it.value }.take(7)
                    .map { translateLabel(it.key) }
                runOnUiThread {
                    captureButton.isEnabled = true
                    announce(
                        if (summary.isEmpty()) "در ویدئوی کوتاه چیزی را با اطمینان شناسایی نکردم."
                        else "در ویدئوی پنج‌ثانیه‌ای این موارد دیده شدند: " + summary.distinct().joinToString("، ") +
                            ". این تحلیل خودکار و تقریبی است."
                    )
                }
                return
            }
            val frame = retriever.getFrameAtTime(frameTimes[index], MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            if (frame == null) {
                inspectFrame(index + 1)
                return
            }
            labeler.process(InputImage.fromBitmap(frame, 0))
                .addOnSuccessListener(cameraExecutor) { labels ->
                    labels.filter { it.confidence >= 0.45f }.forEach { label ->
                        found[label.text] = (found[label.text] ?: 0) + 1
                    }
                    frame.recycle()
                    inspectFrame(index + 1)
                }
                .addOnFailureListener(cameraExecutor) {
                    frame.recycle()
                    inspectFrame(index + 1)
                }
        }
        cameraExecutor.execute { inspectFrame(0) }
    }

    private fun captureAndDescribe() {
        if (!::imageCapture.isInitialized || isAnalyzing || isFinishing) return
        isAnalyzing = true
        captureButton.isEnabled = false
        statusView.text = "عکس گرفته می‌شود و تصویر روی خود گوشی بررسی می‌شود."
        val file = File(cacheDir, "mx5_vision_${System.currentTimeMillis()}.jpg")
        val options = ImageCapture.OutputFileOptions.Builder(file).build()
        imageCapture.takePicture(options, cameraExecutor, object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                runOnUiThread { analyzeImage(file) }
            }
            override fun onError(exception: ImageCaptureException) {
                runOnUiThread {
                    isAnalyzing = false
                    captureButton.isEnabled = true
                    announce("گرفتن عکس ناموفق بود. دوباره تلاش کن.")
                }
            }
        })
    }

    private fun analyzeImage(file: File) {
        if (ocrMode) {
            val bitmapForText = BitmapFactory.decodeFile(file.absolutePath)
            if (bitmapForText == null) {
                isAnalyzing = false
                captureButton.isEnabled = true
                announce("تصویر نوشته خوانده نشد.")
                file.delete()
                return
            }
            lifecycleScope.launch {
                val extracted = runCatching { VisionModule.getInstance(this@VisionCaptureActivity).extractText(bitmapForText) }.getOrDefault("")
                bitmapForText.recycle()
                file.delete()
                isAnalyzing = false
                captureButton.isEnabled = true
                announce(
                    if (extracted.isBlank()) "متن قابل تشخیصی پیدا نشد. این خوانشگر فعلاً برای نوشته‌های لاتین مناسب‌تر است و ممکن است فارسی را درست نخواند."
                    else "متن شناسایی‌شده: $extracted"
                )
            }
            return
        }
        val bitmap = BitmapFactory.decodeFile(file.absolutePath)
        if (bitmap == null) {
            isAnalyzing = false
            captureButton.isEnabled = true
            file.delete()
            announce("تصویر خوانده نشد.")
            return
        }
        val image = try { InputImage.fromFilePath(this, android.net.Uri.fromFile(file)) }
        catch (_: Exception) {
            isAnalyzing = false
            captureButton.isEnabled = true
            bitmap.recycle()
            file.delete()
            announce("باز کردن تصویر ناموفق بود.")
            return
        }

        val labeler = ImageLabeling.getClient(ImageLabelerOptions.DEFAULT_OPTIONS)
        val labelsTask = labeler.process(image)
        val objectOptions = ObjectDetectorOptions.Builder()
            .setDetectorMode(ObjectDetectorOptions.SINGLE_IMAGE_MODE)
            .enableClassification()
            .build()
        val detector = ObjectDetection.getClient(objectOptions)
        detector.process(image)
            .addOnSuccessListener { objects ->
                labelsTask
                    .addOnSuccessListener { labels ->
                        val description = buildDescription(bitmap, labels.map { it.text to it.confidence }, objects)
                        detector.close()
                        labeler.close()
                        bitmap.recycle()
                        file.delete()
                        isAnalyzing = false
                        captureButton.isEnabled = true
                        announce(description)
                    }
                    .addOnFailureListener {
                        val description = buildDescription(bitmap, emptyList(), objects)
                        detector.close()
                        labeler.close()
                        bitmap.recycle()
                        file.delete()
                        isAnalyzing = false
                        captureButton.isEnabled = true
                        announce(description)
                    }
            }
            .addOnFailureListener {
                detector.close()
                labeler.close()
                bitmap.recycle()
                file.delete()
                isAnalyzing = false
                captureButton.isEnabled = true
                announce("تحلیل تصویر انجام نشد. نور یا زاویهٔ دوربین را تغییر بده و دوباره عکس بگیر.")
            }
    }

    private fun buildDescription(bitmap: Bitmap, labels: List<Pair<String, Float>>, objects: List<DetectedObject>): String {
        val parts = mutableListOf<String>()
        val visibleLabels = labels.sortedByDescending { it.second }.take(5).map { translateLabel(it.first) }.distinct()
        if (visibleLabels.isNotEmpty()) parts += "موارد قابل تشخیص: " + visibleLabels.joinToString("، ")

        val objectDescriptions = objects.take(6).mapNotNull { item ->
            item.labels.maxByOrNull { it.confidence }?.text?.let { translateLabel(it) }
        }.distinct()

        if (objectDescriptions.isNotEmpty()) {
            parts += "اشیای شناسایی‌شده: " + objectDescriptions.joinToString("، ")
        }
        val vehicleDetected = labels.any { it.first.lowercase(Locale.ROOT) in setOf("car", "vehicle", "automobile") }
        if (vehicleDetected) {
            val candidate = objects.maxByOrNull { it.boundingBox.width().toLong() * it.boundingBox.height().toLong() }
            val box = candidate?.boundingBox
            val estimated = box?.let { estimateColor(bitmap, it.left, it.top, it.right, it.bottom) }
            parts += if (estimated == null) {
                "برچسب ماشین در تصویر تشخیص داده شد، اما رنگ آن را نمی‌توانم با اطمینان مشخص کنم"
            } else {
                "احتمالاً ماشین در تصویر وجود دارد؛ رنگ غالب ناحیهٔ جسم شناسایی‌شده $estimated است و این تخمین ممکن است دقیق نباشد"
            }
        }
        if (parts.isEmpty()) {
            return "نتوانستم مورد مشخصی را با اطمینان تشخیص بدهم. تصویر را واضح‌تر و با نور بهتر بگیر."
        }
        return parts.joinToString(". ") + ". این توصیف خودکار است؛ رنگ‌ها تقریبی‌اند و ممکن است دقیق نباشند."
    }

    private fun translateLabel(label: String): String {
        return when (label.lowercase(Locale.ROOT)) {
            "car", "automobile" -> "ماشین"
            "person", "people", "human" -> "شخص"
            "bicycle" -> "دوچرخه"
            "motorcycle" -> "موتورسیکلت"
            "bus" -> "اتوبوس"
            "truck" -> "کامیون"
            "chair" -> "صندلی"
            "table" -> "میز"
            "dog" -> "سگ"
            "cat" -> "گربه"
            "tree", "plant" -> "درخت یا گیاه"
            "building", "house" -> "ساختمان"
            "road", "street" -> "خیابان"
            "traffic light" -> "چراغ راهنمایی"
            "stop sign" -> "تابلوی ایست"
            "cell phone", "mobile phone" -> "گوشی همراه"
            "laptop", "computer" -> "رایانه"
            "book" -> "کتاب"
            "bottle" -> "بطری"
            "cup" -> "فنجان"
            "bag", "handbag" -> "کیف"
            "door" -> "در"
            "window" -> "پنجره"
            else -> label
        }
    }

    private fun estimateColor(bitmap: Bitmap, left: Int, top: Int, right: Int, bottom: Int): String? {
        val x1 = max(0, min(bitmap.width - 1, left))
        val y1 = max(0, min(bitmap.height - 1, top))
        val x2 = max(x1 + 1, min(bitmap.width, right))
        val y2 = max(y1 + 1, min(bitmap.height, bottom))
        if (x2 <= x1 || y2 <= y1) return null
        var red = 0L
        var green = 0L
        var blue = 0L
        var count = 0L
        val stepX = max(1, (x2 - x1) / 24)
        val stepY = max(1, (y2 - y1) / 24)
        var y = y1
        while (y < y2) {
            var x = x1
            while (x < x2) {
                val pixel = bitmap.getPixel(x, y)
                red += Color.red(pixel); green += Color.green(pixel); blue += Color.blue(pixel)
                count++
                x += stepX
            }
            y += stepY
        }
        if (count == 0L) return null
        val r = (red / count).toInt()
        val g = (green / count).toInt()
        val b = (blue / count).toInt()
        val hsv = FloatArray(3)
        Color.RGBToHSV(r, g, b, hsv)
        val saturation = hsv[1]
        val value = hsv[2]
        return when {
            value < 0.18f -> "مشکی"
            saturation < 0.16f && value > 0.82f -> "سفید"
            saturation < 0.20f -> "خاکستری"
            hsv[0] < 15f || hsv[0] >= 345f -> "قرمز"
            hsv[0] < 45f -> "نارنجی یا قهوه‌ای"
            hsv[0] < 70f -> "زرد"
            hsv[0] < 165f -> "سبز"
            hsv[0] < 255f -> "آبی"
            hsv[0] < 290f -> "بنفش"
            else -> "صورتی"
        }
    }

    private fun announce(message: String) {
        statusView.text = message
        statusView.contentDescription = message
        statusView.announceForAccessibility(message)
        if (message.isNotBlank()) {
            if (voiceManager != null) voiceManager?.testSpeak(message)
            else if (ttsReady) tts?.speak(message, TextToSpeech.QUEUE_FLUSH, null, "mx5_vision_result")
            else Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_CAMERA && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) startCamera()
        else announce("برای توصیف محیط، مجوز دوربین لازم است.")
    }

    override fun onDestroy() {
        recording?.stop()
        if (::cameraExecutor.isInitialized) cameraExecutor.shutdown()
        voiceManager?.stopSpeaking()
        tts?.stop()
        tts?.shutdown()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_MODE = "com.openjarvis.vision.MODE"
        const val MODE_VIDEO = "video"
        const val MODE_OCR = "ocr"
        private const val REQUEST_CAMERA = 5102
    }
}
