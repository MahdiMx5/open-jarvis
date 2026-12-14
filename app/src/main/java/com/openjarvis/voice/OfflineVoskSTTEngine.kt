package com.openjarvis.voice

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.vosk.LibVosk
import org.vosk.LogLevel
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.RecognitionListener
import org.vosk.android.SpeechService
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

/**
 * Fully offline speech recognition using the official Vosk Android runtime.
 * Models are downloaded once per language and kept in app-private storage.
 */
class OfflineVoskSTTEngine(private val context: Context) : STTEngine {
    companion object {
        private const val SAMPLE_RATE = 16000f
        private const val MAX_MODEL_UNPACKED_BYTES = 450L * 1024L * 1024L
        private val MODEL_INFO = mapOf(
            "fa-IR" to ModelInfo(
                directory = "vosk-model-small-fa-0.42",
                url = "https://alphacephei.com/vosk/models/vosk-model-small-fa-0.42.zip",
                minimumBytes = 35L * 1024L * 1024L
            ),
            "es-ES" to ModelInfo(
                directory = "vosk-model-small-es-0.42",
                url = "https://alphacephei.com/vosk/models/vosk-model-small-es-0.42.zip",
                minimumBytes = 25L * 1024L * 1024L
            ),
            "de-DE" to ModelInfo(
                directory = "vosk-model-small-de-0.15",
                url = "https://alphacephei.com/vosk/models/vosk-model-small-de-0.15.zip",
                minimumBytes = 30L * 1024L * 1024L
            )
        )
    }

    data class LanguageSupport(
        val installedOnDevice: Boolean,
        val downloadableOnDevice: Boolean,
        val pendingOnDevice: Boolean,
        val availableOnline: Boolean
    )

    private data class ModelInfo(
        val directory: String,
        val url: String,
        val minimumBytes: Long
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    @Volatile private var runtimeReady = false
    @Volatile private var runtimeError: String? = null
    private val modelRoot = File(context.noBackupFilesDir, "mx5-speech-models")
    private val http = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.MINUTES)
        .callTimeout(15, TimeUnit.MINUTES)
        .build()

    @Volatile private var languageTag = "fa-IR"
    @Volatile private var listening = false
    @Volatile private var speechDetectedListener: (() -> Unit)? = null
    private var model: Model? = null
    private var loadedLanguage: String? = null
    private var speechService: SpeechService? = null
    private var activeRecognizer: Recognizer? = null
    private var currentCallback: ((String?) -> Unit)? = null
    private var currentErrorCallback: ((String) -> Unit)? = null
    private var lastResult: String? = null
    private var startJob: Job? = null
    private val modelLock = Any()

    init {
        runCatching { LibVosk.setLogLevel(LogLevel.WARNINGS) }
            .onSuccess { runtimeReady = true }
            .onFailure { error ->
                runtimeError = error.message ?: "کتابخانهٔ بومی Vosk بارگذاری نشد."
            }
        modelRoot.mkdirs()
    }

    fun isRuntimeAvailable(): Boolean = runtimeReady

    fun setRecognitionLanguage(language: String) {
        languageTag = language.takeIf { MODEL_INFO.containsKey(it) } ?: "fa-IR"
    }

    override fun setSpeechDetectedListener(listener: (() -> Unit)?) {
        speechDetectedListener = listener
    }

    fun checkLanguageSupport(tag: String): Result<LanguageSupport> = runCatching {
        val info = MODEL_INFO[tag] ?: throw IllegalArgumentException("این زبان در موتور آفلاین MX5 پشتیبانی نمی‌شود.")
        val installed = isModelInstalled(tag)
        LanguageSupport(
            installedOnDevice = installed,
            downloadableOnDevice = !installed,
            pendingOnDevice = false,
            availableOnline = false
        )
    }

    fun isModelInstalled(tag: String): Boolean {
        val info = MODEL_INFO[tag] ?: return false
        val dir = File(modelRoot, info.directory)
        return dir.isDirectory &&
            File(dir, "am/final.mdl").isFile &&
            File(dir, "conf/model.conf").isFile
    }

    suspend fun downloadLanguageModel(tag: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val info = MODEL_INFO[tag]
                ?: throw IllegalArgumentException("مدل آفلاین این زبان در MX5 موجود نیست.")
            downloadAndInstall(info)
        }
    }

    @Synchronized
    private fun downloadAndInstall(info: ModelInfo) {
        if (isModelInstalledByInfo(info)) return
        val archive = File(modelRoot, "${info.directory}.zip.part")
        val staging = File(modelRoot, "${info.directory}.extracting")
        val destination = File(modelRoot, info.directory)
        archive.parentFile?.mkdirs()
        staging.deleteRecursively()
        archive.delete()

        val request = Request.Builder()
            .url(info.url)
            .header("User-Agent", "MX5-Offline-Speech/1.0")
            .build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IllegalStateException("دریافت مدل گفتار ناموفق بود (HTTP ${response.code}).")
            }
            val body = response.body ?: throw IllegalStateException("فایل مدل خالی است.")
            body.byteStream().use { input ->
                FileOutputStream(archive).use { output -> input.copyTo(output, 64 * 1024) }
            }
        }

        if (archive.length() < info.minimumBytes) {
            archive.delete()
            throw IllegalStateException("دانلود مدل گفتار ناقص است؛ دوباره تلاش کن.")
        }

        staging.mkdirs()
        var unpackedBytes = 0L
        try {
            ZipInputStream(BufferedInputStream(FileInputStream(archive))).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val relative = entry.name.replace('\\', '/').trimStart('/')
                    if (relative.isBlank() || relative.split('/').any { it == ".." }) {
                        zip.closeEntry()
                        continue
                    }
                    val output = File(staging, relative)
                    val rootPath = staging.canonicalPath + File.separator
                    if (!output.canonicalPath.startsWith(rootPath) && output.canonicalPath != staging.canonicalPath) {
                        throw IllegalStateException("ساختار فایل مدل معتبر نیست.")
                    }
                    if (entry.isDirectory) {
                        output.mkdirs()
                    } else {
                        output.parentFile?.mkdirs()
                        FileOutputStream(output).use { fileOut ->
                            val buffer = ByteArray(32 * 1024)
                            while (true) {
                                val count = zip.read(buffer)
                                if (count < 0) break
                                unpackedBytes += count
                                if (unpackedBytes > MAX_MODEL_UNPACKED_BYTES) {
                                    throw IllegalStateException("حجم بازشدهٔ مدل از حد مجاز بیشتر است.")
                                }
                                fileOut.write(buffer, 0, count)
                            }
                        }
                    }
                    zip.closeEntry()
                }
            }

            val modelDirectory = findModelDirectory(staging, info.directory)
                ?: throw IllegalStateException("ساختار مدل گفتار ناقص یا ناشناخته است.")
            if (!File(modelDirectory, "am/final.mdl").isFile ||
                !File(modelDirectory, "conf/model.conf").isFile
            ) {
                throw IllegalStateException("فایل‌های ضروری مدل گفتار وجود ندارند.")
            }

            destination.deleteRecursively()
            if (!modelDirectory.renameTo(destination)) {
                modelDirectory.copyRecursively(destination, overwrite = true)
                modelDirectory.deleteRecursively()
            }
        } catch (error: Exception) {
            staging.deleteRecursively()
            archive.delete()
            throw error
        } finally {
            staging.deleteRecursively()
            archive.delete()
        }

        if (!isModelInstalledByInfo(info)) {
            destination.deleteRecursively()
            throw IllegalStateException("اعتبارسنجی مدل گفتار پس از نصب ناموفق بود.")
        }
    }

    private fun findModelDirectory(staging: File, expectedName: String): File? {
        val direct = File(staging, expectedName)
        if (direct.isDirectory) return direct
        val children = staging.listFiles()?.filter { it.isDirectory }.orEmpty()
        return children.firstOrNull { it.name == expectedName }
            ?: children.firstOrNull { File(it, "am/final.mdl").isFile }
            ?: staging.takeIf { File(it, "am/final.mdl").isFile }
    }

    private fun isModelInstalledByInfo(info: ModelInfo): Boolean {
        val dir = File(modelRoot, info.directory)
        return dir.isDirectory &&
            File(dir, "am/final.mdl").isFile &&
            File(dir, "conf/model.conf").isFile
    }

    private suspend fun getModel(tag: String): Model = withContext(Dispatchers.IO) {
        synchronized(modelLock) {
            if (loadedLanguage == tag && model != null) return@synchronized model!!
            downloadAndInstall(MODEL_INFO[tag] ?: throw IllegalArgumentException("زبان گفتار پشتیبانی نمی‌شود."))
            model?.close()
            model = Model(File(modelRoot, MODEL_INFO.getValue(tag).directory).absolutePath)
            loadedLanguage = tag
            model!!
        }
    }

    override fun startListening(onResult: (String?) -> Unit, onError: (String) -> Unit) {
        if (!runtimeReady) {
            onError(runtimeError ?: "موتور تشخیص گفتار آفلاین روی این دستگاه آماده نیست.")
            return
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            onError("مجوز میکروفون فعال نیست.")
            return
        }
        if (listening) {
            onError("تشخیص گفتار در حال اجراست.")
            return
        }
        currentCallback = onResult
        currentErrorCallback = onError
        lastResult = null
        listening = true
        startJob?.cancel()
        startJob = scope.launch {
            try {
                val activeModel = getModel(languageTag)
                val recognizer = withContext(Dispatchers.IO) { Recognizer(activeModel, SAMPLE_RATE) }
                activeRecognizer = recognizer
                val service = withContext(Dispatchers.IO) { SpeechService(recognizer, SAMPLE_RATE) }
                speechService = service
                val started = service.startListening(object : RecognitionListener {
                    override fun onPartialResult(hypothesis: String?) {
                        val partial = parseResult(hypothesis, "partial")
                        if (partial.isNotBlank()) speechDetectedListener?.invoke()
                    }

                    override fun onResult(hypothesis: String?) {
                        deliver(hypothesis)
                    }

                    override fun onFinalResult(hypothesis: String?) {
                        deliver(hypothesis)
                    }

                    override fun onError(exception: Exception?) {
                        listening = false
                        currentErrorCallback?.invoke(exception?.message ?: "تشخیص گفتار آفلاین با خطا روبه‌رو شد.")
                        clearCallbacks()
                        shutdownSpeechService()
                    }

                    override fun onTimeout() {
                        listening = false
                        if (lastResult.isNullOrBlank()) {
                            currentErrorCallback?.invoke("گفتاری تشخیص داده نشد.")
                        }
                        clearCallbacks()
                        shutdownSpeechService()
                    }
                })
                if (!started) throw IllegalStateException("شروع میکروفون برای تشخیص آفلاین ممکن نشد.")
            } catch (error: Exception) {
                listening = false
                shutdownSpeechService()
                if (error is CancellationException) {
                    clearCallbacks()
                    return@launch
                }
                currentErrorCallback?.invoke(error.message ?: "راه‌اندازی تشخیص گفتار آفلاین ناموفق بود.")
                clearCallbacks()
            }
        }
    }

    private fun deliver(json: String?) {
        val text = parseResult(json, "text")
        if (text.isBlank()) return
        lastResult = text
        listening = false
        currentCallback?.invoke(text)
        clearCallbacks()
        shutdownSpeechService()
    }

    private fun parseResult(json: String?, key: String): String {
        if (json.isNullOrBlank()) return ""
        return runCatching { JSONObject(json).optString(key).trim() }.getOrDefault("")
    }

    private fun clearCallbacks() {
        currentCallback = null
        currentErrorCallback = null
    }

    private fun shutdownSpeechService() {
        val service = speechService
        speechService = null
        if (service != null) {
            runCatching { service.stop() }
            runCatching { service.shutdown() }
        }
        runCatching { activeRecognizer?.close() }
        activeRecognizer = null
    }

    override fun stop(): String? {
        listening = false
        startJob?.cancel()
        startJob = null
        shutdownSpeechService()
        return lastResult.also { lastResult = null }
    }

    override fun isListening(): Boolean = listening

    override fun release() {
        listening = false
        startJob?.cancel()
        shutdownSpeechService()
        runCatching { activeRecognizer?.close() }
        activeRecognizer = null
        runCatching { model?.close() }
        model = null
        loadedLanguage = null
        clearCallbacks()
        scope.cancel()
    }
}
