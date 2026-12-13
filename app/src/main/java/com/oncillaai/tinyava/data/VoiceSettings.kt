package com.oncillaai.tinyava.data

/** TinyAva v2 Persian speaker IDs from the model card. */
enum class AvaPersianVoice(val onnxId: Long) {
    PARISA(0L),
    MANA(2L)
}

data class DictEntry(
    val source: String,
    val replacement: String,
    val note: String = ""
)

/** Minimal runtime settings used by the embedded offline synthesizer. */
data class SettingsState(
    val persianVoice: AvaPersianVoice = AvaPersianVoice.PARISA,
    val speed: Float = 0.96f,
    val pitchSemitones: Float = 0.0f,
    val pitchRange: Float = 1.0f,
    val convertNumbers: Boolean = true,
    val enableEnglishVoice: Boolean = true,
    val convertEnglishUi: Boolean = true,
    val enablePhraseCache: Boolean = true,
    val customDictionary: List<DictEntry> = emptyList()
)
