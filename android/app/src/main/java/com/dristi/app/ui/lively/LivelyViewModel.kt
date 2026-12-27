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
import com.dristi.app.platform.audio.LocalVoicePreviewPlayer
import com.dristi.app.platform.vision.EncodedVisionFrame
import com.dristi.app.platform.vision.ScreenCaptureManager
import com.dristi.app.platform.vision.VisionFrameEncoder
import com.dristi.app.platform.vision.VisionProjectionService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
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
    val languageCode: String = SettingsRepository.DEFAULT_LANGUAGE,
    val ttsPace: Float = SarvamVoiceConfig.DEFAULT_TTS_PACE,
    val ttsPitch: Float = SarvamVoiceConfig.DEFAULT_TTS_PITCH,
    val loadingSpeakerId: String? = null,
    val playingSpeakerId: String? = null,
    val previewError: String? = null,
)

class LivelyViewModel(
    private val appContext: Context,
    private val chatRepository: ChatRepository,
    private val settingsRepository: SettingsRepository,
    private val voiceSessionManager: VoiceSessionManager,
    private val localPreviewPlayer: LocalVoicePreviewPlayer? = null,
    private val visionClient: SarvamVisionClient? = null,
    initialConversationId: String? = null,
    initialStartWithCamera: Boolean = false,
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        LivelyUiState(
            conversationId = initialConversationId?.takeIf { it.isNotBlank() },
            videoEnabled = initialStartWithCamera,
            mediaMode = if (initialStartWithCamera) LivelyMediaMode.CAMERA else LivelyMediaMode.VOICE,
        ),
    )
    val uiState: StateFlow<LivelyUiState> = _uiState.asStateFlow()

    private val screenCaptureManager = ScreenCaptureManager(
        context = appContext,
        onStopped = {
            _uiState.update { state ->
                if (state.mediaMode == LivelyMediaMode.SCREEN) {
                    state.copy(mediaMode = LivelyMediaMode.VOICE, videoEnabled = false)
                } else {
                    state
                }
            }
        },
    )

    private var cameraSnapshotProvider: (() -> Bitmap?)? = null
    private var selectedPhotoFrame: EncodedVisionFrame? = null
    private var explicitModeOverride: Boolean = initialStartWithCamera

    init {
        viewModelScope.launch {
            settingsRepository.hasApiKey.collectLatest { hasKey ->
                _uiState.update { it.copy(hasApiKey = hasKey) }
            }
        }
        viewModelScope.launch {
            settingsRepository.voiceSettings.collectLatest { voice ->
                _uiState.update { current ->
                    val nextVideo = if (explicitModeOverride) current.videoEnabled else voice.livelyVideoEnabled
                    val nextMode = when {
                        explicitModeOverride -> current.mediaMode
                        voice.livelyVideoEnabled && current.mediaMode == LivelyMediaMode.VOICE -> LivelyMediaMode.CAMERA
                        !voice.livelyVideoEnabled && current.mediaMode == LivelyMediaMode.CAMERA -> LivelyMediaMode.VOICE
                        else -> current.mediaMode
                    }
                    current.copy(
                        liveTextEnabled = voice.livelyLiveTextEnabled,
                        videoEnabled = nextVideo,
                        mediaMode = nextMode,
                        ttsModel = voice.ttsModel,
                        ttsSpeaker = voice.ttsSpeaker,
                        languageCode = voice.languageCode,
                        ttsPace = voice.ttsPace,
                        ttsPitch = voice.ttsPitch,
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
        screenCaptureManager.stop()
        VisionProjectionService.start(appContext)
        viewModelScope.launch {
            delay(180)
            val started = withContext(Dispatchers.IO) {
                screenCaptureManager.start(resultCode, data)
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
                        selectedPhotoPreview = encoded.thumbnail,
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
        _uiState.update { it.copy(conversationId = id) }
        return id
    }

    fun selectSpeaker(speakerId: String) {
        val cleaned = speakerId.trim()
        if (cleaned.isEmpty()) return
        voiceSessionManager.setTtsSpeakerLive(cleaned)
        _uiState.update { it.copy(ttsSpeaker = cleaned, previewError = null) }
        viewModelScope.launch {
            settingsRepository.setTtsSpeaker(cleaned)
        }
    }

    fun previewSpeaker(speakerId: String) {
        val player = localPreviewPlayer ?: return
        val current = _uiState.value
        viewModelScope.launch {
            _uiState.update { it.copy(previewError = null) }
            val error = player.preview(
                modelId = current.ttsModel,
                speakerId = speakerId,
                languageCode = current.languageCode,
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
        screenCaptureManager.stop()
        localPreviewPlayer?.stop()
        voiceSessionManager.stop()
        super.onCleared()
    }

    class Factory(
        private val context: Context,
        private val chatRepository: ChatRepository,
        private val settingsRepository: SettingsRepository,
        private val voiceSessionManager: VoiceSessionManager,
        private val localPreviewPlayer: LocalVoicePreviewPlayer? = null,
        private val visionClient: SarvamVisionClient? = null,
        private val initialConversationId: String? = null,
        private val initialStartWithCamera: Boolean = false,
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
                initialConversationId = initialConversationId,
                initialStartWithCamera = initialStartWithCamera,
            ) as T
    }
}
