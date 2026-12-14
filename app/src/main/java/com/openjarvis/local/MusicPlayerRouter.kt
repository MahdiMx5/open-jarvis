package com.openjarvis.local

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import java.util.Locale

object MusicPlayerRouter {
    private const val PREFS = "mx5_music_player"
    private const val KEY_PACKAGE = "preferred_package"

    data class Player(val packageName: String, val label: String)

    fun requestedPlayerName(command: String): String? {
        val pattern = Regex("(?:با|از طریق|with|using|con|mediante|mit|über)\\s+([\\p{L}\\p{N}._ -]+?)\\s+(?:پخش کن|پخشش کن|بذار|بزار|play|reproduce|reproducir|abspielen)")
        return pattern.find(command)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotBlank() }
    }

    fun stripPlayerClause(command: String): String {
        val pattern = Regex("(?:با|از طریق|with|using|con|mediante|mit|über)\\s+[\\p{L}\\p{N}._ -]+?\\s+(?:پخش کن|پخشش کن|بذار|بزار|play|reproduce|reproducir|abspielen)")
        return command.replace(pattern, " ").replace(Regex("\\s+"), " ").trim()
    }

    fun isChangePlayerCommand(command: String): Boolean {
        val value = command.lowercase(Locale.ROOT)
        return listOf("موزیک‌پلیر رو عوض کن", "موزیک پلیر رو عوض کن", "پلیر موسیقی رو عوض کن",
            "پخش‌کننده موسیقی رو عوض کن", "change music player", "change my music player",
            "cambiar reproductor de música", "musikplayer ändern").any { value.contains(it) }
    }

    fun preferredPlayerPackage(context: Context): String? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_PACKAGE, null)

    fun savePreferredPlayer(context: Context, packageName: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_PACKAGE, packageName).apply()
    }

    fun clearPreferredPlayer(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY_PACKAGE).apply()
    }

    fun selectionIntent(context: Context, audioUri: Uri? = null): Intent =
        Intent(context, MusicPlayerSelectionActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            audioUri?.let { putExtra(MusicPlayerSelectionActivity.EXTRA_AUDIO_URI, it.toString()) }
        }

    fun availablePlayers(context: Context, audioUri: Uri? = null): List<Player> {
        val probe = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(audioUri ?: Uri.parse("content://com.openjarvis.music/selection"), "audio/*")
        }
        return context.packageManager.queryIntentActivities(probe, PackageManager.MATCH_DEFAULT_ONLY)
            .map { Player(it.activityInfo.packageName, it.loadLabel(context.packageManager).toString()) }
            .distinctBy { it.packageName }
            .sortedBy { it.label.lowercase(Locale.ROOT) }
    }

    fun intentForPackage(context: Context, audioUri: Uri, packageName: String): Intent {
        val base = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(audioUri, "audio/*")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            setPackage(packageName)
        }
        if (base.resolveActivity(context.packageManager) == null) {
            throw IllegalStateException("موزیک‌پلیر انتخاب‌شده نصب نیست یا دیگر از این فایل پشتیبانی نمی‌کند. از فرمان «موزیک‌پلیر رو عوض کن» استفاده کن.")
        }
        return base
    }

    fun createPlaybackIntent(context: Context, audioUri: Uri, requestedName: String? = null): Intent {
        val packageName = if (!requestedName.isNullOrBlank()) {
            val needle = normalize(requestedName)
            val match = availablePlayers(context, audioUri).firstOrNull {
                normalize(it.label) == needle || normalize(it.packageName) == needle
            } ?: availablePlayers(context, audioUri).firstOrNull {
                normalize(it.label).contains(needle) || normalize(it.packageName).contains(needle)
            } ?: throw IllegalArgumentException("برنامهٔ «$requestedName» به‌عنوان موزیک‌پلیر پیدا نشد.")
            savePreferredPlayer(context, match.packageName)
            match.packageName
        } else {
            preferredPlayerPackage(context)
                ?: throw IllegalStateException("هنوز موزیک‌پلیر انتخاب نشده است؛ ابتدا یکی را انتخاب کن.")
        }
        return intentForPackage(context, audioUri, packageName)
    }

    private fun normalize(value: String): String =
        value.lowercase(Locale.ROOT).replace(Regex("[^\\p{L}\\p{N}]+"), "")
}
