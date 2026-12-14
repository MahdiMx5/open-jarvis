package com.openjarvis.security

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import android.content.pm.ResolveInfo
import com.openjarvis.accessibility.JarvisAccessibilityService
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.ui.Alignment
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
    private var appLockTargetPackage: String? = null
    private var installedApps by mutableStateOf<List<Pair<String, String>>>(emptyList())
    private var selectedAppPackages by mutableStateOf<Set<String>>(emptySet())
    private var relockDelaySeconds by mutableIntStateOf(JarvisAccessibilityService.DEFAULT_RELOCK_DELAY_SECONDS)
    private var showAppPicker by mutableStateOf(false)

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
        appLockTargetPackage = intent.getStringExtra(JarvisAccessibilityService.EXTRA_APP_LOCK_PACKAGE)
        val appLockPrefs = getSharedPreferences(JarvisAccessibilityService.LOCK_PREFS, MODE_PRIVATE)
        selectedAppPackages = appLockPrefs.getStringSet(JarvisAccessibilityService.KEY_SELECTED_APPS, emptySet())?.toSet() ?: emptySet()
        relockDelaySeconds = appLockPrefs.getInt(
            JarvisAccessibilityService.KEY_RELOCK_DELAY_SECONDS,
            JarvisAccessibilityService.DEFAULT_RELOCK_DELAY_SECONDS
        ).coerceIn(0, JarvisAccessibilityService.MAX_RELOCK_DELAY_SECONDS)
        installedApps = loadLaunchableApps()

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
                            Divider()
                            Text("قفل برنامه‌های انتخابی شیائومی", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "قفل و اثر انگشت را شیائومی انجام می‌دهد؛ MX5 فقط بعد از بازشدن برنامه سؤال صوتی می‌پرسد.",
                                style = MaterialTheme.typography.bodySmall
                            )
                            OutlinedButton(onClick = { showAppPicker = true }, modifier = Modifier.fillMaxWidth()) {
                                Text("انتخاب برنامه‌ها (" + selectedAppPackages.size + ")")
                            }
                            Text("مهلت قفل مجدد پس از خروج: ${formatDelay(relockDelaySeconds)}")
                            Slider(
                                value = relockDelaySeconds.toFloat(),
                                onValueChange = { relockDelaySeconds = it.toInt().coerceIn(0, 300) },
                                valueRange = 0f..300f,
                                steps = 29
                            )
                            Text("برای فعال‌شدن قفل برنامه‌ها، سرویس دسترس‌پذیری MX5 باید روشن باشد.")
                            OutlinedButton(
                                onClick = { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("رفتن به تنظیمات دسترس‌پذیری") }
                            if (showAppPicker) {
                                AlertDialog(
                                    onDismissRequest = { showAppPicker = false },
                                    title = { Text("برنامه‌های نصب‌شده") },
                                    text = {
                                        LazyColumn(Modifier.heightIn(max = 420.dp)) {
                                            items(installedApps, key = { it.first }) { app ->
                                                Row(
                                                    Modifier.fillMaxWidth().padding(vertical = 6.dp),
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    Checkbox(
                                                        checked = app.first in selectedAppPackages,
                                                        onCheckedChange = { checked ->
                                                            selectedAppPackages = if (checked) selectedAppPackages + app.first
                                                            else selectedAppPackages - app.first
                                                        }
                                                    )
                                                    Text(app.second, modifier = Modifier.weight(1f))
                                                }
                                            }
                                        }
                                    },
                                    confirmButton = {
                                        TextButton(onClick = { showAppPicker = false }) { Text("تمام") }
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
        if (appLockTargetPackage != null) {
            window.decorView.post { beginEntry() }
        }
    }

    private fun loadLaunchableApps(): List<Pair<String, String>> {
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return packageManager.queryIntentActivities(launcherIntent, PackageManager.MATCH_ALL)
            .mapNotNull { info: ResolveInfo ->
                val pkg = info.activityInfo?.packageName ?: return@mapNotNull null
                if (pkg == packageName) return@mapNotNull null
                pkg to info.loadLabel(packageManager).toString()
            }
            .distinctBy { it.first }
            .sortedBy { it.second.lowercase(Locale.ROOT) }
    }

    private fun formatDelay(seconds: Int): String = when {
        seconds == 0 -> "فوری"
        seconds < 60 -> "$seconds ثانیه"
        seconds % 60 == 0 -> "${seconds / 60} دقیقه"
        else -> "${seconds / 60} دقیقه و ${seconds % 60} ثانیه"
    }

    private fun saveSettings() {
        prefs.edit()
            .putString("question", question.trim())
            .putString("answer", answer.trim())
            .putInt("timeout_seconds", timeoutSeconds.coerceIn(5, 30))
            .putBoolean("enabled", enabled)
            .apply()
        getSharedPreferences(JarvisAccessibilityService.LOCK_PREFS, MODE_PRIVATE).edit()
            .putStringSet(JarvisAccessibilityService.KEY_SELECTED_APPS, selectedAppPackages.toSet())
            .putInt(JarvisAccessibilityService.KEY_RELOCK_DELAY_SECONDS, relockDelaySeconds.coerceIn(0, 300))
            .putBoolean(JarvisAccessibilityService.KEY_VOICE_LOCK_ENABLED, enabled)
            .apply()
        if (!enabled) {
            getSharedPreferences(JarvisAccessibilityService.LOCK_PREFS, MODE_PRIVATE).edit()
                .remove(JarvisAccessibilityService.KEY_ALLOWED_PACKAGE)
                .apply()
        }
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
        // Xiaomi's native App Lock already handled the biometric step.
        // For selected apps, MX5 performs only the spoken challenge.
        if (appLockTargetPackage != null) {
            askVoiceChallenge()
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
                    if (appLockTargetPackage != null) closeProtectedSpace("تأیید انجام نشد؛ برنامه بسته ماند.")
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
                        recognizer?.destroy()
                        recognizer = null
                        val target = appLockTargetPackage
                        if (target != null) {
                            val accessibility = JarvisAccessibilityService.instance
                            if (accessibility == null) {
                                closeProtectedSpace("سرویس قفل MX5 فعال نیست؛ برنامه بسته ماند.")
                            } else {
                                if (accessibility.completeAppChallenge(target)) {
                                    appLockTargetPackage = null
                                    finish()
                                } else {
                                    closeProtectedSpace("درخواست قفل معتبر نبود؛ برنامه بسته ماند.")
                                }
                            }
                        } else {
                            inProtectedSpace = true
                            status = "پاسخ صحیح بود؛ دسترسی باز شد."
                        }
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
        val target = appLockTargetPackage
        if (target != null) {
            val accessibility = JarvisAccessibilityService.instance
            if (accessibility != null) {
                accessibility.failAppChallenge(target)
            } else {
                runCatching {
                    startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }
            appLockTargetPackage = null
            waitingForAnswer = false
            cancelTimeout()
            runCatching { recognizer?.cancel(); recognizer?.destroy() }
            recognizer = null
            finish()
            return
        }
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
                if (appLockTargetPackage != null) {
                    closeProtectedSpace("مجوز میکروفون داده نشد؛ برنامه بسته ماند.")
                } else {
                    status = "مجوز میکروفون داده نشد؛ ورود انجام نشد."
                }
            }
        }
    }

    override fun onInit(statusCode: Int) {
        ttsReady = statusCode == TextToSpeech.SUCCESS
        if (ttsReady) tts?.language = Locale.forLanguageTag("fa-IR")
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (appLockTargetPackage != null) {
            closeProtectedSpace("ورود لغو شد؛ برنامه بسته ماند.")
        } else {
            super.onBackPressed()
        }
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
