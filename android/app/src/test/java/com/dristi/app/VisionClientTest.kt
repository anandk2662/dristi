package com.dristi.app

import com.dristi.app.core.error.AppError
import com.dristi.app.data.vision.SarvamVisionClient
import com.dristi.app.data.vision.VisionModel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VisionClientTest {

    private val client = SarvamVisionClient()
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun buildRequestJson_encodesMultimodalPayloadCorrectly() {
        val raw = client.buildRequestJson(
            imageDataUrl = "data:image/jpeg;base64,AAAA",
            prompt = "What is on this screen?",
            model = VisionModel.GEMMA4.modelId,
        )
        val root = json.parseToJsonElement(raw).jsonObject
        assertEquals("gemma4", root["model"]?.jsonPrimitive?.content)
        assertEquals("300", root["max_tokens"]?.jsonPrimitive?.content)
        assertEquals("0.3", root["temperature"]?.jsonPrimitive?.content)

        val messages = root["messages"]!!.jsonArray
        assertEquals(2, messages.size)
        assertEquals("system", messages[0].jsonObject["role"]?.jsonPrimitive?.content)
        assertEquals(SarvamVisionClient.SYSTEM_PROMPT, messages[0].jsonObject["content"]?.jsonPrimitive?.content)

        val userContent = messages[1].jsonObject["content"]!!.jsonArray
        assertEquals("text", userContent[0].jsonObject["type"]?.jsonPrimitive?.content)
        assertEquals("What is on this screen?", userContent[0].jsonObject["text"]?.jsonPrimitive?.content)
        assertEquals("image_url", userContent[1].jsonObject["type"]?.jsonPrimitive?.content)
        assertEquals(
            "data:image/jpeg;base64,AAAA",
            userContent[1].jsonObject["image_url"]!!.jsonObject["url"]?.jsonPrimitive?.content,
        )
    }

    @Test
    fun validateInputs_rejectsBlankPromptAndInvalidDataUrl() {
        assertNotNull(client.validateInputs("", "data:image/jpeg;base64,AAAA"))
        assertNotNull(client.validateInputs("Describe", "https://example.com/img.png"))
        assertNull(client.validateInputs("Describe this", "data:image/jpeg;base64,AAAA"))
    }

    @Test
    fun mapHttpError_handlesCommonSarvamStatuses() {
        assertEquals(AppError.InvalidKey, client.mapHttpError(401, "", null))
        assertEquals(AppError.InsufficientCredits, client.mapHttpError(402, "", null))
        assertTrue(client.mapHttpError(429, "", null) is AppError.RateLimited)
        val bad = client.mapHttpError(400, """{"error":{"message":"Image not supported"}}""", null)
        assertTrue(bad is AppError.BadRequest)
        assertEquals("Image not supported", (bad as AppError.BadRequest).requestId)
    }

    @Test
    fun parseAnswer_extractsChoiceMessageContent() {
        val sample = """{"choices":[{"message":{"role":"assistant","content":"A laptop showing Kotlin code."}}]}"""
        assertEquals("A laptop showing Kotlin code.", client.parseAnswer(sample))
    }
}
