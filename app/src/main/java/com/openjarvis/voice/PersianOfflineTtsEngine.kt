package com.openjarvis.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import com.oncillaai.tinyava.data.AvaPersianVoice
import com.oncillaai.tinyava.data.SettingsState
import com.oncillaai.tinyava.engine.LanguageSpanSplitter
import com.oncillaai.tinyava.engine.TinyAvaEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicLong

/**
 * On-device Persian neural TTS. Model assets are packaged by the pinned CI step;
 * synthesis and playback do not use a network service or another installed app.
 */
class PersianOfflineTtsEngine(context: Context) {
    private val appContext = context.applicationContext
    private val engine = TinyAvaEngine.getInstance(appContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val requestCounter = AtomicLong(0L)

    @Volatile private var player: MediaPlayer? = null
    @Volatile private var currentFile: File? = null
    @Volatile private var preparing = false
    @Volatile private var playing = false
    @Volatile private var preferredVoice = AvaPersianVoice.PARISA
    @Volatile private var speechRate = 0.96f
    @Volatile private var lastError: String? = null

    fun isAvailable(): Boolean = runCatching {
        listOf(
            "models/g2p_encoder.onnx",
            "models/g2p_decoder.onnx",
            "models/tiny-ava-v2.onnx",
            "models/en/lexicon_en.tsv"
        ).all { path ->
            appContext.assets.open(path).use { it.read() >= 0 }
        }
    }.getOrDefault(false)

    fun getAvailableVoices(): List<String> = listOf(
        "Parisa — صدای زن فارسی",
        "Mana — صدای زن فارسی"
    )

    fun setVoiceName(name: String?) {
        preferredVoice = if (name?.contains("Mana", ignoreCase = true) == true) {
            AvaPersianVoice.MANA
        } else {
            AvaPersianVoice.PARISA
        }
    }

    fun setSpeechRate(rate: Float) {
        speechRate = rate.coerceIn(0.75f, 1.30f)
    }

    fun getLastError(): String? = lastError

    fun isSpeaking(): Boolean = preparing || playing

    fun speak(
        text: String,
        onStart: () -> Unit = {},
        onDone: () -> Unit = {}
    ) {
        val requestId = requestCounter.incrementAndGet()
        val previous = player
        player = null
        runCatching { previous?.stop() }
        runCatching { previous?.release() }
        currentFile?.delete()
        currentFile = null
        playing = false
        preparing = true
        playing = false
        lastError = null

        scope.launch {
            var outputFile: File? = null
            try {
                if (!isAvailable()) {
                    throw IllegalStateException("بستهٔ صدای آفلاین فارسی در این نسخه نصب نشده است.")
                }
                val settings = SettingsState(
                    persianVoice = preferredVoice,
                    speed = speechRate,
                    pitchSemitones = 0.0f,
                    pitchRange = 1.0f,
                    convertNumbers = true,
                    enableEnglishVoice = true,
                    convertEnglishUi = true,
                    enablePhraseCache = true,
                    customDictionary = emptyList()
                )
                val samples = engine.synthesizeSentence(
                    rawSentence = text,
                    settings = settings,
                    defaultLang = LanguageSpanSplitter.Lang.FA,
                    persianVoiceOverride = preferredVoice,
                    isCancelled = { requestId != requestCounter.get() }
                )
                if (requestId != requestCounter.get()) return@launch
                if (samples.isEmpty()) {
                    throw IllegalStateException("موتور صدای فارسی نتوانست از این متن خروجی صوتی بسازد.")
                }

                outputFile = File(appContext.cacheDir, "mx5-persian-tts-$requestId.wav")
                engine.writeWavFile(samples, outputFile!!)

                withContext(Dispatchers.Main) {
                    if (requestId != requestCounter.get()) {
                        outputFile?.delete()
                        return@withContext
                    }
                    val media = MediaPlayer()
                    media.setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    media.setDataSource(outputFile!!.absolutePath)
                    player = media
                    currentFile = outputFile
                    media.setOnPreparedListener { prepared ->
                        if (requestId != requestCounter.get()) {
                            runCatching { prepared.release() }
                            outputFile?.delete()
                            return@setOnPreparedListener
                        }
                        preparing = false
                        playing = true
                        onStart()
                        prepared.start()
                    }
                    media.setOnCompletionListener { finished ->
                        if (requestId == requestCounter.get()) {
                            playing = false
                            player = null
                            currentFile = null
                            runCatching { finished.release() }
                            outputFile?.delete()
                            onDone()
                        }
                    }
                    media.setOnErrorListener { failed, _, _ ->
                        if (requestId == requestCounter.get()) {
                            preparing = false
                            playing = false
                            player = null
                            currentFile = null
                            lastError = "پخش صدای فارسی با خطا روبه‌رو شد."
                            runCatching { failed.release() }
                            outputFile?.delete()
                            onDone()
                        }
                        true
                    }
                    media.prepareAsync()
                }
            } catch (error: Exception) {
                if (error is CancellationException) return@launch
                withContext(Dispatchers.Main) {
                    if (requestId == requestCounter.get()) {
                        preparing = false
                        playing = false
                        lastError = error.message ?: "تولید صدای آفلاین فارسی ناموفق بود."
                        runCatching { player?.release() }
                        player = null
                        currentFile?.delete()
                        currentFile = null
                        outputFile?.delete()
                        onDone()
                    }
                }
            }
        }
    }

    fun stop() {
        requestCounter.incrementAndGet()
        preparing = false
        playing = false
        val active = player
        player = null
        runCatching { active?.stop() }
        runCatching { active?.release() }
        currentFile?.delete()
        currentFile = null
    }

    fun release() {
        stop()
        scope.cancel()
    }
}
