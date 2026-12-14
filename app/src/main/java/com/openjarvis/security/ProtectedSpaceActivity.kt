package com.openjarvis.security

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.biometric.BiometricPrompt
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.openjarvis.ui.theme.OpenJarvisTheme
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.Executor
import androidx.core.content.ContextCompat.getMainExecutor

class ProtectedSpaceActivity : ComponentActivity(), TextToSpeech.OnInitListener {
    private lateinit var prefs: android.content.SharedPreferences
    private var tts: TextToSpeech? = null
    private var recognizer: SpeechRecognizer? = null
    private val handler = Handler(Looper.getMainLooper())
    private var timeoutRunnable: Runnable? = null
    private var waitingForAnswer = false
    private var ttsReady = false
    private var pendingEntryAfterPermission = false

    private var question by mutableStateOf("مهدی هستی یا امیر؟")
    private var answer by mutableStateOf("")
    private var timeoutSeconds by mutableIntStateOf(8)
    private var enabled by mutableStateOf(true)
    private var status by mutableStateOf("برای ورود، ابتدا اثر انگشت را تأیید کن.")
    private var inProtectedSpace by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val key = MasterKey.Builder(this).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
        prefs = EncryptedSharedPreferences.create(
            this, "mx5_protected_space", key,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
        question = prefs.getString("question", question) ?: question
        answer = prefs.getString("answer", "") ?: ""
        timeoutSeconds = prefs.getInt("timeout_seconds", 8).coerceIn(5, 30)
        enabled = prefs.getBoolean("enabled", true)
        tts = TextToSpeech(this, this)

        setContent {
            OpenJarvisTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Column(
                        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text("قفل صوتی محیط محافظت‌شده MX5", style = MaterialTheme.typography.headlineSmall)
                        Text(status, style = MaterialTheme.typography.bodyMedium)
                        if (inProtectedSpace) {
                            Text("محیط محافظت‌شده باز است.", style = MaterialTheme.typography.titleLarge)
                            Text("این بخش اکنون در حالت محافظت‌شده قرار دارد. محتوای حساس برنامه باید فقط در همین وضعیت نمایش داده شود.")
                            Button(onClick = { closeProtectedSpace("محیط محافظت‌شده بسته شد.") }, modifier = Modifier.fillMaxWidth()) {
                                Text("قفل‌کردن محیط")
                            }
                        } else {
                            OutlinedTextField(
                                value = question, onValueChange = { question = it },
                                label = { Text("سؤال صوتی") }, modifier = Modifier.fillMaxWidth()
                            )
                            OutlinedTextField(
                                value = answer, onValueChange = { answer = it },
                                label = { Text("پاسخ صحیح") }, modifier = Modifier.fillMaxWidth(),
                                singleLine = true
                            )
                            Text("مهلت پاسخ: $timeoutSeconds ثانیه")
                            Slider(
                                value = timeoutSeconds.toFloat(),
                                onValueChange = { timeoutSeconds = it.toInt().coerceIn(5, 30) },
                                valueRange = 5f..30f,
                                steps = 24
                            )
                            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                Switch(checked = enabled, onCheckedChange = { enabled = it })
                                Spacer(Modifier.width(8.dp))
                                Text("فعال‌بودن قفل صوتی")
                            }
                            Button(
                                onClick = { saveSettings() },
                                modifier = Modifier.fillMaxWidth(),
                                enabled = question.isNotBlank() && answer.isNotBlank()
                            ) { Text("ذخیره تنظیمات") }
                            OutlinedButton(
                                onClick = { beginEntry() },
                                modifier = Modifier.fillMaxWidth(),
                                enabled = enabled
                            ) { Text("ورود به محیط محافظت‌شده") }
                            Text(
                                "هر صدایی که پاسخ تعیین‌شده را درست بیان کند پذیرفته می‌شود؛ تشخیص هویت گوینده انجام نمی‌شود.",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }
            }
        }
    }

    private fun saveSettings() {
        prefs.edit()
            .putString("question", question.trim())
            .putString("answer", answer.trim())
            .putInt("timeout_seconds", timeoutSeconds.coerceIn(5, 30))
            .putBoolean("enabled", enabled)
            .apply()
        status = "تنظیمات قفل صوتی ذخیره شد."
    }

    private fun beginEntry() {
        if (answer.isBlank() || question.isBlank()) {
            status = "ابتدا سؤال و پاسخ صحیح را تنظیم و ذخیره کن."
            return
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            pendingEntryAfterPermission = true
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_AUDIO)
            return
        }
        val prompt = BiometricPrompt(
            this,
            getMainExecutor(this),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    super.onAuthenticationSucceeded(result)
                    askVoiceChallenge()
                }
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    super.onAuthenticationError(errorCode, errString)
                    status = "تأیید اثر انگشت انجام نشد: $errString"
                }
                override fun onAuthenticationFailed() {
                    super.onAuthenticationFailed()
                    status = "اثر انگشت تأیید نشد."
                }
            }
        )
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle("تأیید اثر انگشت برای MX5")
            .setSubtitle("برای ورود به محیط محافظت‌شده، اثر انگشت را تأیید کن.")
            .setNegativeButtonText("انصراف")
            .setAllowedAuthenticators(androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG)
            .build()
        prompt.authenticate(info)
    }

    private fun askVoiceChallenge() {
        status = "در انتظار پاسخ صوتی..."
        val engine = tts
        if (engine == null || !ttsReady) {
            startVoiceRecognition()
            return
        }
        engine.language = Locale.forLanguageTag("fa-IR")
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) {
                runOnUiThread { startVoiceRecognition() }
            }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                runOnUiThread { startVoiceRecognition() }
            }
        })
        engine.speak(question, TextToSpeech.QUEUE_FLUSH, null, "mx5_voice_challenge")
    }

    private fun startVoiceRecognition() {
        if (waitingForAnswer || isFinishing) return
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            closeProtectedSpace("سرویس تشخیص گفتار روی این گوشی در دسترس نیست.")
            return
        }
        waitingForAnswer = true
        recognizer?.destroy()
        recognizer = SpeechRecognizer.createSpeechRecognizer(this).also { speech ->
            speech.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onError(error: Int) {
                    if (waitingForAnswer) closeProtectedSpace("پاسخ دریافت نشد؛ محیط محافظت‌شده بسته شد.")
                }
                override fun onResults(results: Bundle?) {
                    if (!waitingForAnswer) return
                    val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                    val expected = prefs.getString("answer", "").orEmpty()
                    waitingForAnswer = false
                    cancelTimeout()
                    if (normalize(spoken) == normalize(expected) && expected.isNotBlank()) {
                        inProtectedSpace = true
                        status = "پاسخ صحیح بود؛ دسترسی باز شد."
                        recognizer?.destroy()
                        recognizer = null
                    } else {
                        closeProtectedSpace("پاسخ صحیح نبود؛ دسترسی بسته شد.")
                    }
                }
                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
        }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "fa-IR")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "fa-IR")
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
        }
        recognizer?.startListening(intent)
        timeoutRunnable = Runnable {
            if (waitingForAnswer) closeProtectedSpace("مهلت پاسخ تمام شد؛ محیط محافظت‌شده بسته شد.")
        }
        handler.postDelayed(timeoutRunnable!!, timeoutSeconds * 1000L)
    }

    private fun normalize(value: String): String {
        return Normalizer.normalize(value, Normalizer.Form.NFKC)
            .lowercase(Locale.ROOT)
            .replace('ي', 'ی').replace('ك', 'ک')
            .replace(Regex("[\\u064B-\\u065F\\u0670]"), "")
            .replace(Regex("[^\\p{L}\\p{N}]"), "")
    }

    private fun cancelTimeout() {
        timeoutRunnable?.let(handler::removeCallbacks)
        timeoutRunnable = null
    }

    private fun closeProtectedSpace(message: String) {
        waitingForAnswer = false
        cancelTimeout()
        runCatching { recognizer?.cancel(); recognizer?.destroy() }
        recognizer = null
        inProtectedSpace = false
        status = message
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_AUDIO) {
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED && pendingEntryAfterPermission) {
                pendingEntryAfterPermission = false
                beginEntry()
            } else {
                pendingEntryAfterPermission = false
                status = "مجوز میکروفون داده نشد؛ ورود انجام نشد."
            }
        }
    }

    override fun onInit(statusCode: Int) {
        ttsReady = statusCode == TextToSpeech.SUCCESS
        if (ttsReady) tts?.language = Locale.forLanguageTag("fa-IR")
    }

    override fun onPause() {
        if (inProtectedSpace) closeProtectedSpace("با خروج از صفحه، محیط محافظت‌شده قفل شد.")
        super.onPause()
    }

    override fun onDestroy() {
        closeProtectedSpace("محیط بسته شد.")
        tts?.stop()
        tts?.shutdown()
        super.onDestroy()
    }

    companion object { private const val REQUEST_AUDIO = 5107 }
}
