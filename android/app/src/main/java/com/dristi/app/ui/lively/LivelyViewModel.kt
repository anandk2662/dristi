package com.dristi.app.ui.lively

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.dristi.app.core.error.AppError
import com.dristi.app.core.error.toUserMessage
import com.dristi.app.data.chat.ChatMessage
import com.dristi.app.data.chat.ChatRepository
import com.dristi.app.data.chat.MessageStatus
import com.dristi.app.data.chat.Role
import com.dristi.app.data.chat.ToolCallRecord
import com.dristi.app.data.settings.SettingsRepository
import com.dristi.app.data.voice.SarvamVoiceConfig
import com.dristi.app.domain.lively.LivelyAiMode
import com.dristi.app.domain.voice.VoiceSessionManager
import com.dristi.app.domain.voice.VoiceSessionSnapshot
import com.dristi.app.domain.voice.VoiceSessionState
import com.dristi.app.domain.voice.VoiceSettingsResolver
import com.dristi.app.platform.audio.LocalVoicePreviewPlayer
import com.dristi.app.platform.voice.LivelyVoiceService
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class LivelyUiState(
    val voice: VoiceSessionSnapshot = VoiceSessionSnapshot(),
    val liveTextEnabled: Boolean = true,
    val videoEnabled: Boolean = false,
    val hasApiKey: Boolean = false,
    val conversationId: String? = null,
    val recentUserTranscript: String? = null,
    val recentAssistantReply: String? = null,
    val recentToolCount: Int = 0,
    val micPermissionDeniedBanner: Boolean = false,
    val cameraPermissionDeniedBanner: Boolean = false,
    val cameraUnavailableBanner: Boolean = false,
    val ttsModel: String = SarvamVoiceConfig.TTS_MODEL_V4_FLASH,
    val ttsSpeaker: String = SarvamVoiceConfig.DEFAULT_TTS_SPEAKER,
    val languageCode: String = SettingsRepository.DEFAULT_LANGUAGE,
    val languageLocked: Boolean = false,
    val ttsPace: Float = SarvamVoiceConfig.DEFAULT_TTS_PACE,
    val ttsPitch: Float = SarvamVoiceConfig.DEFAULT_TTS_PITCH,
    val loadingSpeakerId: String? = null,
    val playingSpeakerId: String? = null,
    val previewError: String? = null,
) {
    val activeLanguageCode: String
        get() = when {
            voice.state.isActive && voice.languageLocked ->
                SarvamVoiceConfig.normalizeLanguageCode(voice.effectiveLanguageCode)
            voice.state.isActive && !voice.detectedLanguageCode.isNullOrBlank() ->
                SarvamVoiceConfig.normalizeLanguageCode(voice.detectedLanguageCode)
            else -> SarvamVoiceConfig.normalizeLanguageCode(languageCode)
        }

    val activeLanguageLocked: Boolean
        get() = if (voice.state.isActive) voice.languageLocked else languageLocked

    val activeTtsModel: String
        get() = if (voice.state.isActive) voice.ttsModel else ttsModel

    val activeTtsSpeaker: String
        get() = if (voice.state.isActive) voice.ttsSpeaker else ttsSpeaker
}

@OptIn(ExperimentalCoroutinesApi::class)
class LivelyViewModel(
    private val appContext: Context,
    private val chatRepository: ChatRepository,
    private val settingsRepository: SettingsRepository,
    private val voiceSessionManager: VoiceSessionManager,
    private val localPreviewPlayer: LocalVoicePreviewPlayer? = null,
    initialConversationId: String? = null,
) : ViewModel() {

    private val conversationIdFlow = MutableStateFlow(initialConversationId?.takeIf { it.isNotBlank() })
    private val _uiState = MutableStateFlow(
        LivelyUiState(
            conversationId = conversationIdFlow.value,
        ),
    )
    val uiState: StateFlow<LivelyUiState> = _uiState.asStateFlow()

    private var wasSessionActive = false

    init {
        viewModelScope.launch {
            settingsRepository.hasApiKey.collectLatest { hasKey ->
                _uiState.update { it.copy(hasApiKey = hasKey) }
            }
        }
        viewModelScope.launch {
            combine(
                settingsRepository.voiceSettings,
                conversationIdFlow.flatMapLatest { id ->
                    if (id == null) flowOf(null) else chatRepository.observeVoiceSettings(id)
                },
            ) { global, override ->
                VoiceSettingsResolver.merge(global, override)
            }.collectLatest { effective ->
                _uiState.update {
                    it.copy(
                        liveTextEnabled = effective.livelyLiveTextEnabled,
                        videoEnabled = effective.livelyVideoEnabled,
                        ttsModel = effective.ttsModel,
                        ttsSpeaker = effective.ttsSpeaker,
                        languageCode = effective.languageCode,
                        languageLocked = effective.languageLocked,
                        ttsPace = effective.ttsPace,
                        ttsPitch = effective.ttsPitch,
                    )
                }
            }
        }
        if (localPreviewPlayer != null) {
            viewModelScope.launch {
                localPreviewPlayer.playingSpeakerId.collectLatest { playingId ->
                    _uiState.update { it.copy(playingSpeakerId = playingId) }
                }
            }
            viewModelScope.launch {
                localPreviewPlayer.loadingSpeakerId.collectLatest { loadingId ->
                    _uiState.update { it.copy(loadingSpeakerId = loadingId) }
                }
            }
        }
        viewModelScope.launch {
            voiceSessionManager.state.collectLatest { snapshot ->
                val isNowActive = snapshot.state.isActive
                if (wasSessionActive && !isNowActive) {
                    LivelyVoiceService.stop(appContext)
                }
                wasSessionActive = isNowActive

                _uiState.update { current ->
                    val startingNewUtterance = snapshot.state == VoiceSessionState.LISTENING &&
                        snapshot.partialTranscript.isNotBlank()
                    current.copy(
                        voice = snapshot,
                        recentAssistantReply = if (startingNewUtterance) null else current.recentAssistantReply,
                        recentToolCount = if (startingNewUtterance) 0 else current.recentToolCount,
                    )
                }
            }
        }
    }

    fun startSession() {
        _uiState.update {
            it.copy(
                micPermissionDeniedBanner = false,
                recentUserTranscript = null,
                recentAssistantReply = null,
                recentToolCount = 0,
            )
        }
        LivelyVoiceService.start(appContext)
        wasSessionActive = true
        voiceSessionManager.start(
            callbacks = object : VoiceSessionManager.TurnCallbacks {
                override suspend fun onUserTurnFinalized(
                    turnId: Long,
                    text: String,
                    languageCode: String?,
                ): List<ChatMessage> {
                    val conversationId = ensureConversationId()
                    _uiState.update {
                        it.copy(
                            recentUserTranscript = text,
                            recentAssistantReply = null,
                            recentToolCount = 0,
                        )
                    }
                    chatRepository.appendMessage(
                        conversationId = conversationId,
                        role = Role.USER,
                        content = text,
                        status = MessageStatus.COMPLETE,
                    )
                    // Lively receives chat text only — tool traces, schedules, and documents
                    // stay out of the prompt and are fetched on demand via `chat_internals`.
                    return chatRepository.getMessagesOnce(conversationId)
                        .filter { it.status != MessageStatus.ERROR }
                        .map { msg -> msg.copy(reasoning = null, toolCalls = emptyList()) }
                }

                override fun currentConversationId(): String? = _uiState.value.conversationId

                override suspend fun onAssistantReplyCompleted(
                    turnId: Long,
                    text: String,
                    reasoning: String?,
                    toolCalls: List<ToolCallRecord>,
                ) {
                    val conversationId = ensureConversationId()
                    _uiState.update {
                        it.copy(
                            recentAssistantReply = text,
                            recentToolCount = toolCalls.size,
                        )
                    }
                    chatRepository.appendMessage(
                        conversationId = conversationId,
                        role = Role.ASSISTANT,
                        content = text,
                        status = MessageStatus.COMPLETE,
                        reasoning = reasoning,
                        toolCalls = toolCalls,
                    )
                }

                override suspend fun onAssistantReplyFailed(turnId: Long, error: AppError) {
                    val conversationId = ensureConversationId()
                    val errorText = error.toUserMessage(appContext)
                    _uiState.update { it.copy(recentAssistantReply = errorText) }
                    chatRepository.appendMessage(
                        conversationId = conversationId,
                        role = Role.ASSISTANT,
                        content = errorText,
                        status = MessageStatus.ERROR,
                    )
                }
            },
        )
    }

    fun stopSession() {
        voiceSessionManager.stop()
        LivelyVoiceService.stop(appContext)
        wasSessionActive = false
    }

    fun selectLanguage(code: String, lock: Boolean? = null) {
        val isAuto = code.equals(SarvamVoiceConfig.STT_LANGUAGE_AUTO, ignoreCase = true)
        val newLock = if (isAuto) false else (lock ?: _uiState.value.activeLanguageLocked)
        val canonical = if (isAuto) {
            SarvamVoiceConfig.normalizeLanguageCode(_uiState.value.activeLanguageCode)
        } else {
            SarvamVoiceConfig.normalizeLanguageCode(code)
        }
        voiceSessionManager.setLanguage(code = if (isAuto) "auto" else canonical, lock = newLock)
        _uiState.update {
            it.copy(
                languageCode = canonical,
                languageLocked = newLock,
            )
        }
        val convId = _uiState.value.conversationId
        viewModelScope.launch {
            if (!convId.isNullOrBlank()) {
                chatRepository.updateVoiceSettings(convId) { current ->
                    current.copy(
                        languageCode = if (isAuto) current.languageCode else canonical,
                        languageLocked = newLock,
                    )
                }
            } else {
                if (!isAuto && SarvamVoiceConfig.isSupportedLanguageCode(canonical)) {
                    settingsRepository.setLanguage(canonical)
                }
                settingsRepository.setLanguageLocked(newLock)
            }
        }
    }

    fun setLanguageLocked(locked: Boolean) {
        selectLanguage(code = _uiState.value.activeLanguageCode, lock = locked)
    }

    fun toggleLiveText() {
        val next = !_uiState.value.liveTextEnabled
        _uiState.update { it.copy(liveTextEnabled = next) }
        viewModelScope.launch {
            settingsRepository.setLivelyLiveTextEnabled(next)
        }
    }

    fun setVideoEnabled(enabled: Boolean) {
        _uiState.update {
            it.copy(
                videoEnabled = enabled,
                cameraPermissionDeniedBanner = if (enabled) false else it.cameraPermissionDeniedBanner,
                cameraUnavailableBanner = if (enabled) false else it.cameraUnavailableBanner,
            )
        }
        viewModelScope.launch {
            settingsRepository.setLivelyVideoEnabled(enabled)
            settingsRepository.setAiMode(
                if (enabled) LivelyAiMode.VISION_AND_AUDIO else LivelyAiMode.AUDIO_ONLY,
            )
        }
    }

    fun onMicPermissionDenied() {
        _uiState.update { it.copy(micPermissionDeniedBanner = true) }
    }

    fun dismissMicPermissionBanner() {
        _uiState.update { it.copy(micPermissionDeniedBanner = false) }
    }

    fun onCameraPermissionDenied() {
        _uiState.update {
            it.copy(
                videoEnabled = false,
                cameraPermissionDeniedBanner = true,
            )
        }
    }

    fun dismissCameraPermissionBanner() {
        _uiState.update { it.copy(cameraPermissionDeniedBanner = false) }
    }

    fun onCameraUnavailable() {
        _uiState.update { it.copy(cameraUnavailableBanner = true) }
    }

    fun dismissCameraUnavailableBanner() {
        _uiState.update { it.copy(cameraUnavailableBanner = false) }
    }

    private suspend fun ensureConversationId(): String {
        _uiState.value.conversationId?.let { return it }
        val existing = chatRepository.observeConversations().first().firstOrNull()
        val id = existing?.id ?: chatRepository.createConversation().id
        conversationIdFlow.value = id
        _uiState.update { it.copy(conversationId = id) }
        return id
    }

    fun selectSpeaker(speakerId: String) {
        val cleaned = speakerId.trim()
        if (cleaned.isEmpty()) return
        voiceSessionManager.setSpeaker(cleaned)
        _uiState.update { it.copy(ttsSpeaker = cleaned, previewError = null) }
        val convId = _uiState.value.conversationId
        viewModelScope.launch {
            if (!convId.isNullOrBlank()) {
                chatRepository.updateVoiceSettings(convId) { current ->
                    current.copy(ttsSpeaker = cleaned)
                }
            } else {
                settingsRepository.setTtsSpeaker(cleaned)
            }
        }
    }

    fun previewSpeaker(speakerId: String) {
        val player = localPreviewPlayer ?: return
        val current = _uiState.value
        viewModelScope.launch {
            _uiState.update { it.copy(previewError = null) }
            val error = player.preview(
                modelId = current.activeTtsModel,
                speakerId = speakerId,
                languageCode = current.activeLanguageCode,
                pace = current.ttsPace,
                pitch = current.ttsPitch,
            )
            if (error != null) {
                _uiState.update { it.copy(previewError = error) }
            }
        }
    }

    fun stopPreview() {
        localPreviewPlayer?.stop()
    }

    override fun onCleared() {
        localPreviewPlayer?.stop()
        voiceSessionManager.stop()
        LivelyVoiceService.stop(appContext)
        super.onCleared()
    }

    class Factory(
        private val context: Context,
        private val chatRepository: ChatRepository,
        private val settingsRepository: SettingsRepository,
        private val voiceSessionManager: VoiceSessionManager,
        private val localPreviewPlayer: LocalVoicePreviewPlayer? = null,
        private val initialConversationId: String? = null,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            LivelyViewModel(
                appContext = context.applicationContext,
                chatRepository = chatRepository,
                settingsRepository = settingsRepository,
                voiceSessionManager = voiceSessionManager,
                localPreviewPlayer = localPreviewPlayer,
                initialConversationId = initialConversationId,
            ) as T
    }
}
