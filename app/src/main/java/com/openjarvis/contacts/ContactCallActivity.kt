package com.openjarvis.contacts

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.ContactsContract
import android.speech.tts.TextToSpeech
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import java.util.Locale
import com.openjarvis.voice.VoiceManager

class ContactCallActivity : Activity() {
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var voiceManager: VoiceManager? = null
    private var requestedName = ""
    private var pendingCallNumber: String? = null

    data class ContactNumber(val name: String, val number: String)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestedName = intent.getStringExtra(EXTRA_NAME).orEmpty().trim()
        voiceManager = runCatching { VoiceManager(this) }.getOrNull()
        tts = TextToSpeech(this) { status ->
            ttsReady = status == TextToSpeech.SUCCESS
            if (ttsReady) tts?.language = Locale("fa", "IR")
        }
        if (requestedName.isBlank()) {
            announceAndFinish("نام مخاطب مشخص نیست.")
            return
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.READ_CONTACTS), REQUEST_CONTACTS)
        } else {
            findMatches()
        }
    }

    private fun findMatches() {
        val matches = mutableListOf<ContactNumber>()
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER
        )
        val cursor = contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            projection,
            null,
            null,
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " COLLATE NOCASE ASC"
        )
        cursor?.use {
            val nameColumn = it.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
            val numberColumn = it.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
            while (it.moveToNext()) {
                val name = it.getString(nameColumn).orEmpty()
                val number = it.getString(numberColumn).orEmpty()
                if (name.isNotBlank() && number.isNotBlank() && normalize(name).contains(normalize(requestedName))) {
                    matches += ContactNumber(name, number)
                }
            }
        }
        val unique = matches.distinctBy { normalize(it.name) + "|" + it.number }
        when {
            unique.isEmpty() -> announceAndFinish("مخاطبی با نام $requestedName در فهرست مخاطبان پیدا نشد.")
            unique.size == 1 -> confirmCall(unique.first())
            else -> AlertDialog.Builder(this)
                .setTitle("کدام مخاطب؟")
                .setItems(unique.map { it.name + "، " + it.number }.toTypedArray()) { _, index ->
                    confirmCall(unique[index])
                }
                .setOnCancelListener { finish() }
                .show()
        }
    }

    private fun confirmCall(contact: ContactNumber) {
        announce("مخاطب انتخاب‌شده: ${contact.name}، شماره ${contact.number}.")
        AlertDialog.Builder(this)
            .setTitle("تأیید تماس")
            .setMessage("با ${contact.name} به شمارهٔ ${contact.number} تماس گرفته شود؟")
            .setPositiveButton("تماس بگیر") { _, _ -> requestCallPermissionOrDial(contact.number) }
            .setNegativeButton("لغو") { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .show()
    }

    private fun requestCallPermissionOrDial(number: String) {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED) {
            placeCall(number)
        } else {
            pendingCallNumber = number
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.CALL_PHONE), REQUEST_CALL)
        }
    }

    private fun placeCall(number: String) {
        try {
            startActivity(Intent(Intent.ACTION_CALL, Uri.fromParts("tel", number, null)))
        } catch (_: SecurityException) {
            openDialer(number)
        } finally {
            finish()
        }
    }

    private fun openDialer(number: String) {
        startActivity(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", number, null)))
    }

    private fun announce(message: String) {
        if (voiceManager != null) voiceManager?.testSpeak(message)
        else if (ttsReady) tts?.speak(message, TextToSpeech.QUEUE_FLUSH, null, "mx5_contact")
    }

    private fun announceAndFinish(message: String) {
        announce(message)
        AlertDialog.Builder(this).setMessage(message).setPositiveButton("باشه") { _, _ -> finish() }.show()
    }

    private fun normalize(value: String): String =
        value.lowercase(Locale.ROOT).replace(Regex("[^\\p{L}\\p{N}]"), "")

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        when (requestCode) {
            REQUEST_CONTACTS -> {
                if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) findMatches()
                else announceAndFinish("برای پیدا کردن مخاطب، مجوز مخاطبان لازم است.")
            }
            REQUEST_CALL -> {
                val number = pendingCallNumber
                if (number != null && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) placeCall(number)
                else if (number != null) {
                    openDialer(number)
                    finish()
                }
            }
        }
    }

    override fun onDestroy() {
        voiceManager?.stopSpeaking()
        tts?.stop()
        tts?.shutdown()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_NAME = "com.openjarvis.contacts.NAME"
        private const val REQUEST_CONTACTS = 5103
        private const val REQUEST_CALL = 5104
    }
}
