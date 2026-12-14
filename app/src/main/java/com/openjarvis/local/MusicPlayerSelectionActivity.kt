package com.openjarvis.local

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast

class MusicPlayerSelectionActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val audioUri = intent.getStringExtra(EXTRA_AUDIO_URI)?.let(Uri::parse)
        val players = MusicPlayerRouter.availablePlayers(this, audioUri)
        if (players.isEmpty()) {
            Toast.makeText(this, "هیچ موزیک‌پلیر سازگاری پیدا نشد.", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        val labels = players.map { it.label }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(if (audioUri == null) "انتخاب موزیک‌پلیر پیش‌فرض" else "با کدام برنامه پخش شود؟")
            .setItems(labels) { _, index ->
                val selected = players[index]
                MusicPlayerRouter.savePreferredPlayer(this, selected.packageName)
                if (audioUri != null) {
                    try {
                        startActivity(MusicPlayerRouter.intentForPackage(this, audioUri, selected.packageName))
                    } catch (_: Exception) {
                        Toast.makeText(this, "برنامه انتخاب شد، اما باز کردن آهنگ ناموفق بود.", Toast.LENGTH_LONG).show()
                    }
                } else {
                    Toast.makeText(this, "موزیک‌پلیر پیش‌فرض ذخیره شد.", Toast.LENGTH_SHORT).show()
                }
                finish()
            }
            .setOnCancelListener { finish() }
            .show()
    }

    companion object {
        const val EXTRA_AUDIO_URI = "com.openjarvis.extra.AUDIO_URI"
    }
}
