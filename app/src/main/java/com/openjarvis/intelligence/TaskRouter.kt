package com.openjarvis.intelligence

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

class TaskRouter(private val context: Context) {
    
    private val analyzer = AppAnalyzer(context)
    
    suspend fun analyze(command: String): ExecutionPlan = withContext(Dispatchers.IO) {
        val lower = command.lowercase(Locale.ROOT)
        val neededCaps = detectNeededCapabilities(lower)
        val targetCategory = detectTargetCategory(lower)
        
        val candidates = analyzer.getAllSortedByTrust()
            .filter { entity ->
                (targetCategory.isEmpty() || entity.category == targetCategory) ||
                neededCaps.any { cap -> entity.capabilities.contains(cap.name) }
            }
            .take(5)
        
        if (candidates.isEmpty()) {
            return@withContext ExecutionPlan(
                steps = emptyList(),
                reasoning = "No matching apps found, using default behavior"
            )
        }
        
        val scoring = candidates.mapIndexed { index, entity ->
            val trustScore = entity.trustScore * 0.4f
            val capMatch = if (neededCaps.any { entity.capabilities.contains(it.name) }) 0.4f else 0f
            val recency = (1f - index * 0.2f).coerceAtLeast(0f) * 0.2f
            val total = trustScore + capMatch + recency
            
            ScoredApp(
                packageName = entity.packageName,
                appName = entity.appName,
                score = total,
                isAIApp = entity.isAIApp
            )
        }.sortedByDescending { it.score }
        
        val topApp = scoring.firstOrNull()
        val reasoning = buildString {
            append("Selected ${topApp?.appName} (score: ${String.format("%.2f", topApp?.score ?: 0f)})")
            if (scoring.size > 1) {
                append(". Alternatives: ${scoring.drop(1).take(2).joinToString { it.appName }}")
            }
        }
        
        val steps = if (topApp != null) {
            listOf(
                ExecutionStep(
                    appPackage = topApp.packageName,
                    appLabel = topApp.appName,
                    stepType = StepType.OPEN_APP
                )
            )
        } else emptyList()
        
        ExecutionPlan(
            steps = steps,
            reasoning = reasoning,
            scoredApps = scoring
        )
    }
    
    private fun detectNeededCapabilities(command: String): List<Capability> {
        val caps = mutableListOf<Capability>()
        
        when {
            command.contains("search") || command.contains("buscar") || command.contains("busca") || command.contains("suchen") || command.contains("suche") || command.contains("جستجو") || command.contains("جست‌وجو") || command.contains("سرچ") -> caps.add(Capability.SEARCH)
            command.contains("ask ai") || command.contains("ask chat") || command.contains("reason") || command.contains("inteligencia artificial") || command.contains("künstliche intelligenz") || command.contains("هوش مصنوعی") -> caps.add(Capability.AI_REASONING)
            command.contains("message") || command.contains("send") || command.contains("text to") || command.contains("mensaje") || command.contains("enviar") || command.contains("nachricht") || command.contains("senden") || command.contains("پیام") || command.contains("ارسال") || command.contains("واتساپ") || command.contains("تلگرام") -> caps.add(Capability.MESSAGING)
            command.contains("read") || command.contains("file") || command.contains("leer") || command.contains("archivo") || command.contains("datei") || command.contains("lesen") || command.contains("فایل") || command.contains("بخون") -> caps.add(Capability.FILE_READ)
            command.contains("write") || command.contains("save") || command.contains("note") || command.contains("escribir") || command.contains("guardar") || command.contains("schreiben") || command.contains("speichern") || command.contains("notiz") || command.contains("بنویس") || command.contains("ذخیره") || command.contains("یادداشت") -> caps.add(Capability.FILE_WRITE)
            command.contains("navigate") || command.contains("direction") || command.contains("directions to") || command.contains("ruta") || command.contains("direcciones") || command.contains("navigation") || command.contains("route") || command.contains("مسیریابی") || command.contains("مسیر") -> caps.add(Capability.NAVIGATION)
            command.contains("pay") || command.contains("payment") || command.contains("buy") || command.contains("pagar") || command.contains("comprar") || command.contains("zahlen") || command.contains("kaufen") || command.contains("پرداخت") || command.contains("خرید") -> caps.add(Capability.PAYMENT)
            command.contains("music") || command.contains("play") || command.contains("música") || command.contains("reproducir") || command.contains("musik") || command.contains("abspielen") || command.contains("موزیک") || command.contains("آهنگ") || command.contains("پخش") -> caps.add(Capability.MEDIA_PLAY)
            command.contains("browse") || command.contains("web") || command.contains("internet") || command.contains("navegar") || command.contains("browser") || command.contains("اینترنت") || command.contains("مرورگر") -> caps.add(Capability.WEB_BROWSE)
            command.contains("photo") || command.contains("capture") || command.contains("camera") || command.contains("foto") || command.contains("cámara") || command.contains("kamera") || command.contains("عکس") || command.contains("دوربین") -> caps.add(Capability.IMAGE_CAPTURE)
            command.contains("email") || command.contains("mail") || command.contains("correo") || command.contains("e-mail") || command.contains("ایمیل") -> caps.add(Capability.EMAIL)
            command.contains("calendar") || command.contains("schedule") || command.contains("calendario") || command.contains("agenda") || command.contains("kalender") || command.contains("termin") || command.contains("تقویم") || command.contains("قرار") -> caps.add(Capability.CALENDAR)
            command.contains("translate") || command.contains("traducir") || command.contains("übersetzen") || command.contains("ترجمه") -> caps.add(Capability.TRANSLATE)
        }
        
        if (caps.isEmpty()) caps.add(Capability.AI_REASONING)
        
        return caps
    }
    
    private fun detectTargetCategory(command: String): String {
        return when {
            command.contains("message") || command.contains("text to") || command.contains("whatsapp") || command.contains("mensaje") || command.contains("nachricht") || command.contains("پیام") || command.contains("واتساپ") || command.contains("تلگرام") -> "COMMUNICATION"
            command.contains("social") || command.contains("post") || command.contains("facebook") || command.contains("publicar") || command.contains("beitrag") || command.contains("شبکه اجتماعی") -> "SOCIAL"
            command.contains("search") || command.contains("browse") || command.contains("buscar") || command.contains("suchen") || command.contains("جستجو") || command.contains("سرچ") || command.contains("مرورگر") -> "BROWSER"
            command.contains("music") || command.contains("spotify") || command.contains("música") || command.contains("musik") || command.contains("موزیک") || command.contains("آهنگ") -> "ENTERTAINMENT"
            command.contains("maps") || command.contains("navigate") || command.contains("navegar") || command.contains("navigation") || command.contains("مسیریابی") || command.contains("نقشه") -> "UTILITIES"
            command.contains("drive") || command.contains("docs") || command.contains("document") || command.contains("سند") || command.contains("مدرک") -> "PRODUCTIVITY"
            command.contains("shop") || command.contains("buy") || command.contains("comprar") || command.contains("kaufen") || command.contains("خرید") -> "SHOPPING"
            command.contains("email") || command.contains("mail") || command.contains("correo") || command.contains("ایمیل") -> "EMAIL"
            command.contains("calendar") || command.contains("schedule") || command.contains("calendario") || command.contains("kalender") || command.contains("تقویم") -> "CALENDAR"
            command.contains("note") || command.contains("keep") || command.contains("nota") || command.contains("notiz") || command.contains("یادداشت") -> "NOTES"
            else -> ""
        }
    }
    
    data class ScoredApp(
        val packageName: String,
        val appName: String,
        val score: Float,
        val isAIApp: Boolean
    )
}