package com.openjarvis.intelligence

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class TaskRouter(private val context: Context) {
    
    private val analyzer = AppAnalyzer(context)
    
    suspend fun analyze(command: String): ExecutionPlan = withContext(Dispatchers.IO) {
        val lower = command.lowercase()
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
            command.contains("search") || command.contains("جستجو") || command.contains("جست‌وجو") || command.contains("سرچ") -> caps.add(Capability.SEARCH)
            command.contains("ask ai") || command.contains("ask chat") || command.contains("reason") || command.contains("هوش مصنوعی") -> caps.add(Capability.AI_REASONING)
            command.contains("message") || command.contains("send") || command.contains("text to") || command.contains("پیام") || command.contains("ارسال") || command.contains("واتساپ") || command.contains("تلگرام") -> caps.add(Capability.MESSAGING)
            command.contains("read") || command.contains("file") || command.contains("فایل") || command.contains("بخون") -> caps.add(Capability.FILE_READ)
            command.contains("write") || command.contains("save") || command.contains("note") || command.contains("بنویس") || command.contains("ذخیره") || command.contains("یادداشت") -> caps.add(Capability.FILE_WRITE)
            command.contains("navigate") || command.contains("direction") || command.contains("directions to") || command.contains("مسیریابی") || command.contains("مسیر") -> caps.add(Capability.NAVIGATION)
            command.contains("pay") || command.contains("payment") || command.contains("buy") || command.contains("پرداخت") || command.contains("خرید") -> caps.add(Capability.PAYMENT)
            command.contains("music") || command.contains("play") || command.contains("موزیک") || command.contains("آهنگ") || command.contains("پخش") -> caps.add(Capability.MEDIA_PLAY)
            command.contains("browse") || command.contains("web") || command.contains("internet") || command.contains("اینترنت") || command.contains("مرورگر") -> caps.add(Capability.WEB_BROWSE)
            command.contains("photo") || command.contains("capture") || command.contains("camera") || command.contains("عکس") || command.contains("دوربین") -> caps.add(Capability.IMAGE_CAPTURE)
            command.contains("email") || command.contains("mail") || command.contains("ایمیل") -> caps.add(Capability.EMAIL)
            command.contains("calendar") || command.contains("schedule") || command.contains("تقویم") || command.contains("قرار") -> caps.add(Capability.CALENDAR)
            command.contains("translate") || command.contains("ترجمه") -> caps.add(Capability.TRANSLATE)
        }
        
        if (caps.isEmpty()) caps.add(Capability.AI_REASONING)
        
        return caps
    }
    
    private fun detectTargetCategory(command: String): String {
        return when {
            command.contains("message") || command.contains("text to") || command.contains("whatsapp") || command.contains("پیام") || command.contains("واتساپ") || command.contains("تلگرام") -> "COMMUNICATION"
            command.contains("social") || command.contains("post") || command.contains("facebook") || command.contains("شبکه اجتماعی") -> "SOCIAL"
            command.contains("search") || command.contains("browse") || command.contains("جستجو") || command.contains("سرچ") || command.contains("مرورگر") -> "BROWSER"
            command.contains("music") || command.contains("spotify") || command.contains("موزیک") || command.contains("آهنگ") -> "ENTERTAINMENT"
            command.contains("maps") || command.contains("navigate") || command.contains("مسیریابی") || command.contains("نقشه") -> "UTILITIES"
            command.contains("drive") || command.contains("docs") || command.contains("document") || command.contains("سند") || command.contains("مدرک") -> "PRODUCTIVITY"
            command.contains("shop") || command.contains("buy") || command.contains("خرید") -> "SHOPPING"
            command.contains("email") || command.contains("mail") || command.contains("ایمیل") -> "EMAIL"
            command.contains("calendar") || command.contains("schedule") || command.contains("تقویم") -> "CALENDAR"
            command.contains("note") || command.contains("keep") || command.contains("یادداشت") -> "NOTES"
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