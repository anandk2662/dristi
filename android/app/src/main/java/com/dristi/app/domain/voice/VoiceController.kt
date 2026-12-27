package com.dristi.app.domain.voice

import com.dristi.app.data.voice.SarvamVoiceConfig

data class VoiceStateSnapshot(
    val language: String,
    val languageName: String,
    val locked: Boolean,
    val ttsModel: String,
    val ttsSpeaker: String,
    val sttMode: String,
    val outputMode: String,
    val sessionActive: Boolean,
    val activeConversationId: String? = null,
)

/**
 * Control surface used by LLM voice tools and UI to inspect and update the active voice session.
 * Changes requested during an active turn are queued and applied cleanly between turns.
 */
interface VoiceController {
    fun voiceState(): VoiceStateSnapshot
    fun setLanguage(code: String, lock: Boolean? = null)
    fun setModel(modelId: String, speakerId: String? = null)
    fun setSpeaker(speakerId: String)

    companion object {
        fun defaultSnapshot(
            language: String = SarvamVoiceConfig.ALL_SUPPORTED_LANGUAGES.first(),
            locked: Boolean = false,
            ttsModel: String = SarvamVoiceConfig.TTS_MODEL_V4_FLASH,
            ttsSpeaker: String = SarvamVoiceConfig.DEFAULT_TTS_SPEAKER,
            sttMode: String = SarvamVoiceConfig.STT_MODE,
            outputMode: String = "NATIVE",
            sessionActive: Boolean = false,
            activeConversationId: String? = null,
        ): VoiceStateSnapshot {
            val canonical = SarvamVoiceConfig.normalizeLanguageCode(language)
            return VoiceStateSnapshot(
                language = canonical,
                languageName = SarvamVoiceConfig.languageDisplayName(canonical),
                locked = locked,
                ttsModel = ttsModel,
                ttsSpeaker = ttsSpeaker,
                sttMode = sttMode,
                outputMode = outputMode,
                sessionActive = sessionActive,
                activeConversationId = activeConversationId,
            )
        }
    }
}
