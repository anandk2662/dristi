package com.dristi.app.domain.voice

import com.dristi.app.data.chat.ChatRepository
import com.dristi.app.data.chat.ConversationVoiceSettingsEntity
import com.dristi.app.data.settings.SettingsRepository
import com.dristi.app.data.settings.VoiceSettings
import com.dristi.app.data.voice.SarvamVoiceConfig
import com.dristi.app.data.voice.SttMode
import com.dristi.app.data.voice.VoiceOutputMode
import kotlinx.coroutines.flow.first

/**
 * Resolves effective [VoiceSettings] by merging global defaults from [SettingsRepository]
 * with optional per-conversation overrides stored in [ConversationVoiceSettingsEntity].
 */
class VoiceSettingsResolver(
    private val globalSettingsProvider: suspend () -> VoiceSettings,
    private val conversationOverrideProvider: suspend (String) -> ConversationVoiceSettingsEntity?,
) {
    constructor(
        settingsRepository: SettingsRepository,
        chatRepository: ChatRepository,
    ) : this(
        globalSettingsProvider = { settingsRepository.voiceSettings.first() },
        conversationOverrideProvider = { id -> chatRepository.getVoiceSettings(id) },
    )

    suspend fun resolve(conversationId: String?): VoiceSettings {
        val global = globalSettingsProvider()
        val override = conversationId
            ?.takeIf { it.isNotBlank() }
            ?.let { conversationOverrideProvider(it) }
        return merge(global, override)
    }

    companion object {
        fun merge(
            global: VoiceSettings,
            override: ConversationVoiceSettingsEntity?,
        ): VoiceSettings {
            if (override == null) return global

            val effectiveModel = override.ttsModel
                ?.takeIf { id -> SarvamVoiceConfig.SUPPORTED_TTS_MODELS.any { it.id == id } }
                ?: global.ttsModel

            val rawSpeaker = override.ttsSpeaker?.trim()?.takeIf { it.isNotEmpty() }
                ?: global.ttsSpeaker

            // Guard against mixing bulbul:v3 and bulbul:v4-flash speaker IDs when model is overridden.
            val effectiveSpeaker = if (
                SarvamVoiceConfig.isSpeakerCompatibleWithModel(effectiveModel, rawSpeaker)
            ) {
                rawSpeaker
            } else {
                SarvamVoiceConfig.defaultSpeakerForModel(effectiveModel)
            }

            val effectiveLanguage = override.languageCode
                ?.let { SarvamVoiceConfig.normalizeLanguageCode(it) }
                ?: global.languageCode

            val effectiveLocked = override.languageLocked ?: global.languageLocked
            val effectiveAutoDetect = when {
                override.languageLocked != null -> !override.languageLocked
                else -> global.autoDetectLanguage && !effectiveLocked
            }

            val effectiveOutputMode = override.outputMode
                ?.let { raw -> runCatching { VoiceOutputMode.valueOf(raw) }.getOrNull() }
                ?: global.outputMode

            val effectiveSttMode = override.sttMode
                ?.let { raw -> SttMode.parse(raw) }
                ?: global.sttMode

            return global.copy(
                ttsModel = effectiveModel,
                ttsSpeaker = effectiveSpeaker,
                languageCode = effectiveLanguage,
                languageLocked = effectiveLocked,
                autoDetectLanguage = effectiveAutoDetect,
                outputMode = effectiveOutputMode,
                sttMode = effectiveSttMode,
            )
        }
    }
}
