package com.miniichat.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelCapsTest {
    @Test fun reasoningModelsGetNoTemperature() {
        for (m in listOf("o1", "o1-mini", "o3", "o3-pro", "o4-mini", "gpt-5", "gpt-5-mini", "gpt-5.1", "openai/o3-mini", "openai/gpt-5-nano")) {
            assertFalse(m, ModelCaps.supportsTemperature(m))
            assertNull(m, ModelCaps.effectiveTemperature(m, 0.7f))
        }
    }

    @Test fun normalModelsKeepTemperature() {
        for (m in listOf("gpt-4o-mini", "gpt-4.1", "gpt-5-chat-latest", "deepseek-chat", "llama-3.1-70b-versatile",
                "mistral-small-latest", "gemini-1.5-flash", "openrouter/auto", "qwen2.5-7b", "olmo-2")) {
            assertTrue(m, ModelCaps.supportsTemperature(m))
            assertEquals(0.7f, ModelCaps.effectiveTemperature(m, 0.7f))
        }
    }

    @Test fun learnedModelsAreRespected() {
        assertNull(ModelCaps.effectiveTemperature("my-proxy-model", 0.5f, listOf("MY-PROXY-MODEL")))
    }

    @Test fun nothingRequestedMeansNothingSent() {
        assertNull(ModelCaps.effectiveTemperature("gpt-4o", null))
    }

    @Test fun detectsTemperatureErrors() {
        assertTrue(ModelCaps.isTemperatureRejection(400,
            """{"error":{"message":"Unsupported value: 'temperature' does not support 0.7 with this model. Only the default (1) value is supported.","param":"temperature"}}"""))
        assertTrue(ModelCaps.isTemperatureRejection(400, """{"error":"Unsupported parameter: 'temperature' is not supported with this model."}"""))
        assertFalse(ModelCaps.isTemperatureRejection(401, "temperature unsupported"))
        assertFalse(ModelCaps.isTemperatureRejection(400, "context length exceeded"))
    }
}
