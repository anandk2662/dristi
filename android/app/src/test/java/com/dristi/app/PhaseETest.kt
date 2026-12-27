package com.dristi.app

import com.dristi.app.core.error.AppError
import com.dristi.app.core.error.AppResult
import com.dristi.app.data.chat.ChatDatabase
import com.dristi.app.data.chat.ChatMessage
import com.dristi.app.data.chat.ConversationVoiceSettingsEntity
import com.dristi.app.data.settings.VoiceSettings
import com.dristi.app.data.voice.SarvamVoiceConfig
import com.dristi.app.data.voice.SttEvent
import com.dristi.app.data.voice.SttSession
import com.dristi.app.data.voice.SttSessionFactory
import com.dristi.app.data.voice.TtsSynthesizer
import com.dristi.app.data.voice.TtsVoiceOptions
import com.dristi.app.domain.chat.ChatEvent
import com.dristi.app.domain.chat.ChatService
import com.dristi.app.domain.tools.ActiveConversationElement
import com.dristi.app.domain.tools.ToolOrigin
import com.dristi.app.domain.tools.ToolPermissionGate
import com.dristi.app.domain.tools.ToolPermissions
import com.dristi.app.domain.tools.ToolRegistry
import com.dristi.app.domain.tools.ToolResult
import com.dristi.app.domain.voice.VoiceController
import com.dristi.app.domain.voice.VoiceSessionManager
import com.dristi.app.domain.voice.VoiceSessionState
import com.dristi.app.domain.voice.VoiceSettingsResolver
import com.dristi.app.domain.voice.VoiceStateSnapshot
import com.dristi.app.platform.audio.AudioCaptureController
import com.dristi.app.platform.audio.AudioPlaybackController
import com.dristi.app.platform.audio.AudioPlaybackResult
import com.dristi.app.platform.tools.GetVoiceStateTool
import com.dristi.app.platform.tools.ListVoiceModelsTool
import com.dristi.app.platform.tools.SetVoiceLanguageTool
import com.dristi.app.platform.tools.SetVoiceModelTool
import com.dristi.app.platform.tools.SetVoiceSpeakerTool
import com.dristi.app.platform.tools.VoiceToolStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PhaseETest {

    // --- Helpers / Fakes ---

    private class FakeSttSession(val lang: String) : SttSession {
        val channel = Channel<SttEvent>(Channel.UNLIMITED)
        var closed = false

        override val events: Flow<SttEvent> = channel.receiveAsFlow()
        override suspend fun awaitOpen(): AppError? = null
        override fun sendAudioChunk(pcmBytes: ByteArray): Boolean = !closed
        override fun sendPing(): Boolean = !closed
        override fun sendEnd() {}
        override fun close() {
            closed = true
            channel.trySend(SttEvent.Closed(1000, "closed"))
            channel.close()
        }
    }

    private class FakeCapture : AudioCaptureController {
        override var isCapturing: Boolean = false
        override fun setMuted(muted: Boolean) {}
        override fun start(
            scope: CoroutineScope,
            useEchoCancellation: Boolean,
            onChunk: suspend (ByteArray) -> Unit,
            onError: (AppError) -> Unit,
        ): Boolean {
            isCapturing = true
            return true
        }
        override fun stop() {
            isCapturing = false
        }
    }

    private class FakePlayer : AudioPlaybackController {
        override suspend fun playPcm(
            pcmBytes: ByteArray,
            sampleRate: Int,
            onInterrupted: () -> Unit,
        ): AudioPlaybackResult = AudioPlaybackResult.Completed

        override fun stopImmediately() {}
    }

    private class FakeTts : TtsSynthesizer {
        val requests = mutableListOf<Pair<String, TtsVoiceOptions>>()

        override fun synthesizeStream(
            text: String,
            apiKey: String,
            languageCode: String,
            options: TtsVoiceOptions,
        ): Flow<AppResult<ByteArray>> = flow {
            requests += languageCode to options
            emit(AppResult.Success(ByteArray(64)))
        }

        override suspend fun synthesizeFull(
            text: String,
            apiKey: String,
            languageCode: String,
            options: TtsVoiceOptions,
        ): AppResult<ByteArray> {
            requests += languageCode to options
            return AppResult.Success(ByteArray(64))
        }

        override fun cancel() {}
    }

    private class FakeVoiceToolStore(
        var global: VoiceSettings = VoiceSettings(),
    ) : VoiceToolStore {
        val overrides = mutableMapOf<String, ConversationVoiceSettingsEntity>()

        override suspend fun resolveSettings(conversationId: String?): VoiceSettings =
            VoiceSettingsResolver.merge(global, conversationId?.let { overrides[it] })

        override suspend fun saveLanguageOverride(
            conversationId: String?,
            languageCode: String?,
            lock: Boolean?,
        ) {
            if (conversationId.isNullOrBlank()) {
                global = global.copy(
                    languageCode = languageCode ?: global.languageCode,
                    languageLocked = lock ?: global.languageLocked,
                    autoDetectLanguage = !(lock ?: global.languageLocked),
                )
            } else {
                val cur = overrides[conversationId] ?: ConversationVoiceSettingsEntity(conversationId)
                overrides[conversationId] = cur.copy(
                    languageCode = languageCode ?: cur.languageCode,
                    languageLocked = lock ?: cur.languageLocked,
                )
            }
        }

        override suspend fun saveModelOverride(
            conversationId: String?,
            modelId: String,
            speakerId: String,
            saveAsDefault: Boolean,
        ) {
            if (saveAsDefault || conversationId.isNullOrBlank()) {
                global = global.copy(ttsModel = modelId, ttsSpeaker = speakerId)
            }
            if (!conversationId.isNullOrBlank()) {
                val cur = overrides[conversationId] ?: ConversationVoiceSettingsEntity(conversationId)
                overrides[conversationId] = cur.copy(ttsModel = modelId, ttsSpeaker = speakerId)
            }
        }

        override suspend fun saveSpeakerOverride(conversationId: String?, speakerId: String) {
            if (conversationId.isNullOrBlank()) {
                global = global.copy(ttsSpeaker = speakerId)
            } else {
                val cur = overrides[conversationId] ?: ConversationVoiceSettingsEntity(conversationId)
                overrides[conversationId] = cur.copy(ttsSpeaker = speakerId)
            }
        }
    }

    private class RecordingVoiceController(
        var active: Boolean = true,
        var activeConvId: String? = "chat-1",
    ) : VoiceController {
        var lastLanguage: Pair<String, Boolean?>? = null
        var lastModel: Pair<String, String?>? = null
        var lastSpeaker: String? = null
        var snapshot = VoiceController.defaultSnapshot(
            language = "en-IN",
            locked = false,
            sessionActive = active,
            activeConversationId = activeConvId,
        )

        override fun voiceState(): VoiceStateSnapshot =
            snapshot.copy(sessionActive = active, activeConversationId = activeConvId)

        override fun setLanguage(code: String, lock: Boolean?) {
            lastLanguage = code to lock
            val locked = lock ?: snapshot.locked
            snapshot = snapshot.copy(
                language = SarvamVoiceConfig.normalizeLanguageCode(code),
                languageName = SarvamVoiceConfig.languageDisplayName(code),
                locked = locked,
            )
        }

        override fun setModel(modelId: String, speakerId: String?) {
            lastModel = modelId to speakerId
            snapshot = snapshot.copy(
                ttsModel = modelId,
                ttsSpeaker = speakerId ?: snapshot.ttsSpeaker,
            )
        }

        override fun setSpeaker(speakerId: String) {
            lastSpeaker = speakerId
            snapshot = snapshot.copy(ttsSpeaker = speakerId)
        }
    }

    // --- 1. VoiceSettingsResolver & SarvamVoiceConfig ---

    @Test
    fun resolver_mergesPerChatOverrideAndPreventsIncompatibleSpeaker() {
        val global = VoiceSettings(
            ttsModel = SarvamVoiceConfig.TTS_MODEL_V4_FLASH,
            ttsSpeaker = "shubh_enhi_ads",
            languageCode = "en-IN",
            autoDetectLanguage = true,
            languageLocked = false,
        )

        // Null override inherits everything
        assertEquals(global, VoiceSettingsResolver.merge(global, null))

        // Switching model to bulbul:v3 without specifying a v3 speaker resets to default v3 speaker
        val modelOverride = ConversationVoiceSettingsEntity(
            conversationId = "c1",
            ttsModel = SarvamVoiceConfig.TTS_MODEL_V3,
            languageCode = "ta-IN",
            languageLocked = true,
        )
        val merged = VoiceSettingsResolver.merge(global, modelOverride)
        assertEquals(SarvamVoiceConfig.TTS_MODEL_V3, merged.ttsModel)
        assertEquals(SarvamVoiceConfig.DEFAULT_TTS_SPEAKER_V3, merged.ttsSpeaker)
        assertEquals("ta-IN", merged.languageCode)
        assertTrue(merged.languageLocked)
        assertFalse(merged.autoDetectLanguage)
    }

    @Test
    fun sarvamCatalog_verifiesModelsLanguagesAndSpeakerCompatibility() {
        assertEquals(11, SarvamVoiceConfig.ALL_SUPPORTED_LANGUAGES.size)
        assertEquals(37, SarvamVoiceConfig.VERIFIED_V3_SPEAKERS.size)
        assertTrue(SarvamVoiceConfig.SUPPORTED_TTS_MODELS.all { it.supportedLanguages.size == 11 })

        // Cross-model speaker rejection
        assertFalse(SarvamVoiceConfig.isSpeakerCompatibleWithModel(SarvamVoiceConfig.TTS_MODEL_V4_FLASH, "shubh"))
        assertFalse(SarvamVoiceConfig.isSpeakerCompatibleWithModel(SarvamVoiceConfig.TTS_MODEL_V3, "shubh_enhi_ads"))
        assertTrue(SarvamVoiceConfig.isSpeakerCompatibleWithModel(SarvamVoiceConfig.TTS_MODEL_V4_FLASH, "thenmozhi_ta_customer"))
        assertTrue(SarvamVoiceConfig.isSpeakerCompatibleWithModel(SarvamVoiceConfig.TTS_MODEL_V3, "rehan"))

        // Auto-pick chooses a matching native speaker when switching languages
        val tamilSpeaker = SarvamVoiceConfig.pickSpeakerForLanguage(
            modelId = SarvamVoiceConfig.TTS_MODEL_V4_FLASH,
            languageCode = "ta-IN",
            currentSpeakerId = "shubh_enhi_ads",
        )
        assertEquals("ta-IN", tamilSpeaker.languageHint)

        // Keeps current speaker if it already matches the language
        val keptHindi = SarvamVoiceConfig.pickSpeakerForLanguage(
            modelId = SarvamVoiceConfig.TTS_MODEL_V4_FLASH,
            languageCode = "hi-IN",
            currentSpeakerId = "ishita_enhi_companion",
        )
        assertEquals("ishita_enhi_companion", keptHindi.id)

        // Odia code mapping: app/STT uses or-IN, TTS uses od-IN
        assertEquals("or-IN", SarvamVoiceConfig.normalizeLanguageCode("od-IN"))
        assertEquals("od-IN", SarvamVoiceConfig.toTtsLanguageCode("or-IN"))
        assertEquals("or-IN", SarvamVoiceConfig.toSttLanguageCode("od-IN"))
    }

    @Test
    fun systemPrompt_describesLockAndVoiceTools() {
        val lockedPrompt = SarvamVoiceConfig.buildVoiceSystemPrompt(
            outputMode = com.dristi.app.data.voice.VoiceOutputMode.NATIVE,
            detectedLanguageCode = "ta-IN",
            languageLocked = true,
        )
        assertTrue(lockedPrompt.contains("Language LOCK is ON"))
        assertTrue(lockedPrompt.contains("set_voice_language"))
        assertTrue(lockedPrompt.contains("list_voice_models"))
        assertTrue(lockedPrompt.contains("Lively screen"))

        val autoPrompt = SarvamVoiceConfig.buildVoiceSystemPrompt(
            outputMode = com.dristi.app.data.voice.VoiceOutputMode.NATIVE,
            detectedLanguageCode = "hi-IN",
            languageLocked = false,
        )
        assertTrue(autoPrompt.contains("Language mode is AUTO"))
    }

    @Test
    fun chatDatabase_isVersion3WithMigration2To3() {
        assertEquals(2, ChatDatabase.MIGRATION_2_3.startVersion)
        assertEquals(3, ChatDatabase.MIGRATION_2_3.endVersion)
    }

    // --- 2. Voice Tools & Permission Gating ---

    @Test
    fun voiceTools_switchLanguageLockModelAndRespectPermissions() = runTest {
        val store = FakeVoiceToolStore()
        val controller = RecordingVoiceController(active = true, activeConvId = "chat-1")
        val denyAllGate = object : ToolPermissionGate {
            override suspend fun isEnabled(permissionId: String): Boolean = false
        }
        val registry = ToolRegistry(
            tools = listOf(
                SetVoiceLanguageTool(store, controller),
                GetVoiceStateTool(store, controller),
                ListVoiceModelsTool(),
                SetVoiceModelTool(store, controller),
                SetVoiceSpeakerTool(store, controller),
            ),
            permissionGate = denyAllGate,
        )

        // Default OFF permission blocks AGENT calls, allows INTERACTIVE calls
        val agentBlocked = registry.execute(
            "get_voice_state",
            buildJsonObject {},
            origin = ToolOrigin.AGENT,
        )
        assertTrue(agentBlocked is ToolResult.Failure)
        assertTrue((agentBlocked as ToolResult.Failure).error is AppError.PermissionDenied)

        // list_voice_models returns models with languages and speakers
        val modelsRes = withContext(ActiveConversationElement("chat-1")) {
            registry.execute("list_voice_models", buildJsonObject {}, origin = ToolOrigin.INTERACTIVE)
        }
        assertTrue(modelsRes is ToolResult.Success)
        val modelsJson = Json.parseToJsonElement((modelsRes as ToolResult.Success).text).jsonObject
        val models = modelsJson["models"]!!.jsonArray
        assertEquals(2, models.size)
        assertEquals(11, models[0].jsonObject["languages"]!!.jsonArray.size)
        assertEquals(37, models[1].jsonObject["speakers"]!!.jsonArray.size)

        // set_voice_language("ta-IN", lock=true) updates override, controller, and auto-picks Tamil speaker
        val langRes = withContext(ActiveConversationElement("chat-1")) {
            registry.execute(
                "set_voice_language",
                buildJsonObject {
                    put("language_code", "ta-IN")
                    put("lock", true)
                },
                origin = ToolOrigin.INTERACTIVE,
            )
        }
        assertTrue(langRes is ToolResult.Success)
        val langObj = Json.parseToJsonElement((langRes as ToolResult.Success).text).jsonObject
        assertEquals("ta-IN", langObj["language"]!!.jsonPrimitive.content)
        assertTrue(langObj["locked"]!!.jsonPrimitive.boolean)
        assertEquals("ta-IN", store.overrides["chat-1"]?.languageCode)
        assertEquals(true, store.overrides["chat-1"]?.languageLocked)
        assertEquals("ta-IN" to true, controller.lastLanguage)
        assertEquals("thenmozhi_ta_customer", controller.lastSpeaker)

        // set_voice_model rejects incompatible speaker
        val badModelRes = withContext(ActiveConversationElement("chat-1")) {
            registry.execute(
                "set_voice_model",
                buildJsonObject {
                    put("model_id", SarvamVoiceConfig.TTS_MODEL_V3)
                    put("speaker", "shubh_enhi_ads")
                },
                origin = ToolOrigin.INTERACTIVE,
            )
        }
        assertTrue(badModelRes is ToolResult.Failure)

        // set_voice_model succeeds with compatible speaker and save_as_default=true
        val goodModelRes = withContext(ActiveConversationElement("chat-1")) {
            registry.execute(
                "set_voice_model",
                buildJsonObject {
                    put("model_id", SarvamVoiceConfig.TTS_MODEL_V3)
                    put("speaker", "rohan")
                    put("save_as_default", true)
                },
                origin = ToolOrigin.INTERACTIVE,
            )
        }
        assertTrue(goodModelRes is ToolResult.Success)
        assertEquals(SarvamVoiceConfig.TTS_MODEL_V3, store.global.ttsModel)
        assertEquals("rohan", store.global.ttsSpeaker)

        // set_voice_speaker validates against active chat model
        val badSpeaker = withContext(ActiveConversationElement("chat-1")) {
            registry.execute(
                "set_voice_speaker",
                buildJsonObject { put("speaker_id", "thenmozhi_ta_customer") },
                origin = ToolOrigin.INTERACTIVE,
            )
        }
        assertTrue(badSpeaker is ToolResult.Failure)

        val goodSpeaker = withContext(ActiveConversationElement("chat-1")) {
            registry.execute(
                "set_voice_speaker",
                buildJsonObject { put("speaker_id", "ishita") },
                origin = ToolOrigin.INTERACTIVE,
            )
        }
        assertTrue(goodSpeaker is ToolResult.Success)
        assertEquals("ishita", store.overrides["chat-1"]?.ttsSpeaker)
        assertEquals("ishita", controller.lastSpeaker)

        // get_voice_state reports live state
        val stateRes = withContext(ActiveConversationElement("chat-1")) {
            registry.execute("get_voice_state", buildJsonObject {}, origin = ToolOrigin.INTERACTIVE)
        }
        assertTrue(stateRes is ToolResult.Success)
        val stateObj = Json.parseToJsonElement((stateRes as ToolResult.Success).text).jsonObject
        assertEquals("ta-IN", stateObj["language"]!!.jsonPrimitive.content)
        assertTrue(stateObj["locked"]!!.jsonPrimitive.boolean)
        assertTrue(stateObj["sessionActive"]!!.jsonPrimitive.boolean)
        assertEquals(ToolPermissions.VOICE_CONTROL, ToolPermissions.find(ToolPermissions.VOICE_CONTROL)?.id)
    }

    // --- 3. VoiceSessionManager: Language Lock & Between-Turn STT Reconnect ---

    @Test
    fun sessionManager_lockedLanguageIgnoresSttLanguageAndConnectsPinned() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val createdSessions = mutableListOf<FakeSttSession>()
        val sttFactory = SttSessionFactory { _, lang ->
            FakeSttSession(lang).also { createdSessions += it }
        }
        val fakeTts = FakeTts()
        val fakeChat = object : ChatService {
            override fun send(history: List<ChatMessage>): Flow<ChatEvent> = flow {
                emit(
                    ChatEvent.Completed(
                        """{"language_code":"ta-IN","voice_text":"வணக்கம்","display_text":"வணக்கம்"}""",
                    ),
                )
            }
        }
        val manager = VoiceSessionManager(
            apiKeyProvider = { "test-key" },
            voiceSettingsProvider = {
                VoiceSettings(languageCode = "hi-IN", languageLocked = true, autoDetectLanguage = false)
            },
            sttSessionFactory = sttFactory,
            voiceChatService = fakeChat,
            ttsSynthesizer = fakeTts,
            audioCapture = FakeCapture(),
            audioPlayer = FakePlayer(),
            dispatcher = dispatcher,
            externalScope = backgroundScope,
        )

        val callbacks = object : VoiceSessionManager.TurnCallbacks {
            override suspend fun onUserTurnFinalized(turnId: Long, text: String, languageCode: String?) = emptyList<ChatMessage>()
            override suspend fun onAssistantReplyCompleted(turnId: Long, text: String, reasoning: String?, toolCalls: List<com.dristi.app.data.chat.ToolCallRecord>) {}
            override suspend fun onAssistantReplyFailed(turnId: Long, error: AppError) {}
        }

        manager.start(callbacks)
        runCurrent()
        advanceUntilIdle()

        // Connects pinned to hi-IN instead of auto
        assertEquals(1, createdSessions.size)
        assertEquals("hi-IN", createdSessions[0].lang)
        assertTrue(manager.state.value.languageLocked)

        // STT reports Tamil, but lock enforces Hindi for both state and TTS!
        createdSessions[0].channel.trySend(SttEvent.FinalTranscript("hello", languageCode = "ta-IN"))
        runCurrent()
        advanceUntilIdle()

        assertEquals("hi-IN", manager.state.value.detectedLanguageCode)
        assertEquals("hi-IN", manager.state.value.effectiveLanguageCode)
        assertEquals("hi-IN", fakeTts.requests.first().first)
    }

    @Test
    fun sessionManager_defersSttReconnectUntilTurnFinishes() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val createdSessions = mutableListOf<FakeSttSession>()
        val sttFactory = SttSessionFactory { _, lang ->
            FakeSttSession(lang).also { createdSessions += it }
        }
        val llmGate = CompletableDeferred<Unit>()
        val fakeChat = object : ChatService {
            override fun send(history: List<ChatMessage>): Flow<ChatEvent> = flow {
                llmGate.await()
                emit(
                    ChatEvent.Completed(
                        """{"language_code":"hi-IN","voice_text":"नमस्ते","display_text":"नमस्ते"}""",
                    ),
                )
            }
        }
        val manager = VoiceSessionManager(
            apiKeyProvider = { "test-key" },
            voiceSettingsProvider = { VoiceSettings(languageCode = "en-IN", languageLocked = false) },
            sttSessionFactory = sttFactory,
            voiceChatService = fakeChat,
            ttsSynthesizer = FakeTts(),
            audioCapture = FakeCapture(),
            audioPlayer = FakePlayer(),
            dispatcher = dispatcher,
            externalScope = backgroundScope,
        )

        val callbacks = object : VoiceSessionManager.TurnCallbacks {
            override suspend fun onUserTurnFinalized(turnId: Long, text: String, languageCode: String?) = emptyList<ChatMessage>()
            override suspend fun onAssistantReplyCompleted(turnId: Long, text: String, reasoning: String?, toolCalls: List<com.dristi.app.data.chat.ToolCallRecord>) {}
            override suspend fun onAssistantReplyFailed(turnId: Long, error: AppError) {}
        }

        manager.start(callbacks)
        runCurrent()
        advanceUntilIdle()
        assertEquals(1, createdSessions.size)
        assertEquals("auto", createdSessions[0].lang)

        // Start a turn (held mid-flight at llmGate)
        createdSessions[0].channel.trySend(SttEvent.FinalTranscript("hello", languageCode = "en-IN"))
        runCurrent()
        assertEquals(VoiceSessionState.PROCESSING, manager.state.value.state)

        // Request locked Tamil while mid-turn -> MUST NOT reconnect yet
        manager.setLanguage("ta-IN", lock = true)
        runCurrent()
        assertEquals(1, createdSessions.size)
        assertTrue(manager.state.value.languageLocked)
        assertEquals("ta-IN", manager.state.value.effectiveLanguageCode)

        // Finish the turn -> queued reconnect executes cleanly between turns
        llmGate.complete(Unit)
        runCurrent()
        advanceUntilIdle()

        assertEquals(2, createdSessions.size)
        assertEquals("ta-IN", createdSessions[1].lang)
        assertTrue(createdSessions[0].closed)
        assertFalse(createdSessions[1].closed)
        // Old socket close must NOT fail the active session
        assertEquals(VoiceSessionState.LISTENING, manager.state.value.state)
    }
}
