package com.openjarvis.local

import com.openjarvis.memory.LongTermMemoryStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MusicPlayerRouterTest {
    @Test
    fun parsesPersianNamedPlayer() {
        assertEquals("Spotify", MusicPlayerRouter.requestedPlayerName("آهنگ موردنظر رو با Spotify پخش کن"))
    }

    @Test
    fun parsesGermanNamedPlayer() {
        assertEquals("Spotify", MusicPlayerRouter.requestedPlayerName("das Lied mit Spotify abspielen"))
    }

    @Test
    fun parsesSpanishNamedPlayer() {
        assertEquals("Spotify", MusicPlayerRouter.requestedPlayerName("la canción con Spotify reproducir"))
    }

    @Test
    fun removesNamedPlayerClauseFromTrackSearch() {
        assertEquals("آهنگ موردنظر رو", MusicPlayerRouter.stripPlayerClause("آهنگ موردنظر رو با Spotify پخش کن"))
    }

    @Test
    fun recognizesChangePlayerCommand() {
        assertTrue(MusicPlayerRouter.isChangePlayerCommand("موزیک‌پلیر رو عوض کن"))
    }

    @Test
    fun storesExplicitPreferenceCorrections() {
        val note = LongTermMemoryStore.extractLearningRequest("از این به بعد جواب‌ها رو کوتاه بده")
        assertEquals("ترجیح یا اصلاح صریح کاربر: جواب‌ها رو کوتاه بده", note)
    }

    @Test
    fun rejectsCredentialLearning() {
        assertNull(LongTermMemoryStore.extractLearningRequest("از این به بعد رمز عبور من را نگه دار"))
    }
}
