package com.openjarvis.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Intent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.os.Handler
import android.os.Looper

class JarvisAccessibilityService : AccessibilityService() {

    private val lockHandler = Handler(Looper.getMainLooper())
    private var relockRunnable: Runnable? = null
    private var lastProtectedPackage: String? = null
    private var lastObservedPackage: String? = null
    private var challengePackage: String? = null
    private val lockPrefs by lazy { getSharedPreferences(LOCK_PREFS, MODE_PRIVATE) }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        val info = AccessibilityServiceInfo().apply {
            eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or
                AccessibilityEvent.TYPE_WINDOWS_CHANGED
            feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC
            flags = AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            notificationTimeout = 100
        }
        serviceInfo = info
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val foreground = event?.packageName?.toString()?.takeIf { it.isNotBlank() } ?: return
        if (foreground == lastObservedPackage) return
        val previousForeground = lastObservedPackage
        lastObservedPackage = foreground

        val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val homePackage = packageManager.resolveActivity(homeIntent, 0)?.activityInfo?.packageName
        if (foreground == homePackage && challengePackage != null) {
            challengePackage = null
        }

        val allowedBeforeEvent = lockPrefs.getString(KEY_ALLOWED_PACKAGE, null)
        if (foreground == packageName) {
            if (allowedBeforeEvent != null && lastProtectedPackage == allowedBeforeEvent &&
                previousForeground == allowedBeforeEvent) {
                scheduleRelock(lockPrefs.getInt(KEY_RELOCK_DELAY_SECONDS, DEFAULT_RELOCK_DELAY_SECONDS))
            }
            return
        }

        val selected = lockPrefs.getStringSet(KEY_SELECTED_APPS, emptySet()).orEmpty()
        if (foreground in selected && !lockPrefs.getBoolean(KEY_VOICE_LOCK_ENABLED, true)) return
        val allowed = lockPrefs.getString(KEY_ALLOWED_PACKAGE, null)

        if (foreground in selected) {
            cancelRelock()
            if (allowed == foreground) {
                lastProtectedPackage = foreground
                return
            }
            if (challengePackage == foreground) return

            // Switching directly from one protected app to another invalidates the old session.
            if (lastProtectedPackage != null && lastProtectedPackage != foreground) {
                lockPrefs.edit().remove(KEY_ALLOWED_PACKAGE).apply()
            }
            lastProtectedPackage = foreground
            challengePackage = foreground
            try {
                startActivity(Intent(this, com.openjarvis.security.ProtectedSpaceActivity::class.java).apply {
                    putExtra(EXTRA_APP_LOCK_PACKAGE, foreground)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                })
            } catch (_: Exception) {
                challengePackage = null
                performGlobalAction(GLOBAL_ACTION_HOME)
            }
            return
        }

        // Do not count MX5's own challenge/settings screens as leaving the protected app.
        if (allowed != null && lastProtectedPackage == allowed && previousForeground == allowed) {
            scheduleRelock(lockPrefs.getInt(KEY_RELOCK_DELAY_SECONDS, DEFAULT_RELOCK_DELAY_SECONDS))
        }
    }

    private fun scheduleRelock(delaySeconds: Int) {
        cancelRelock()
        val allowed = lockPrefs.getString(KEY_ALLOWED_PACKAGE, null) ?: return
        if (delaySeconds <= 0) {
            lockPrefs.edit().remove(KEY_ALLOWED_PACKAGE).apply()
            return
        }
        val task = Runnable {
            if (lockPrefs.getString(KEY_ALLOWED_PACKAGE, null) == allowed) {
                lockPrefs.edit().remove(KEY_ALLOWED_PACKAGE).apply()
            }
            relockRunnable = null
        }
        relockRunnable = task
        lockHandler.postDelayed(task, delaySeconds.coerceIn(0, MAX_RELOCK_DELAY_SECONDS) * 1000L)
    }

    private fun cancelRelock() {
        relockRunnable?.let(lockHandler::removeCallbacks)
        relockRunnable = null
    }

    fun completeAppChallenge(targetPackage: String): Boolean {
        if (targetPackage.isBlank() || challengePackage != targetPackage) return false
        lockPrefs.edit().putString(KEY_ALLOWED_PACKAGE, targetPackage).apply()
        challengePackage = null
        lastProtectedPackage = targetPackage
        cancelRelock()
        return true
    }

    fun failAppChallenge(targetPackage: String?) {
        if (targetPackage == null || challengePackage == targetPackage) {
            challengePackage = null
            lockPrefs.edit().remove(KEY_ALLOWED_PACKAGE).apply()
            lastProtectedPackage = null
            performGlobalAction(GLOBAL_ACTION_HOME)
        }
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        cancelRelock()
        instance = null
        super.onDestroy()
    }

    fun openAppByPackage(packageName: String): Boolean {
        if (packageName.isBlank()) return false
        val intent = packageManager.getLaunchIntentForPackage(packageName) ?: return false
        return try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(intent)
            true
        } catch (_: Exception) { false }
    }

    fun openAppByLabel(label: String): Boolean {
        val intent = Intent(Intent.ACTION_MAIN, null).addCategory(Intent.CATEGORY_LAUNCHER)
        val normalizedLabel = label.lowercase()
        for (app in packageManager.queryIntentActivities(intent, 0)) {
            val appLabel = app.loadLabel(packageManager).toString().lowercase()
            if (appLabel.contains(normalizedLabel) || normalizedLabel.contains(appLabel)) {
                return openAppByPackage(app.activityInfo.packageName)
            }
        }
        return false
    }

    fun tapByText(text: String): Boolean {
        val rootNode = rootInActiveWindow ?: return false
        val node = findNodeByText(rootNode, text)
        val result = node?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
        node?.recycle()
        rootNode.recycle()
        return result
    }

    fun typeText(text: String): Boolean {
        val rootNode = rootInActiveWindow ?: return false
        val focused = rootNode.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        val result = if (focused != null) {
            val arguments = android.os.Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)
        } else false
        focused?.recycle()
        rootNode.recycle()
        return result
    }

    fun getActivePackageName(): String? {
        val root = rootInActiveWindow ?: return null
        return try { root.packageName?.toString() } finally { root.recycle() }
    }

    fun pressBack() = performGlobalAction(GLOBAL_ACTION_BACK)
    fun pressHome() = performGlobalAction(GLOBAL_ACTION_HOME)
    fun pressRecents() = performGlobalAction(GLOBAL_ACTION_RECENTS)

    private fun findNodeByText(root: AccessibilityNodeInfo, text: String): AccessibilityNodeInfo? {
        val normalizedText = text.trim().lowercase()
        if (normalizedText.isEmpty()) return null
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            val nodeText = node.text?.toString()?.lowercase()
            val contentDesc = node.contentDescription?.toString()?.lowercase()
            if ((nodeText?.contains(normalizedText) == true ||
                    contentDesc?.contains(normalizedText) == true) &&
                node.isClickable && node.isVisibleToUser
            ) {
                val result = AccessibilityNodeInfo.obtain(node)
                if (node !== root) node.recycle()
                while (queue.isNotEmpty()) queue.removeFirst().recycle()
                return result
            }
            for (i in 0 until node.childCount) node.getChild(i)?.let(queue::add)
            if (node !== root) node.recycle()
        }
        return null
    }

    companion object {
        const val EXTRA_APP_LOCK_PACKAGE = "app_lock_package"
        const val LOCK_PREFS = "mx5_app_lock"
        const val KEY_SELECTED_APPS = "selected_packages"
        const val KEY_ALLOWED_PACKAGE = "allowed_package"
        const val KEY_RELOCK_DELAY_SECONDS = "relock_delay_seconds"
        const val KEY_VOICE_LOCK_ENABLED = "voice_lock_enabled"
        const val DEFAULT_RELOCK_DELAY_SECONDS = 10
        const val MAX_RELOCK_DELAY_SECONDS = 300

        var instance: JarvisAccessibilityService? = null
            private set
    }
}
