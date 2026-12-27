package com.dristi.app.ui.lively

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.hardware.camera2.CameraCharacteristics
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.dristi.app.core.error.AppError
import com.dristi.app.core.error.AppResult
import com.dristi.app.core.error.toUserMessage
import com.dristi.app.data.chat.ChatMessage
import com.dristi.app.data.chat.ChatRepository
import com.dristi.app.data.chat.MessageStatus
import com.dristi.app.data.chat.Role
import com.dristi.app.data.chat.ToolCallRecord
import com.dristi.app.data.settings.SettingsRepository
import com.dristi.app.data.vision.SarvamVisionClient
import com.dristi.app.data.vision.VisionModel
import com.dristi.app.data.voice.SarvamVoiceConfig
import com.dristi.app.domain.lively.LivelyAiMode
import com.dristi.app.domain.voice.VoiceSessionManager
import com.dristi.app.domain.voice.VoiceSessionSnapshot
import com.dristi.app.domain.voice.VoiceSessionState
import com.dristi.app.domain.voice.VoiceSettingsResolver
import com.dristi.app.platform.audio.LocalVoicePreviewPlayer
import com.dristi.app.platform.vision.EncodedVisionFrame
import com.dristi.app.platform.vision.ScreenCaptureManager
import com.dristi.app.platform.vision.VisionFrameEncoder
import com.dristi.app.platform.vision.VisionProjectionService
import com.dristi.app.platform.voice.LivelyVoiceService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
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
import kotlinx.coroutines.withContext

enum class LivelyMediaMode {
    VOICE,
    CAMERA,
    SCREEN,
    PHOTO,
}

data class LivelyUiState(
    val voice: VoiceSessionSnapshot = VoiceSessionSnapshot(),
    val liveTextEnabled: Boolean = true,
    val videoEnabled: Boolean = false,
    val mediaMode: LivelyMediaMode = LivelyMediaMode.VOICE,
    val lensFacing: Int = CameraCharacteristics.LENS_FACING_BACK,
    val visionModel: VisionModel = VisionModel.GEMMA4,
    val visionPrompt: String = "",
    val isAnalyzingView: Boolean = false,
    val selectedPhotoPreview: Bitmap? = null,
    val latestScreenPreview: Bitmap? = null,
    val lastCapturedThumbnail: Bitmap? = null,
    val lastVisionLatencyMs: Long? = null,
    val visionError: String? = null,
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
    val clonedVoiceId: String = "",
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
    private val visionClient: SarvamVisionClient? = null,
    private val screenCaptureManager: ScreenCaptureManager = ScreenCaptureManager(appContext),
    initialConversationId: String? = null,
) : ViewModel() {

    private val conversationIdFlow = MutableStateFlow(initialConversationId?.takeIf { it.isNotBlank() })
    private val initialScreenActive = screenCaptureManager.isActive
    private val _uiState = MutableStateFlow(
        LivelyUiState(
            conversationId = conversationIdFlow.value,
            videoEnabled = false,
            mediaMode = if (initialScreenActive) LivelyMediaMode.SCREEN else LivelyMediaMode.VOICE,
        ),
    )
    val uiState: StateFlow<LivelyUiState> = _uiState.asStateFlow()

    private var wasSessionActive = false
    private var cameraSnapshotProvider: (() -> Bitmap?)? = null
    private var selectedPhotoFrame: EncodedVisionFrame? = null
    private var explicitModeOverride: Boolean = initialScreenActive

    init {
        if (initialScreenActive) {
            viewModelScope.launch {
                val snap = withContext(Dispatchers.IO) { screenCaptureManager.captureSnapshot() }
                if (snap != null) {
                    _uiState.update { it.copy(latestScreenPreview = snap) }
                }
            }
        }
        viewModelScope.launch {
            screenCaptureManager.isActiveFlow.collectLatest { active ->
                _uiState.update { state ->
                    when {
                        !active && state.mediaMode == LivelyMediaMode.SCREEN ->
                            state.copy(
                                mediaMode = LivelyMediaMode.VOICE,
                                videoEnabled = false,
                                latestScreenPreview = null,
                            )
                        active && state.mediaMode == LivelyMediaMode.SCREEN -> state
                        else -> state
                    }
                }
            }
        }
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
                _uiState.update { current ->
                    val nextVideo = if (explicitModeOverride) current.videoEnabled else effective.livelyVideoEnabled
                    val nextMode = when {
                        explicitModeOverride -> current.mediaMode
                        effective.livelyVideoEnabled && current.mediaMode == LivelyMediaMode.VOICE -> LivelyMediaMode.CAMERA
                        !effective.livelyVideoEnabled && current.mediaMode == LivelyMediaMode.CAMERA -> LivelyMediaMode.VOICE
                        else -> current.mediaMode
                    }
                    current.copy(
                        liveTextEnabled = effective.livelyLiveTextEnabled,
                        videoEnabled = nextVideo,
                        mediaMode = nextMode,
                        ttsModel = effective.ttsModel,
                        ttsSpeaker = effective.ttsSpeaker,
                        clonedVoiceId = effective.clonedVoiceId,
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

    fun registerCameraSnapshotProvider(provider: () -> Bitmap?) {
        cameraSnapshotProvider = provider
    }

    fun startSession() {
        _uiState.update {
            it.copy(
                micPermissionDeniedBanner = false,
                visionError = null,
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

                override suspend fun tryVisualReply(
                    turnId: Long,
                    text: String,
                    languageCode: String?,
                ): AppResult<String>? {
                    val mode = _uiState.value.mediaMode
                    val client = visionClient ?: return null
                    if (mode == LivelyMediaMode.VOICE) return null
                    val frame = captureCurrentFrame(mode) ?: return null
                    _uiState.update {
                        it.copy(
                            lastCapturedThumbnail = frame.thumbnail,
                            latestScreenPreview = if (mode == LivelyMediaMode.SCREEN) frame.thumbnail else it.latestScreenPreview,
                        )
                    }
                    val apiKey = settingsRepository.apiKey.first()
                    return when (
                        val res = client.analyzeFrame(
                            apiKey = apiKey,
                            imageDataUrl = frame.dataUrl,
                            prompt = text,
                            model = _uiState.value.visionModel,
                        )
                    ) {
                        is AppResult.Success -> {
                            _uiState.update { it.copy(lastVisionLatencyMs = res.value.latencyMs, visionError = null) }
                            AppResult.Success(res.value.answer)
                        }
                        is AppResult.Failure -> {
                            _uiState.update { it.copy(visionError = res.error.toUserMessage(appContext)) }
                            res
                        }
                    }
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
        selectMediaMode(if (enabled) LivelyMediaMode.CAMERA else LivelyMediaMode.VOICE)
    }

    fun selectMediaMode(mode: LivelyMediaMode) {
        explicitModeOverride = true
        if (mode != LivelyMediaMode.SCREEN) {
            screenCaptureManager.stop()
        }
        if (mode != LivelyMediaMode.PHOTO) {
            selectedPhotoFrame = null
        }
        val isCamera = mode == LivelyMediaMode.CAMERA
        _uiState.update {
            it.copy(
                mediaMode = mode,
                videoEnabled = isCamera,
                visionError = null,
                cameraPermissionDeniedBanner = if (isCamera) false else it.cameraPermissionDeniedBanner,
                cameraUnavailableBanner = if (isCamera) false else it.cameraUnavailableBanner,
                selectedPhotoPreview = if (mode == LivelyMediaMode.PHOTO) it.selectedPhotoPreview else null,
            )
        }
        viewModelScope.launch {
            settingsRepository.setLivelyVideoEnabled(isCamera)
            settingsRepository.setAiMode(
                if (mode != LivelyMediaMode.VOICE) LivelyAiMode.VISION_AND_AUDIO else LivelyAiMode.AUDIO_ONLY,
            )
        }
    }

    fun flipCamera() {
        _uiState.update {
            val next = if (it.lensFacing == CameraCharacteristics.LENS_FACING_BACK) {
                CameraCharacteristics.LENS_FACING_FRONT
            } else {
                CameraCharacteristics.LENS_FACING_BACK
            }
            it.copy(lensFacing = next)
        }
    }

    fun startScreenShare(resultCode: Int, data: Intent) {
        explicitModeOverride = true
        screenCaptureManager.stop(stopService = false)
        VisionProjectionService.start(appContext)
        viewModelScope.launch {
            val fgsReady = VisionProjectionService.awaitReady(timeoutMs = 3_000L)
            val started = if (fgsReady) {
                withContext(Dispatchers.IO) {
                    screenCaptureManager.start(resultCode, data)
                }
            } else {
                false
            }
            if (started) {
                _uiState.update {
                    it.copy(
                        mediaMode = LivelyMediaMode.SCREEN,
                        videoEnabled = false,
                        visionError = null,
                    )
                }
                delay(280)
                val first = withContext(Dispatchers.IO) { screenCaptureManager.captureSnapshot() }
                if (first != null) {
                    _uiState.update { it.copy(latestScreenPreview = first) }
                }
            } else {
                VisionProjectionService.stop(appContext)
                _uiState.update {
                    it.copy(
                        mediaMode = LivelyMediaMode.VOICE,
                        visionError = "Could not start screen share. Please try again.",
                    )
                }
            }
        }
    }

    fun onScreenShareCancelled() {
        _uiState.update { it.copy(visionError = "Screen sharing cancelled.") }
    }

    fun onPhotoSelected(uri: Uri) {
        explicitModeOverride = true
        screenCaptureManager.stop()
        viewModelScope.launch {
            val encoded = withContext(Dispatchers.IO) {
                VisionFrameEncoder.decodeAndEncodeUri(appContext, uri)
            }
            if (encoded == null) {
                _uiState.update { it.copy(visionError = "Could not read selected image.") }
            } else {
                selectedPhotoFrame = encoded
                _uiState.update {
                    it.copy(
                        mediaMode = LivelyMediaMode.PHOTO,
                        videoEnabled = false,
                        selectedPhotoPreview = encoded.preview,
                        lastCapturedThumbnail = encoded.thumbnail,
                        visionError = null,
                    )
                }
            }
        }
    }

    fun selectVisionModel(model: VisionModel) {
        _uiState.update { it.copy(visionModel = model, visionError = null) }
    }

    fun onVisionPromptChange(value: String) {
        _uiState.update { it.copy(visionPrompt = value) }
    }

    fun clearVisionError() {
        _uiState.update { it.copy(visionError = null) }
    }

    fun askVisionNow() {
        val state = _uiState.value
        val client = visionClient ?: return
        if (state.isAnalyzingView) return
        val prompt = state.visionPrompt.trim().ifEmpty {
            "Describe what is clearly visible in this view in 2-3 concise sentences."
        }
        viewModelScope.launch {
            val frame = captureCurrentFrame(state.mediaMode)
            if (frame == null) {
                val hint = when (state.mediaMode) {
                    LivelyMediaMode.VOICE -> "Switch to Camera, Screen, or Photo first."
                    LivelyMediaMode.CAMERA -> "Camera preview is still starting — try again."
                    LivelyMediaMode.SCREEN -> "Waiting for first screen frame…"
                    LivelyMediaMode.PHOTO -> "Pick a photo first."
                }
                _uiState.update { it.copy(visionError = hint) }
                return@launch
            }
            _uiState.update {
                it.copy(
                    isAnalyzingView = true,
                    visionPrompt = "",
                    visionError = null,
                    recentUserTranscript = prompt,
                    recentAssistantReply = null,
                    lastCapturedThumbnail = frame.thumbnail,
                    latestScreenPreview = if (state.mediaMode == LivelyMediaMode.SCREEN) frame.thumbnail else it.latestScreenPreview,
                )
            }
            val conversationId = ensureConversationId()
            chatRepository.appendMessage(
                conversationId = conversationId,
                role = Role.USER,
                content = prompt,
                status = MessageStatus.COMPLETE,
            )
            val apiKey = settingsRepository.apiKey.first()
            when (
                val res = client.analyzeFrame(
                    apiKey = apiKey,
                    imageDataUrl = frame.dataUrl,
                    prompt = prompt,
                    model = state.visionModel,
                )
            ) {
                is AppResult.Success -> {
                    _uiState.update {
                        it.copy(
                            isAnalyzingView = false,
                            recentAssistantReply = res.value.answer,
                            lastVisionLatencyMs = res.value.latencyMs,
                        )
                    }
                    chatRepository.appendMessage(
                        conversationId = conversationId,
                        role = Role.ASSISTANT,
                        content = res.value.answer,
                        status = MessageStatus.COMPLETE,
                    )
                }
                is AppResult.Failure -> {
                    val msg = res.error.toUserMessage(appContext)
                    _uiState.update {
                        it.copy(
                            isAnalyzingView = false,
                            visionError = msg,
                            recentAssistantReply = msg,
                        )
                    }
                    chatRepository.appendMessage(
                        conversationId = conversationId,
                        role = Role.ASSISTANT,
                        content = msg,
                        status = MessageStatus.ERROR,
                    )
                }
            }
        }
    }

    private suspend fun captureCurrentFrame(mode: LivelyMediaMode): EncodedVisionFrame? =
        withContext(Dispatchers.IO) {
            when (mode) {
                LivelyMediaMode.VOICE -> null
                LivelyMediaMode.PHOTO -> selectedPhotoFrame
                LivelyMediaMode.CAMERA -> {
                    val bmp = withContext(Dispatchers.Main) { cameraSnapshotProvider?.invoke() }
                        ?: return@withContext null
                    try {
                        VisionFrameEncoder.encode(bmp)
                    } finally {
                        bmp.recycle()
                    }
                }
                LivelyMediaMode.SCREEN -> {
                    val bmp = screenCaptureManager.captureSnapshot() ?: return@withContext null
                    try {
                        VisionFrameEncoder.encode(bmp)
                    } finally {
                        bmp.recycle()
                    }
                }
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
                mediaMode = if (it.mediaMode == LivelyMediaMode.CAMERA) LivelyMediaMode.VOICE else it.mediaMode,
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
        // Keep Screen Share (and live voice paired with it) running across back navigation
        // until the user explicitly turns off Screen Share or taps Stop in the notification.
        if (!screenCaptureManager.isActive) {
            voiceSessionManager.stop()
            LivelyVoiceService.stop(appContext)
        }
    }

    class Factory(
        private val context: Context,
        private val chatRepository: ChatRepository,
        private val settingsRepository: SettingsRepository,
        private val voiceSessionManager: VoiceSessionManager,
        private val localPreviewPlayer: LocalVoicePreviewPlayer? = null,
        private val visionClient: SarvamVisionClient? = null,
        private val screenCaptureManager: ScreenCaptureManager? = null,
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
                visionClient = visionClient,
                screenCaptureManager = screenCaptureManager ?: ScreenCaptureManager(context.applicationContext),
                initialConversationId = initialConversationId,
            ) as T
    }
}
