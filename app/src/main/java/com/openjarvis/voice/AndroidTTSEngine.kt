package com.openjarvis.voice

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.util.Log
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Uses only voices already installed locally in the selected Android TTS engine.
 * It deliberately does not silently switch languages or use a network voice.
 */
class AndroidTTSEngine(private val context: Context) {
    companion object {
        private const val TAG = "MX5-TTS"
        private val SUPPORTED_LANGUAGES = setOf("fa-IR", "en-US", "en-AU", "es-ES", "de-DE")
    }

    @Volatile private var tts: TextToSpeech? = null
    @Volatile private var isReady = false
    @Volatile private var lastError: String? = null
    private var speechRate = 0.96f
    private var pitch = 1.0f
    @Volatile private var preferredLanguageTag = "fa-IR"
    @Volatile private var preferredVoiceName: String? = null
    private val completionCallbacks = ConcurrentHashMap<String, () -> Unit>()
    private val startCallbacks = ConcurrentHashMap<String, () -> Unit>()

    init {
        tts = TextToSpeech(context) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts?.setSpeechRate(speechRate)
                tts?.setPitch(pitch)
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {
                        utteranceId?.let { startCallbacks.remove(it)?.invoke() }
                    }
                    override fun onDone(utteranceId: String?) {
                        utteranceId?.let {
                            startCallbacks.remove(it)
                            completionCallbacks.remove(it)?.invoke()
                        }
                    }
                    override fun onError(utteranceId: String?) {
                        utteranceId?.let {
                            startCallbacks.remove(it)
                            completionCallbacks.remove(it)?.invoke()
                        }
                    }
                    override fun onStop(utteranceId: String?, interrupted: Boolean) {
                        utteranceId?.let {
                            startCallbacks.remove(it)
                            completionCallbacks.remove(it)?.invoke()
                        }
                    }
                })
                isReady = true
                configureLanguage(Locale.forLanguageTag(preferredLanguageTag))
            } else {
                lastError = "موتور تبدیل متن به گفتار گوشی راه‌اندازی نشد."
                Log.e(TAG, lastError ?: "TTS initialization failed")
            }
        }
    }

    fun speak(text: String, onDone: (() -> Unit)? = null) {
        speak(text, {}, onDone)
    }

    fun speak(text: String, onStart: () -> Unit, onDone: (() -> Unit)? = null) {
        val clean = cleanText(text)
        if (clean.isBlank()) {
            onDone?.invoke()
            return
        }
        if (!isReady) {
            lastError = "موتور گفتار هنوز آماده نیست."
            onDone?.invoke()
            return
        }
        if (!selectLanguageFor(clean)) {
            onDone?.invoke()
            return
        }

        val utteranceId = "mx5_${UUID.randomUUID()}"
        startCallbacks[utteranceId] = onStart
        if (onDone != null) completionCallbacks[utteranceId] = onDone
        val result = tts?.speak(clean, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
        if (result == TextToSpeech.ERROR) {
            startCallbacks.remove(utteranceId)
            completionCallbacks.remove(utteranceId)?.invoke()
            lastError = "موتور گفتار نتوانست متن را اجرا کند."
        }
    }

    fun speakQueued(text: String) {
        val clean = cleanText(text)
        if (clean.isBlank() || !isReady || !selectLanguageFor(clean)) return
        val utteranceId = "mx5_${UUID.randomUUID()}"
        tts?.speak(clean, TextToSpeech.QUEUE_ADD, null, utteranceId)
    }

    private fun cleanText(text: String): String =
        text.replace(Regex("\\[\\{.*?\\}\\]"), "")
            .replace(Regex("""[\\[\\]{}":]"""), " ")
            .trim()

    fun setPreferredLanguage(languageTag: String) {
        preferredLanguageTag = languageTag.takeIf { it in SUPPORTED_LANGUAGES } ?: "fa-IR"
        if (isReady) configureLanguage(Locale.forLanguageTag(preferredLanguageTag))
    }

    private fun selectLanguageFor(text: String): Boolean {
        val targetLocale = if (text.any { it.code in 0x0600..0x06FF }) {
            Locale.forLanguageTag("fa-IR")
        } else {
            Locale.forLanguageTag(preferredLanguageTag)
        }
        return configureLanguage(targetLocale)
    }

    private fun localVoices(targetLocale: Locale): List<Voice> =
        tts?.voices
            ?.filter { voiceMatchesLocale(it, targetLocale) && !it.isNetworkConnectionRequired }
            .orEmpty()

    private fun configureLanguage(targetLocale: Locale): Boolean {
        val engine = tts ?: return false
        val available = localVoices(targetLocale)
        if (available.isEmpty()) {
            lastError = "برای زبان ${targetLocale.toLanguageTag()} صدای آفلاین نصب‌شده‌ای در موتور گفتار گوشی وجود ندارد."
            Log.w(TAG, lastError ?: "No local TTS voice")
            return false
        }

        val selected = available.firstOrNull { it.name == preferredVoiceName }
            ?: available.sortedWith(
                compareByDescending<Voice> { it.quality }
                    .thenBy { it.latency }
                    .thenBy { it.name }
            ).first()

        return try {
            engine.voice = selected
            lastError = null
            true
        } catch (error: Exception) {
            lastError = "انتخاب صدای آفلاین ممکن نشد: ${error.message ?: "خطای نامشخص"}"
            false
        }
    }

    fun isLanguageAvailable(languageTag: String = preferredLanguageTag): Boolean {
        if (!isReady) return false
        return localVoices(Locale.forLanguageTag(languageTag)).isNotEmpty()
    }

    fun getAvailableVoices(languageTag: String = preferredLanguageTag): List<String> {
        if (!isReady) return emptyList()
        return localVoices(Locale.forLanguageTag(languageTag))
            .sortedWith(compareByDescending<Voice> { it.quality }.thenBy { it.latency }.thenBy { it.name })
            .map { it.name }
            .distinct()
    }

    fun setVoiceName(name: String?) {
        preferredVoiceName = name?.takeIf { it.isNotBlank() }
        if (isReady) configureLanguage(Locale.forLanguageTag(preferredLanguageTag))
    }

    fun getLastError(): String? = lastError

    private fun voiceMatchesLocale(voice: Voice, requested: Locale): Boolean =
        voiceMatchesLocale(voice.locale, requested)

    private fun voiceMatchesLocale(voiceLocale: Locale, requested: Locale): Boolean {
        if (!voiceLocale.language.equals(requested.language, ignoreCase = true)) return false
        return requested.country.isBlank() ||
            voiceLocale.country.isBlank() ||
            voiceLocale.country.equals(requested.country, ignoreCase = true)
    }

    fun stop() { tts?.stop() }

    fun setSpeechRate(rate: Float) {
        speechRate = rate.coerceIn(0.5f, 2.0f)
        tts?.setSpeechRate(speechRate)
    }

    fun setPitch(pitchValue: Float) {
        pitch = pitchValue.coerceIn(0.5f, 2.0f)
        tts?.setPitch(pitch)
    }

    fun getSpeechRate(): Float = speechRate
    fun getPitch(): Float = pitch
    fun isSpeaking(): Boolean = tts?.isSpeaking ?: false

    fun release() {
        isReady = false
        tts?.stop()
        tts?.shutdown()
        tts = null
        startCallbacks.clear()
        completionCallbacks.values.forEach { callback -> runCatching { callback() } }
        completionCallbacks.clear()
    }
}
