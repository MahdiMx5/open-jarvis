package com.openjarvis.local

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import java.util.Locale

/**
 * Routes local audio to the user's chosen music app.
 * The Android resolver handles first-time selection; a spoken app name can
 * override and persist the choice for MX5.
 */
object MusicPlayerRouter {
    private const val PREFS = "mx5_music_player"
    private const val KEY_PACKAGE = "preferred_package"

    fun requestedPlayerName(command: String): String? {
        val pattern = Regex("(?:با|از طریق)\\s+([\\p{L}\\p{N}._ -]+?)\\s+(?:پخش کن|پخشش کن|بذار|بزار)")
        return pattern.find(command)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotBlank() }
    }

    fun stripPlayerClause(command: String): String {
        val pattern = Regex("(?:با|از طریق)\\s+[\\p{L}\\p{N}._ -]+?\\s+(?:پخش کن|پخشش کن|بذار|بزار)")
        return command.replace(pattern, " ").replace(Regex("\\s+"), " ").trim()
    }

    /**
     * If a player is named, resolve it by its visible app label and remember it.
     * Otherwise use the saved MX5 choice, or let Android show its normal resolver.
     */
    fun createPlaybackIntent(context: Context, audioUri: Uri, requestedName: String? = null): Intent {
        val base = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(audioUri, "audio/*")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val packageName = if (!requestedName.isNullOrBlank()) {
            val handlers = context.packageManager.queryIntentActivities(base, PackageManager.MATCH_DEFAULT_ONLY)
            val needle = normalize(requestedName)
            val match = handlers
                .map { info -> info.activityInfo.packageName to info.loadLabel(context.packageManager).toString() }
                .distinctBy { it.first }
                .sortedBy { if (normalize(it.second) == needle) 0 else 1 }
                .firstOrNull { (pkg, label) ->
                    normalize(label).contains(needle) || normalize(pkg).contains(needle)
                } ?: throw IllegalArgumentException("گوشی برنامهٔ «$requestedName» را به‌عنوان موزیک‌پلیر پیدا نکرد.")
            prefs.edit().putString(KEY_PACKAGE, match.first).apply()
            match.first
        } else {
            prefs.getString(KEY_PACKAGE, null)
        }

        if (packageName.isNullOrBlank()) return base
        val targeted = Intent(base).setPackage(packageName)
        if (targeted.resolveActivity(context.packageManager) != null) return targeted

        prefs.edit().remove(KEY_PACKAGE).apply()
        return base
    }

    fun clearPreferredPlayer(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY_PACKAGE).apply()
    }

    private fun normalize(value: String): String =
        value.lowercase(Locale.ROOT).replace(Regex("[^\\p{L}\\p{N}]+"), "")
}
